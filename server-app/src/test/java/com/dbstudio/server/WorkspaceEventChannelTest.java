package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class WorkspaceEventChannelTest {
    @Test void offlineJdbcNotificationsCannotBlockQueriesAndConnectedNotificationsStillArrive() throws Exception {
        try (WorkspaceEventChannel channel = new WorkspaceEventChannel(new ObjectMapper(), "offline")) {
            // More than the bounded queue's capacity; global slot broadcasts must not wait for an absent page.
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                for (int i = 0; i < 512; i++) channel.emit("jdbc.connections.changed", Collections.emptyMap());
            });
            WebSocketSession socket = mock(WebSocketSession.class);
            when(socket.isOpen()).thenReturn(true);
            CountDownLatch delivered = new CountDownLatch(1);
            doAnswer(call -> {
                assertTrue(((TextMessage) call.getArgument(0)).getPayload().contains("jdbc.connections.changed"));
                delivered.countDown(); return null;
            }).when(socket).sendMessage(any(TextMessage.class));
            channel.attach(socket, "owner");
            channel.emit("jdbc.connections.changed", Collections.emptyMap());
            assertTrue(delivered.await(1, TimeUnit.SECONDS));
            verify(socket, times(1)).sendMessage(any(TextMessage.class));
        }
    }
}
