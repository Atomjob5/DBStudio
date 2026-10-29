package com.dbstudio.server;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import javax.annotation.PreDestroy;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Process-wide, bounded diagnostics. No JDBC/workspace lock or external process is involved. */
@Service
public final class JvmResourceService {
    private static final Logger LOG = LoggerFactory.getLogger(JvmResourceService.class);
    private static final long COOLDOWN_MILLIS = 30_000L;
    interface Source {
        Map<String, Object> sample();
        String gcUnavailableReason();
        void gc();
    }
    private final Source source;
    private final Executor executor;
    private final LongSupplier clock;
    private final ScheduledExecutorService scheduler;
    private volatile Map<String, Object> lastGc;
    private volatile boolean running;
    private volatile long cooldownUntil;
    private volatile boolean automaticEnabled = true;
    private volatile int thresholdRows = 10_000;
    private volatile BooleanSupplier busy = () -> false;
    private boolean pending;
    private int pendingRows;
    private long ticket;
    private long mergeUntil;
    private ScheduledFuture<?> scheduled;
    private boolean closed;
    private volatile String pendingReason;

    @Autowired public JvmResourceService() {
        this(new PlatformSource(), Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "dbstudio-manual-gc"); thread.setDaemon(true); return thread;
        }), System::currentTimeMillis);
    }

    JvmResourceService(Source source, Executor executor, LongSupplier clock) {
        this(source, executor, clock, Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "dbstudio-auto-gc"); thread.setDaemon(true); return thread;
        }));
    }

    JvmResourceService(Source source, Executor executor, LongSupplier clock, ScheduledExecutorService scheduler) {
        this.source = source; this.executor = executor; this.clock = clock; this.scheduler = scheduler;
    }

    void setBusySupplier(BooleanSupplier supplier) { busy = supplier; }

    synchronized void stopAutomatic() { automaticEnabled = false; cancelPending(); }

    synchronized void configureAutomatic(boolean enabled, int threshold) {
        automaticEnabled = enabled; thresholdRows = threshold;
        if (!enabled || (pending && pendingRows < threshold)) cancelPending();
        else if (pending) schedule(Math.max(1L, mergeUntil - clock.getAsLong()));
    }

    synchronized void resultReleased(int rows) {
        if (closed || !automaticEnabled || rows < thresholdRows) return;
        pendingRows = Math.max(pendingRows, rows);
        if (pending) return;
        pending = true; mergeUntil = clock.getAsLong() + 2_000L;
        setPendingReason("merging");
        schedule(2_000L);
        LOG.info("大结果已释放，等待自动内存回收 rows={}", rows);
    }

    private void schedule(long delay) {
        final long version = ++ticket;
        if (scheduled != null) scheduled.cancel(false);
        try {
            scheduled = scheduler.schedule(() -> checkAutomatic(version), Math.max(1L, delay), TimeUnit.MILLISECONDS);
        } catch (RuntimeException failure) {
            cancelPending();
            LOG.warn("无法安排自动内存回收", failure);
        }
    }

    private void cancelPending() {
        pending = false; pendingRows = 0; setPendingReason(null); ticket++;
        if (scheduled != null) scheduled.cancel(false);
        scheduled = null;
    }

    private void setPendingReason(String reason) {
        if (!java.util.Objects.equals(pendingReason, reason)) {
            LOG.info("自动内存回收等待状态 previous={} current={}", pendingReason, reason);
            pendingReason = reason;
        }
    }

    private void checkAutomatic(long version) {
        synchronized (this) {
            if (closed || !pending || version != ticket) return;
            scheduled = null;
        }
        // Never acquire workspace locks while holding the GC coordinator lock.
        boolean databaseBusy;
        try { databaseBusy = busy.getAsBoolean(); }
        catch (RuntimeException failure) { databaseBusy = true; LOG.warn("检查自动内存回收任务状态失败", failure); }
        synchronized (this) {
            if (closed || !pending || version != ticket) return;
            if (!automaticEnabled || pendingRows < thresholdRows) { cancelPending(); return; }
            long now = clock.getAsLong();
            if (now < mergeUntil) { setPendingReason("merging"); schedule(mergeUntil - now); return; }
            if (databaseBusy) { setPendingReason("busy"); schedule(1_000L); return; }
            if (running || now < cooldownUntil) {
                setPendingReason(running ? "busy" : "cooldown");
                schedule(1_000L); return;
            }
            try { requestGcInternal("automatic"); }
            catch (RuntimeException unavailable) {
                cancelPending();
                LOG.info("自动内存回收未执行 reason={}", unavailable.getMessage());
            }
        }
    }

    public Map<String, Object> metrics() {
        Map<String, Object> result = new LinkedHashMap<String, Object>(source.sample());
        result.put("sampledAt", clock.getAsLong());
        String reason = source.gcUnavailableReason();
        result.put("gcAvailable", reason == null);
        result.put("gcUnavailableReason", reason);
        result.put("lastGc", lastGc);
        result.put("gcRunning", running);
        result.put("gcCooldownUntil", cooldownUntil);
        result.put("autoGcPending", pendingReason != null);
        result.put("autoGcPendingReason", pendingReason);
        return result;
    }

    public synchronized Map<String, Object> requestGc() {
        return requestGcInternal("manual");
    }

    private Map<String, Object> requestGcInternal(String origin) {
        String reason = source.gcUnavailableReason();
        if (reason != null) throw new ApiException("JVM_GC_UNAVAILABLE", reason);
        if (running) throw new ApiException("JVM_GC_BUSY", "已有垃圾回收请求正在运行");
        if (clock.getAsLong() < cooldownUntil) throw new ApiException("JVM_GC_COOLDOWN", "垃圾回收请求冷却中，请稍后再试");
        final Map<String, Object> request = new LinkedHashMap<String, Object>();
        request.put("id", UUID.randomUUID().toString());
        request.put("status", "running"); request.put("requestedAt", clock.getAsLong()); request.put("source", origin);
        cancelPending();
        running = true; lastGc = Collections.unmodifiableMap(request);
        try { executor.execute(() -> runGc(request)); }
        catch (RuntimeException error) {
            running = false;
            request.put("status", "failed"); request.put("message", "无法启动垃圾回收请求");
            lastGc = Collections.unmodifiableMap(new LinkedHashMap<String, Object>(request));
            throw new ApiException("JVM_GC_UNAVAILABLE", "无法启动垃圾回收请求", error);
        }
        return new LinkedHashMap<String, Object>(lastGc);
    }

    private void runGc(Map<String, Object> request) {
        Map<String, Object> completed = new LinkedHashMap<String, Object>(request);
        long start = System.nanoTime();
        LOG.info("请求JVM垃圾回收 requestId={} source={}", request.get("id"), request.get("source"));
        try {
            completed.put("before", source.sample());
            source.gc();
            completed.put("after", source.sample());
            completed.put("status", "completed");
        } catch (RuntimeException error) {
            completed.put("status", "failed"); completed.put("message", "垃圾回收请求调用失败");
            LOG.warn("JVM垃圾回收请求失败 requestId={}", request.get("id"), error);
        } finally {
            long finished = clock.getAsLong();
            completed.put("finishedAt", finished);
            completed.put("durationMs", (System.nanoTime() - start) / 1_000_000L);
            synchronized (this) {
                cooldownUntil = finished + COOLDOWN_MILLIS;
                lastGc = Collections.unmodifiableMap(completed);
                running = false;
            }
            LOG.info("JVM垃圾回收请求调用结束 requestId={} status={} durationMs={}",
                    request.get("id"), completed.get("status"), completed.get("durationMs"));
        }
    }

    @PreDestroy public synchronized void close() {
        closed = true; cancelPending(); scheduler.shutdownNow();
        if (executor instanceof ExecutorService) ((ExecutorService) executor).shutdownNow();
    }

    static final class PlatformSource implements Source {
        private long previousCpu = -1;
        private long previousTime;
        private Double cpuPercent;

        @Override public synchronized Map<String, Object> sample() {
            Map<String, Object> values = new LinkedHashMap<String, Object>();
            java.lang.management.RuntimeMXBean runtime = ManagementFactory.getRuntimeMXBean();
            values.put("processId", runtime.getName().split("@", 2)[0]);
            values.put("startedAt", runtime.getStartTime());
            values.put("javaVersion", System.getProperty("java.version"));
            values.put("javaVendor", System.getProperty("java.vendor"));
            values.put("uptimeMs", runtime.getUptime());
            values.put("heap", memory(true)); values.put("nonHeap", memory(false));
            values.put("threadCount", ManagementFactory.getThreadMXBean().getThreadCount());
            long now = System.nanoTime();
            Object cpu = osAttribute("ProcessCpuTime");
            if (cpu instanceof Number && ((Number) cpu).longValue() >= 0) {
                long current = ((Number) cpu).longValue();
                if (previousCpu < 0 || now - previousTime >= 200_000_000L) {
                    if (previousCpu >= 0 && current >= previousCpu) cpuPercent = Math.min(100d, Math.max(0d,
                            100d * (current - previousCpu) / (now - previousTime)
                            / Math.max(1, ManagementFactory.getOperatingSystemMXBean().getAvailableProcessors())));
                    previousCpu = current; previousTime = now;
                }
            } else cpuPercent = null;
            values.put("cpuPercent", cpuPercent);
            long count = 0, millis = 0; boolean countAvailable = false, timeAvailable = false;
            java.util.List<String> names = new java.util.ArrayList<String>();
            for (java.lang.management.GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
                names.add(gc.getName());
                if (gc.getCollectionCount() >= 0) { count += gc.getCollectionCount(); countAvailable = true; }
                if (gc.getCollectionTime() >= 0) { millis += gc.getCollectionTime(); timeAvailable = true; }
            }
            values.put("collectors", names);
            values.put("gcCount", countAvailable ? count : null);
            values.put("gcTimeMs", timeAvailable ? millis : null);
            return Collections.unmodifiableMap(values);
        }

        private static Map<String, Object> memory(boolean heap) {
            try {
                MemoryUsage memory = heap ? ManagementFactory.getMemoryMXBean().getHeapMemoryUsage()
                        : ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage();
                return ApiPayloads.map("used", memory.getUsed(), "committed", memory.getCommitted(),
                        "max", memory.getMax() < 0 ? null : memory.getMax());
            } catch (RuntimeException unavailable) { return ApiPayloads.map("used", null, "committed", null, "max", null); }
        }

        private static Object osAttribute(String name) {
            try { return ManagementFactory.getPlatformMBeanServer().getAttribute(
                    new ObjectName("java.lang:type=OperatingSystem"), name); }
            catch (Exception unavailable) { return null; }
        }

        @Override public String gcUnavailableReason() {
            try {
                Object option = ManagementFactory.getPlatformMBeanServer().invoke(
                        new ObjectName("com.sun.management:type=HotSpotDiagnostic"), "getVMOption",
                        new Object[] { "DisableExplicitGC" }, new String[] { "java.lang.String" });
                if (option instanceof CompositeData && "true".equals(String.valueOf(((CompositeData) option).get("value")))) {
                    return "当前 JVM 已禁用显式 GC";
                }
            } catch (Exception unavailable) {
                return "当前 JVM 不支持显式 GC 能力检查";
            }
            return null;
        }

        @Override public void gc() { ManagementFactory.getMemoryMXBean().gc(); }
    }
}
