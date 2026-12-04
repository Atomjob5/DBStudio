package com.dbstudio.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dbstudio.mcp.McpSessionRegistry.McpSession;
import com.dbstudio.mcp.McpSessionRegistry.NotificationSink;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class McpSessionRegistryTest {

    private static NotificationSink liveSink() {
        return new NotificationSink() {
            @Override public void send(String jsonPayload) { }
            @Override public void close() { }
            @Override public boolean heartbeat() { return true; }
        };
    }

    private static NotificationSink failingSink() {
        return new NotificationSink() {
            @Override public void send(String jsonPayload) { }
            @Override public void close() { }
            @Override public boolean heartbeat() { return false; }
        };
    }

    @Test
    void protectsSessionsWithinHandshakeGraceAndActiveIdleWindows() throws Exception {
        try (McpSessionRegistry registry = new McpSessionRegistry(
                60L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 80L, 120L, 60_000L)) {
            McpSession handshaking = registry.tryCreate("2025-03-26", "c1", "1.0", 2);
            McpSession activeStream = registry.tryCreate("2025-03-26", "dbstudio", "1.5.4", 2);
            assertNotNull(handshaking);
            assertNotNull(activeStream);
            activeStream.markInitialized();
            activeStream.recordToolCall();
            activeStream.attachStream(liveSink());

            // Within handshakeGraceMillis, neither session can be evicted -> returns null (429).
            assertNull(registry.tryCreate("2025-03-26", "c3", "1.0", 2));
            assertNotNull(registry.get(handshaking.id()));
            assertNotNull(registry.get(activeStream.id()));

            // After handshakeGraceMillis passes (but before stream idle threshold), handshaking session is evicted,
            // while activeStream remains protected.
            Thread.sleep(75L);
            McpSession c3 = registry.tryCreate("2025-03-26", "c3", "1.0", 2);
            assertNotNull(c3);
            assertNull(registry.get(handshaking.id()));
            assertNotNull(registry.get(activeStream.id()));

            // Now both activeStream and c3 are protected (c3 in handshake grace, activeStream < stream idle threshold).
            assertNull(registry.tryCreate("2025-03-26", "c4", "1.0", 2));
        }
    }

    @Test
    void evictsByPriorityOrderOnceThresholdsAreCrossed() throws Exception {
        try (McpSessionRegistry registry = new McpSessionRegistry(
                0L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 0L, 0L, 60_000L)) {
            McpSession toolUser = registry.tryCreate("2025-03-26", "dbstudio", "1.5.4", 5);
            assertNotNull(toolUser);
            toolUser.markInitialized();
            toolUser.recordToolCall();
            toolUser.attachStream(liveSink());

            Thread.sleep(5L);
            McpSession idleStream = registry.tryCreate("2025-03-26", "idle-stream", "1.0", 5);
            assertNotNull(idleStream);
            idleStream.markInitialized();
            idleStream.attachStream(liveSink());

            Thread.sleep(5L);
            McpSession idleNonStream = registry.tryCreate("2025-03-26", "idle-non-stream", "1.0", 5);
            assertNotNull(idleNonStream);
            idleNonStream.markInitialized();

            Thread.sleep(5L);
            McpSession uninitStream = registry.tryCreate("2025-03-26", "mode-a", "1.0", 5);
            assertNotNull(uninitStream);
            uninitStream.attachStream(liveSink());

            Thread.sleep(5L);
            McpSession uninitNonStream = registry.tryCreate("2025-03-26", "orphan-init", "1.0", 5);
            assertNotNull(uninitNonStream);

            McpSession extra1 = registry.tryCreate("2025-03-26", "extra1", "1.0", 5);
            assertNotNull(extra1);
            assertNull(registry.get(uninitNonStream.id()));
            extra1.markInitialized();
            extra1.recordToolCall();
            extra1.attachStream(liveSink());

            McpSession extra2 = registry.tryCreate("2025-03-26", "extra2", "1.0", 5);
            assertNotNull(extra2);
            assertNull(registry.get(uninitStream.id()));
            extra2.markInitialized();
            extra2.recordToolCall();
            extra2.attachStream(liveSink());

            McpSession extra3 = registry.tryCreate("2025-03-26", "extra3", "1.0", 5);
            assertNotNull(extra3);
            assertNull(registry.get(idleNonStream.id()));
            extra3.markInitialized();
            extra3.recordToolCall();
            extra3.attachStream(liveSink());

            McpSession extra4 = registry.tryCreate("2025-03-26", "extra4", "1.0", 5);
            assertNotNull(extra4);
            assertNull(registry.get(idleStream.id()));
            assertNotNull(registry.get(toolUser.id()));
        }
    }

    @Test
    void neverEvictsSessionsWithInFlightRequests() {
        try (McpSessionRegistry registry = new McpSessionRegistry(
                0L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 0L, 0L, 60_000L)) {
            McpSession s1 = registry.tryCreate("2025-03-26", "c1", "1.0", 2);
            McpSession s2 = registry.tryCreate("2025-03-26", "c2", "1.0", 2);
            assertNotNull(s1);
            assertNotNull(s2);

            s1.beginRequest();
            s2.beginRequest();
            assertNull(registry.tryCreate("2025-03-26", "c3", "1.0", 2));

            s1.endRequest();
            McpSession s3 = registry.tryCreate("2025-03-26", "c3", "1.0", 2);
            assertNotNull(s3);
            assertEquals(2, registry.activeCount());
            assertNull(registry.get(s1.id()));
            assertNotNull(registry.get(s2.id()));
        }
    }

    @Test
    void immediatelyRemovesUninitializedSessionWhenStreamDisconnects() {
        try (McpSessionRegistry registry = new McpSessionRegistry(
                5_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L)) {
            McpSession dead = registry.tryCreate("2025-03-26", "copilot-repro", "1.0", 1);
            assertNotNull(dead);
            dead.attachStream(failingSink());
            assertTrue(dead.hasStream());

            registry.probeStreams();
            assertEquals(0, registry.activeCount());
            assertNull(registry.get(dead.id()));
        }
    }

    @Test
    void expiresUninitializedHandshakeOnlySessionQuickly() throws Exception {
        try (McpSessionRegistry registry = new McpSessionRegistry(
                5_000L, 40L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L)) {
            McpSession orphan = registry.tryCreate("2025-03-26", "copilot-repro", "1.0", 2);
            assertNotNull(orphan);
            assertFalse(orphan.isInitialized());

            Thread.sleep(70L);
            assertEquals(0, registry.activeCount());
            assertNull(registry.get(orphan.id()));
        }
    }

    @Test
    void expiresLongIdleInitializedStreamingSessionAfterStreamTtl() throws Exception {
        final AtomicBoolean closed = new AtomicBoolean(false);
        try (McpSessionRegistry registry = new McpSessionRegistry(
                5_000L, 60_000L, 60_000L, 60_000L, 50L, 60_000L, 60_000L, 60_000L, 60_000L)) {
            McpSession streaming = registry.tryCreate("2025-03-26", "WorkBuddy", "5.11.3", 2);
            assertNotNull(streaming);
            streaming.markInitialized();
            streaming.attachStream(new NotificationSink() {
                @Override public void send(String jsonPayload) { }
                @Override public void close() { closed.set(true); }
                @Override public boolean heartbeat() { return true; }
            });

            registry.probeStreams();
            assertTrue(streaming.hasStream());

            Thread.sleep(80L);
            assertEquals(0, registry.activeCount());
            assertTrue(closed.get());
        }
    }

    @Test
    void touchClearsDisconnectedStateForInitializedSession() throws Exception {
        try (McpSessionRegistry registry = new McpSessionRegistry(
                5_000L, 60_000L, 60_000L, 60_000L, 60_000L, 40L, 60_000L, 60_000L, 60_000L)) {
            McpSession session = registry.tryCreate("2025-03-26", "c1", "1.0", 2);
            assertNotNull(session);
            session.markInitialized();
            session.attachStream(failingSink());

            registry.probeStreams();
            assertFalse(session.hasStream());
            assertTrue(session.isStreamDisconnected());

            assertNotNull(registry.get(session.id()));
            assertFalse(session.isStreamDisconnected());

            Thread.sleep(70L);
            assertNotNull(registry.get(session.id()));
        }
    }
}
