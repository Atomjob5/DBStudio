package com.dbstudio.mcp;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * MCP Streamable HTTP 会话注册表。
 *
 * <p>跟踪活跃的 {@code Mcp-Session-Id} 及其可选的 SSE 推送通道，支持空闲过期清理及
 * 令牌重置 / 服务关闭时一键注销全部会话。</p>
 */
public final class McpSessionRegistry implements AutoCloseable {
    private static final long SESSION_TTL_MILLIS = TimeUnit.MINUTES.toMillis(30);

    private final Map<String, McpSession> sessions = new ConcurrentHashMap<String, McpSession>();
    private final ScheduledExecutorService reaper;

    public McpSessionRegistry() {
        this.reaper = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "dbstudio-mcp-session-reaper");
                thread.setDaemon(true);
                return thread;
            }
        });
        this.reaper.scheduleAtFixedRate(new Runnable() {
            @Override public void run() { evictExpired(); }
        }, 1L, 1L, TimeUnit.MINUTES);
    }

    public McpSession create(String protocolVersion) {
        String id = UUID.randomUUID().toString();
        McpSession session = new McpSession(id, protocolVersion);
        sessions.put(id, session);
        return session;
    }

    public McpSession get(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return null;
        McpSession session = sessions.get(sessionId);
        if (session == null) return null;
        if (isExpired(session)) {
            remove(sessionId);
            return null;
        }
        session.touch();
        return session;
    }

    public boolean remove(String sessionId) {
        if (sessionId == null) return false;
        McpSession removed = sessions.remove(sessionId);
        if (removed == null) return false;
        removed.closeStream();
        return true;
    }

    public int activeCount() {
        evictExpired();
        return sessions.size();
    }

    public void broadcastNotification(String payloadJson) {
        for (McpSession session : new ArrayList<McpSession>(sessions.values())) {
            session.sendNotification(payloadJson);
        }
    }

    public void invalidateAll() {
        for (String id : new ArrayList<String>(sessions.keySet())) {
            remove(id);
        }
    }

    private void evictExpired() {
        Iterator<Map.Entry<String, McpSession>> iterator = sessions.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, McpSession> entry = iterator.next();
            if (isExpired(entry.getValue())) {
                iterator.remove();
                entry.getValue().closeStream();
            }
        }
    }

    private static boolean isExpired(McpSession session) {
        return !session.hasStream() && (System.currentTimeMillis() - session.lastAccessAt() > SESSION_TTL_MILLIS);
    }

    @Override
    public void close() {
        reaper.shutdownNow();
        invalidateAll();
    }

    public static final class McpSession {
        private final String id;
        private final String protocolVersion;
        private volatile long lastAccessAt;
        private volatile NotificationSink streamSink;

        private McpSession(String id, String protocolVersion) {
            this.id = id;
            this.protocolVersion = protocolVersion;
            this.lastAccessAt = System.currentTimeMillis();
        }

        public String id() { return id; }
        public String protocolVersion() { return protocolVersion; }
        public long lastAccessAt() { return lastAccessAt; }
        public void touch() { this.lastAccessAt = System.currentTimeMillis(); }

        public synchronized void attachStream(NotificationSink sink) {
            NotificationSink previous = this.streamSink;
            this.streamSink = sink;
            if (previous != null && previous != sink) {
                previous.close();
            }
            touch();
        }

        public synchronized void detachStream(NotificationSink sink) {
            if (this.streamSink == sink) {
                this.streamSink = null;
            }
        }

        public boolean hasStream() { return streamSink != null; }

        public void sendNotification(String payloadJson) {
            NotificationSink current = streamSink;
            if (current != null) {
                try {
                    current.send(payloadJson);
                } catch (RuntimeException failure) {
                    detachStream(current);
                }
            }
        }

        public void closeStream() {
            NotificationSink current;
            synchronized (this) {
                current = this.streamSink;
                this.streamSink = null;
            }
            if (current != null) {
                current.close();
            }
        }
    }

    public interface NotificationSink {
        void send(String jsonPayload);
        void close();
    }
}
