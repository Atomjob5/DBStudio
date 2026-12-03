package com.dbstudio.mcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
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
    private static final long SESSION_TTL_MILLIS = TimeUnit.MINUTES.toMillis(15);
    private static final long DEFAULT_STALE_EVICT_IDLE_MILLIS = TimeUnit.MINUTES.toMillis(2);

    private final Map<String, McpSession> sessions = new ConcurrentHashMap<String, McpSession>();
    private final ScheduledExecutorService reaper;
    private final long sessionTtlMillis;
    private final long staleEvictIdleMillis;

    public McpSessionRegistry() {
        this(SESSION_TTL_MILLIS, DEFAULT_STALE_EVICT_IDLE_MILLIS);
    }

    McpSessionRegistry(long sessionTtlMillis, long staleEvictIdleMillis) {
        this.sessionTtlMillis = Math.max(1L, sessionTtlMillis);
        this.staleEvictIdleMillis = Math.max(0L, staleEvictIdleMillis);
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
        return tryCreate(protocolVersion, "", "", 0);
    }

    public synchronized McpSession tryCreate(String protocolVersion, String clientName,
                                             String clientVersion, int maxSessions) {
        evictExpired();
        if (maxSessions > 0 && sessions.size() >= maxSessions) {
            evictOneStaleIdleSession(System.currentTimeMillis());
        }
        if (maxSessions > 0 && sessions.size() >= maxSessions) {
            return null;
        }
        String id = UUID.randomUUID().toString();
        McpSession session = new McpSession(id, protocolVersion, clientName, clientVersion);
        sessions.put(id, session);
        return session;
    }

    public List<McpSession> listSessions() {
        evictExpired();
        List<McpSession> list = new ArrayList<McpSession>(sessions.values());
        Collections.sort(list, new Comparator<McpSession>() {
            @Override public int compare(McpSession a, McpSession b) {
                return Long.compare(b.createdAt(), a.createdAt());
            }
        });
        return list;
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

    private void evictOneStaleIdleSession(long now) {
        McpSession oldestStale = null;
        for (McpSession session : sessions.values()) {
            if (session.hasStream()) continue;
            if (now - session.lastAccessAt() < staleEvictIdleMillis) continue;
            if (oldestStale == null || session.lastAccessAt() < oldestStale.lastAccessAt()) {
                oldestStale = session;
            }
        }
        if (oldestStale != null) {
            McpSession removed = sessions.remove(oldestStale.id());
            if (removed != null) {
                removed.closeStream();
            }
        }
    }

    private boolean isExpired(McpSession session) {
        return !session.hasStream() && (System.currentTimeMillis() - session.lastAccessAt() > sessionTtlMillis);
    }

    @Override
    public void close() {
        reaper.shutdownNow();
        invalidateAll();
    }

    public static final class McpSession {
        private final String id;
        private final String protocolVersion;
        private final String clientName;
        private final String clientVersion;
        private final long createdAt;
        private volatile long lastAccessAt;
        private volatile NotificationSink streamSink;

        private McpSession(String id, String protocolVersion, String clientName, String clientVersion) {
            this.id = id;
            this.protocolVersion = protocolVersion;
            this.clientName = clientName == null ? "" : clientName.trim();
            this.clientVersion = clientVersion == null ? "" : clientVersion.trim();
            long now = System.currentTimeMillis();
            this.createdAt = now;
            this.lastAccessAt = now;
        }

        public String id() { return id; }
        public String protocolVersion() { return protocolVersion; }
        public String clientName() { return clientName; }
        public String clientVersion() { return clientVersion; }
        public long createdAt() { return createdAt; }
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
