package com.dbstudio.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.dbstudio.mcp.McpSessionRegistry.McpSession;
import com.dbstudio.mcp.McpSessionRegistry.NotificationSink;
import org.junit.jupiter.api.Test;

class McpSessionRegistryTest {

    @Test
    void evictsOldestStaleNonStreamingSessionWhenAtCapacity() throws Exception {
        try (McpSessionRegistry registry = new McpSessionRegistry(60_000L, 40L)) {
            McpSession first = registry.tryCreate("2025-03-26", "c1", "1.0", 2);
            assertNotNull(first);
            Thread.sleep(15L);
            McpSession second = registry.tryCreate("2025-03-26", "c2", "1.0", 2);
            assertNotNull(second);

            // Active sessions within staleEvictIdleMillis must not be evicted.
            assertNull(registry.tryCreate("2025-03-26", "c3", "1.0", 2));

            // Wait until both sessions cross staleEvictIdleMillis; touch second so first is oldest.
            Thread.sleep(50L);
            second.touch();

            McpSession third = registry.tryCreate("2025-03-26", "c3", "1.0", 2);
            assertNotNull(third);
            assertEquals(2, registry.activeCount());
            assertNull(registry.get(first.id()));
            assertNotNull(registry.get(second.id()));
        }
    }

    @Test
    void doesNotEvictStreamingSessionsWhenAtCapacity() throws Exception {
        try (McpSessionRegistry registry = new McpSessionRegistry(60_000L, 20L)) {
            McpSession streaming = registry.tryCreate("2025-03-26", "c1", "1.0", 1);
            assertNotNull(streaming);
            streaming.attachStream(new NotificationSink() {
                @Override public void send(String jsonPayload) { }
                @Override public void close() { }
            });

            Thread.sleep(40L);
            assertNull(registry.tryCreate("2025-03-26", "c2", "1.0", 1));
            assertNotNull(registry.get(streaming.id()));
        }
    }
}
