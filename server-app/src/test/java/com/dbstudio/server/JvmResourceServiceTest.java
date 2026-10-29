package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class JvmResourceServiceTest {
    static final class Fake implements JvmResourceService.Source {
        String reason;
        boolean fail;
        int calls;
        public Map<String, Object> sample() { return ApiPayloads.map("heap", ApiPayloads.map("used", null, "max", null)); }
        public String gcUnavailableReason() { return reason; }
        public void gc() { calls++; if (fail) throw new IllegalStateException("test failure"); }
    }

    @Test void asynchronousRequestIsProcessWideAndCoolsDownFromCompletion() {
        Fake source = new Fake(); List<Runnable> queue = new ArrayList<Runnable>(); AtomicLong time = new AtomicLong(100);
        JvmResourceService service = new JvmResourceService(source, queue::add, time::get);
        assertTrue((Boolean) service.metrics().get("gcAvailable"));
        assertEquals("running", service.requestGc().get("status"));
        assertEquals(0, source.calls);
        assertEquals("JVM_GC_BUSY", assertThrows(ApiException.class, service::requestGc).getCode());
        time.set(10_000); queue.remove(0).run();
        assertEquals(1, source.calls);
        Map<?, ?> result = (Map<?, ?>) service.metrics().get("lastGc");
        assertEquals("completed", result.get("status"));
        assertNotNull(result.get("before")); assertNotNull(result.get("after"));
        assertEquals(40_000L, service.metrics().get("gcCooldownUntil"));
        assertEquals("JVM_GC_COOLDOWN", assertThrows(ApiException.class, service::requestGc).getCode());
        time.set(40_000); assertEquals("running", service.requestGc().get("status"));
    }

    @Test void unsupportedAndDisabledGcDoNotRun() {
        Fake source = new Fake(); source.reason = "当前 JVM 已禁用显式 GC";
        JvmResourceService service = new JvmResourceService(source, Runnable::run, () -> 100);
        assertFalse((Boolean) service.metrics().get("gcAvailable"));
        assertNull(((Map<?, ?>) service.metrics().get("heap")).get("used"));
        assertEquals("JVM_GC_UNAVAILABLE", assertThrows(ApiException.class, service::requestGc).getCode());
        assertEquals(0, source.calls);
    }

    @Test void failureClearsRunningAndCanRecoverAfterCooldown() {
        Fake source = new Fake(); source.fail = true; AtomicLong time = new AtomicLong(100);
        JvmResourceService service = new JvmResourceService(source, Runnable::run, time::get);
        assertEquals("failed", service.requestGc().get("status"));
        assertFalse((Boolean) service.metrics().get("gcRunning"));
        time.set(30_100); source.fail = false;
        assertEquals("completed", service.requestGc().get("status"));
    }

    @Test void rejectedExecutorDoesNotLeaveBusyState() {
        Fake source = new Fake();
        JvmResourceService service = new JvmResourceService(source, task -> { throw new java.util.concurrent.RejectedExecutionException(); }, () -> 100);
        assertThrows(ApiException.class, service::requestGc);
        assertFalse((Boolean) service.metrics().get("gcRunning"));
        assertEquals("failed", ((Map<?, ?>) service.metrics().get("lastGc")).get("status"));
    }

    @Test void platformSamplingWorksWithoutWorkspaceOrExplicitCollection() {
        JvmResourceService service = new JvmResourceService(new JvmResourceService.PlatformSource(), Runnable::run, System::currentTimeMillis);
        Map<String, Object> metrics = service.metrics();
        assertNotNull(metrics.get("javaVersion")); assertNotNull(metrics.get("processId"));
        assertNotNull(metrics.get("collectors")); assertNotNull(metrics.get("heap"));
        assertNull(metrics.get("lastGc"));
    }

    @Test void automaticRequestsCoalesceWaitForIdleAndPreserveNewEventsDuringGc() {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        List<Runnable> timers = new ArrayList<Runnable>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            timers.add(call.getArgument(0)); return mock(ScheduledFuture.class);
        });
        Fake source = new Fake(); List<Runnable> executor = new ArrayList<Runnable>();
        AtomicLong time = new AtomicLong(0); AtomicBoolean busy = new AtomicBoolean(true);
        JvmResourceService service = new JvmResourceService(source, executor::add, time::get, scheduler);
        service.setBusySupplier(busy::get);
        service.resultReleased(9_999); assertTrue(timers.isEmpty());
        service.resultReleased(10_000); service.resultReleased(10_001); assertEquals(1, timers.size());
        time.set(2_000); timers.get(0).run();
        assertEquals("busy", service.metrics().get("autoGcPendingReason"));
        busy.set(false); time.set(3_000); timers.get(1).run();
        assertEquals(1, executor.size()); assertEquals("automatic", ((Map<?, ?>) service.metrics().get("lastGc")).get("source"));
        service.resultReleased(20_000);
        executor.remove(0).run();
        time.set(5_000); timers.get(2).run();
        assertEquals("cooldown", service.metrics().get("autoGcPendingReason"));
        time.set(33_000); timers.get(3).run();
        assertEquals(1, executor.size()); executor.remove(0).run();
        assertEquals(2, source.calls); assertEquals(false, service.metrics().get("autoGcPending"));
        service.close();
    }

    @Test void manualRequestAndSettingsInvalidateOldTimers() {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        List<Runnable> timers = new ArrayList<Runnable>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            timers.add(call.getArgument(0)); return mock(ScheduledFuture.class);
        });
        Fake source = new Fake(); AtomicLong time = new AtomicLong(0);
        JvmResourceService service = new JvmResourceService(source, Runnable::run, time::get, scheduler);
        service.resultReleased(10_000); service.configureAutomatic(false, 10_000);
        time.set(2_000); timers.get(0).run(); assertEquals(0, source.calls);
        service.configureAutomatic(true, 10_000); service.resultReleased(10_000);
        service.configureAutomatic(true, 20_000); timers.get(1).run(); assertEquals(0, source.calls);
        service.resultReleased(20_000); service.requestGc(); timers.get(2).run();
        assertEquals(1, source.calls); assertEquals(false, service.metrics().get("autoGcPending"));
        assertEquals("manual", ((Map<?, ?>) service.metrics().get("lastGc")).get("source"));
        service.close();
    }

    @Test void unavailableAndRejectedAutomaticRequestsAreNotRepeatedAndShutdownCancelsPending() {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        List<Runnable> timers = new ArrayList<Runnable>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            timers.add(call.getArgument(0)); return mock(ScheduledFuture.class);
        });
        Fake source = new Fake(); source.reason = "disabled"; AtomicLong time = new AtomicLong();
        JvmResourceService service = new JvmResourceService(source,
                task -> { throw new java.util.concurrent.RejectedExecutionException(); }, time::get, scheduler);
        service.resultReleased(10_000); time.set(2_000); timers.get(0).run();
        assertEquals(false, service.metrics().get("autoGcPending")); assertEquals(1, timers.size());
        source.reason = null; service.resultReleased(10_000); time.set(4_000); timers.get(1).run();
        assertEquals("failed", ((Map<?, ?>) service.metrics().get("lastGc")).get("status"));
        assertEquals(false, service.metrics().get("autoGcPending")); assertEquals(2, timers.size());
        service.resultReleased(10_000); service.stopAutomatic(); time.set(6_000); timers.get(2).run();
        service.resultReleased(10_000); assertEquals(3, timers.size()); assertEquals(0, source.calls);
        service.close();
    }
}
