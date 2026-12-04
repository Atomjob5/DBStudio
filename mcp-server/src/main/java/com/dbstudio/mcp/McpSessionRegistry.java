package com.dbstudio.mcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MCP Streamable HTTP 会话注册表。
 *
 * <p>跟踪活跃的 {@code Mcp-Session-Id} 及其可选的 SSE 推送通道，支持握手超时清理、
 * 空闲过期回收、SSE 心跳探活与异常断连即时清理、基于优先级的满额驱逐，以及令牌重置 / 服务关闭时一键注销全部会话。</p>
 */
public final class McpSessionRegistry implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(McpSessionRegistry.class);

    private static final long HANDSHAKE_GRACE_MILLIS = TimeUnit.SECONDS.toMillis(5);
    private static final long UNINITIALIZED_SESSION_TTL_MILLIS = TimeUnit.SECONDS.toMillis(15);
    private static final long UNINITIALIZED_STREAM_TTL_MILLIS = TimeUnit.MINUTES.toMillis(2);
    private static final long DISCONNECTED_STREAM_TTL_MILLIS = TimeUnit.SECONDS.toMillis(5);
    private static final long SESSION_TTL_MILLIS = TimeUnit.MINUTES.toMillis(15);
    private static final long STREAM_SESSION_TTL_MILLIS = TimeUnit.MINUTES.toMillis(30);
    private static final long STALE_EVICT_NON_STREAM_IDLE_MILLIS = TimeUnit.MINUTES.toMillis(2);
    private static final long STALE_EVICT_STREAM_IDLE_MILLIS = TimeUnit.MINUTES.toMillis(5);
    private static final long DEFAULT_HEARTBEAT_INTERVAL_MILLIS = TimeUnit.SECONDS.toMillis(5);

    private final Map<String, McpSession> sessions = new ConcurrentHashMap<String, McpSession>();
    private final ScheduledExecutorService reaper;
    private final long handshakeGraceMillis;
    private final long uninitializedSessionTtlMillis;
    private final long uninitializedStreamTtlMillis;
    private final long sessionTtlMillis;
    private final long streamSessionTtlMillis;
    private final long disconnectedStreamTtlMillis;
    private final long staleEvictNonStreamIdleMillis;
    private final long staleEvictStreamIdleMillis;

    public McpSessionRegistry() {
        this(HANDSHAKE_GRACE_MILLIS,
                UNINITIALIZED_SESSION_TTL_MILLIS,
                UNINITIALIZED_STREAM_TTL_MILLIS,
                SESSION_TTL_MILLIS,
                STREAM_SESSION_TTL_MILLIS,
                DISCONNECTED_STREAM_TTL_MILLIS,
                STALE_EVICT_NON_STREAM_IDLE_MILLIS,
                STALE_EVICT_STREAM_IDLE_MILLIS,
                DEFAULT_HEARTBEAT_INTERVAL_MILLIS);
    }

    McpSessionRegistry(long handshakeGraceMillis,
                       long uninitializedSessionTtlMillis,
                       long uninitializedStreamTtlMillis,
                       long sessionTtlMillis,
                       long streamSessionTtlMillis,
                       long disconnectedStreamTtlMillis,
                       long staleEvictNonStreamIdleMillis,
                       long staleEvictStreamIdleMillis,
                       long heartbeatIntervalMillis) {
        this.handshakeGraceMillis = Math.max(0L, handshakeGraceMillis);
        this.uninitializedSessionTtlMillis = Math.max(1L, uninitializedSessionTtlMillis);
        this.uninitializedStreamTtlMillis = Math.max(1L, uninitializedStreamTtlMillis);
        this.sessionTtlMillis = Math.max(1L, sessionTtlMillis);
        this.streamSessionTtlMillis = Math.max(1L, streamSessionTtlMillis);
        this.disconnectedStreamTtlMillis = Math.max(1L, disconnectedStreamTtlMillis);
        this.staleEvictNonStreamIdleMillis = Math.max(0L, staleEvictNonStreamIdleMillis);
        this.staleEvictStreamIdleMillis = Math.max(0L, staleEvictStreamIdleMillis);
        long intervalMillis = Math.max(1L, heartbeatIntervalMillis);
        this.reaper = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "dbstudio-mcp-session-reaper");
                thread.setDaemon(true);
                return thread;
            }
        });
        this.reaper.scheduleAtFixedRate(new Runnable() {
            @Override public void run() {
                try {
                    probeStreams();
                    evictExpired();
                } catch (Throwable failure) {
                    LOG.warn("MCP 会话后台巡检任务异常", failure);
                }
            }
        }, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    public McpSession create(String protocolVersion) {
        return tryCreate(protocolVersion, "", "", 0);
    }

    public McpSession tryCreate(String protocolVersion, String clientName,
                                String clientVersion, int maxSessions) {
        evictExpired();
        if (maxSessions > 0 && sessions.size() >= maxSessions) {
            probeStreams();
            evictExpired();
        }
        synchronized (this) {
            evictExpired();
            while (maxSessions > 0 && sessions.size() >= maxSessions) {
                if (!evictOneIdleSession(System.currentTimeMillis())) {
                    break;
                }
            }
            if (maxSessions > 0 && sessions.size() >= maxSessions) {
                int streamingSessions = 0;
                int uninitializedSessions = 0;
                int disconnectedSessions = 0;
                int inFlightSessions = 0;
                int withToolCallsSessions = 0;
                Map<String, Integer> clientCounts = new LinkedHashMap<String, Integer>();
                for (McpSession existing : sessions.values()) {
                    if (existing.hasStream()) {
                        streamingSessions++;
                    }
                    if (!existing.isInitialized()) {
                        uninitializedSessions++;
                    }
                    if (existing.isStreamDisconnected()) {
                        disconnectedSessions++;
                    }
                    if (existing.inFlightRequests() > 0) {
                        inFlightSessions++;
                    }
                    if (existing.toolCallCount() > 0L) {
                        withToolCallsSessions++;
                    }
                    String clientKey = formatClient(existing);
                    Integer previous = clientCounts.get(clientKey);
                    clientCounts.put(clientKey, Integer.valueOf(previous == null ? 1 : previous.intValue() + 1));
                }
                McpSession rejected = new McpSession("rejected", protocolVersion, clientName, clientVersion);
                LOG.warn("MCP 会话数已达上限，拒绝新连接 errorCode=-32002 client={} activeSessions={}/{} streaming={} uninitialized={} disconnected={} inFlight={} withToolCalls={} clients={}",
                        formatClient(rejected), Integer.valueOf(sessions.size()),
                        Integer.valueOf(maxSessions), Integer.valueOf(streamingSessions),
                        Integer.valueOf(uninitializedSessions), Integer.valueOf(disconnectedSessions),
                        Integer.valueOf(inFlightSessions), Integer.valueOf(withToolCallsSessions),
                        clientCounts);
                return null;
            }
            String id = UUID.randomUUID().toString();
            McpSession session = new McpSession(id, protocolVersion, clientName, clientVersion);
            sessions.put(id, session);
            String capacity = maxSessions > 0
                    ? sessions.size() + "/" + maxSessions
                    : String.valueOf(sessions.size());
            LOG.info("MCP 会话已创建 sessionId={} client={} protocol={} activeSessions={}",
                    id, formatClient(session), protocolVersion, capacity);
            return session;
        }
    }

    public List<McpSession> listSessions() {
        probeStreams();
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
        String expiredReason = expirationReason(session, System.currentTimeMillis());
        if (expiredReason != null) {
            remove(sessionId, expiredReason);
            return null;
        }
        session.touch();
        return session;
    }

    public boolean remove(String sessionId) {
        return remove(sessionId, "removed");
    }

    public boolean remove(String sessionId, String reason) {
        if (sessionId == null) return false;
        McpSession removed = sessions.remove(sessionId);
        if (removed == null) return false;
        boolean hadStream = removed.hasStream();
        removed.closeStream();
        LOG.info("MCP 会话已注销 sessionId={} client={} reason={} hadStream={} activeSessions={}",
                removed.id(), formatClient(removed),
                reason == null || reason.trim().isEmpty() ? "removed" : reason,
                Boolean.valueOf(hadStream), Integer.valueOf(sessions.size()));
        return true;
    }

    public int activeCount() {
        evictExpired();
        return sessions.size();
    }

    public void probeStreams() {
        for (McpSession session : new ArrayList<McpSession>(sessions.values())) {
            if (session.hasStream()) {
                if (!session.probeStream()) {
                    onStreamDisconnected(session);
                }
            }
        }
    }

    public void onStreamDisconnected(McpSession session) {
        if (session != null && !session.hasStream() && !session.isInitialized()
                && session.inFlightRequests() == 0) {
            remove(session.id(), "stream_disconnected");
        }
    }

    public void broadcastNotification(String payloadJson) {
        for (McpSession session : new ArrayList<McpSession>(sessions.values())) {
            session.sendNotification(payloadJson);
        }
    }

    public void invalidateAll() {
        invalidateAll("invalidate_all");
    }

    public int invalidateAll(String reason) {
        int count = 0;
        for (String id : new ArrayList<String>(sessions.keySet())) {
            if (remove(id, reason)) {
                count++;
            }
        }
        return count;
    }

    private void evictExpired() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, McpSession>> iterator = sessions.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, McpSession> entry = iterator.next();
            McpSession session = entry.getValue();
            String reason = expirationReason(session, now);
            if (reason != null) {
                iterator.remove();
                session.closeStream();
                long idleMs = Math.max(0L, now - session.lastAccessAt());
                if ("stream_disconnected_timeout".equals(reason) && session.streamDisconnectedAt() > 0L) {
                    long disconnectedMs = Math.max(0L, now - session.streamDisconnectedAt());
                    LOG.info("MCP 会话已超时回收 sessionId={} client={} reason={} disconnectedMs={} idleMs={} activeSessions={}",
                            session.id(), formatClient(session), reason,
                            Long.valueOf(disconnectedMs), Long.valueOf(idleMs),
                            Integer.valueOf(sessions.size()));
                } else {
                    LOG.info("MCP 会话已超时回收 sessionId={} client={} reason={} idleMs={} activeSessions={}",
                            session.id(), formatClient(session), reason,
                            Long.valueOf(idleMs), Integer.valueOf(sessions.size()));
                }
            }
        }
    }

    private boolean evictOneIdleSession(long now) {
        McpSession candidate = null;
        int bestTier = Integer.MAX_VALUE;
        String bestReason = null;
        long bestToolCalls = Long.MAX_VALUE;
        long bestTimestamp = Long.MAX_VALUE;

        for (McpSession session : sessions.values()) {
            if (session.inFlightRequests() > 0) {
                continue;
            }
            final int tier;
            final String reason;
            final long timestamp;
            final long toolCalls;

            if (!session.hasStream() && session.isStreamDisconnected()) {
                tier = 1;
                reason = "stream_disconnected";
                timestamp = session.streamDisconnectedAt();
                toolCalls = 0L;
            } else if (!session.isInitialized() && !session.hasStream()) {
                if (now - session.createdAt() < handshakeGraceMillis) {
                    continue;
                }
                tier = 2;
                reason = "uninitialized_non_stream";
                timestamp = session.lastAccessAt();
                toolCalls = 0L;
            } else if (!session.isInitialized() && session.hasStream()) {
                if (now - session.createdAt() < handshakeGraceMillis) {
                    continue;
                }
                tier = 3;
                reason = "uninitialized_stream";
                timestamp = session.lastAccessAt();
                toolCalls = 0L;
            } else if (session.isInitialized() && !session.hasStream()) {
                if (now - session.lastAccessAt() < staleEvictNonStreamIdleMillis) {
                    continue;
                }
                tier = 4;
                reason = "idle_non_stream";
                timestamp = session.lastAccessAt();
                toolCalls = session.toolCallCount() > 0L ? 1L : 0L;
            } else {
                if (now - session.lastAccessAt() < staleEvictStreamIdleMillis) {
                    continue;
                }
                tier = 5;
                reason = "idle_stream";
                timestamp = session.lastAccessAt();
                toolCalls = session.toolCallCount() > 0L ? 1L : 0L;
            }

            boolean better = false;
            if (tier < bestTier) {
                better = true;
            } else if (tier == bestTier) {
                if (toolCalls < bestToolCalls) {
                    better = true;
                } else if (toolCalls == bestToolCalls && timestamp < bestTimestamp) {
                    better = true;
                }
            }

            if (better) {
                candidate = session;
                bestTier = tier;
                bestReason = reason;
                bestToolCalls = toolCalls;
                bestTimestamp = timestamp;
            }
        }

        if (candidate == null) {
            return false;
        }

        McpSession removed = sessions.remove(candidate.id());
        if (removed != null) {
            removed.closeStream();
            LOG.info("MCP 会话因名额已满被驱逐 sessionId={} client={} reason={} idleMs={} toolCalls={} activeSessions={}",
                    removed.id(), formatClient(removed), bestReason,
                    Long.valueOf(Math.max(0L, now - removed.lastAccessAt())),
                    Long.valueOf(removed.toolCallCount()),
                    Integer.valueOf(sessions.size()));
            return true;
        }
        return false;
    }

    private String expirationReason(McpSession session, long now) {
        if (session.inFlightRequests() > 0) {
            return null;
        }
        if (session.hasStream()) {
            if (!session.isInitialized()) {
                return (now - session.lastAccessAt() > uninitializedStreamTtlMillis)
                        ? "uninitialized_stream_timeout" : null;
            }
            return (now - session.lastAccessAt() > streamSessionTtlMillis) ? "stream_idle_timeout" : null;
        }
        if (session.streamDisconnectedAt() > 0L) {
            if (!session.isInitialized()) {
                return "stream_disconnected_timeout";
            }
            return (now - session.streamDisconnectedAt() > disconnectedStreamTtlMillis)
                    ? "stream_disconnected_timeout" : null;
        }
        if (!session.isInitialized()) {
            return (now - session.lastAccessAt() > uninitializedSessionTtlMillis)
                    ? "handshake_timeout" : null;
        }
        return (now - session.lastAccessAt() > sessionTtlMillis) ? "idle_timeout" : null;
    }

    private static String formatClient(McpSession session) {
        String name = session.clientName();
        String version = session.clientVersion();
        if (name == null || name.isEmpty()) {
            return "unknown";
        }
        return (version == null || version.isEmpty()) ? name : name + "/" + version;
    }

    @Override
    public void close() {
        reaper.shutdownNow();
        invalidateAll("shutdown");
    }

    public static final class McpSession {
        private final String id;
        private final String protocolVersion;
        private final String clientName;
        private final String clientVersion;
        private final long createdAt;
        private volatile long lastAccessAt;
        private volatile long streamDisconnectedAt;
        private volatile boolean initialized;
        private final AtomicInteger inFlightRequests = new AtomicInteger(0);
        private final AtomicLong toolCallCount = new AtomicLong(0L);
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
        public long streamDisconnectedAt() { return streamDisconnectedAt; }
        public boolean isStreamDisconnected() { return streamSink == null && streamDisconnectedAt > 0L; }
        public boolean isInitialized() { return initialized; }
        public void markInitialized() { this.initialized = true; }
        public void beginRequest() { inFlightRequests.incrementAndGet(); }
        public void endRequest() {
            int updated = inFlightRequests.decrementAndGet();
            if (updated < 0) {
                inFlightRequests.compareAndSet(updated, 0);
            }
        }
        public int inFlightRequests() { return inFlightRequests.get(); }
        public void recordToolCall() { toolCallCount.incrementAndGet(); }
        public long toolCallCount() { return toolCallCount.get(); }

        public synchronized void touch() {
            this.lastAccessAt = System.currentTimeMillis();
            if (this.streamSink == null && this.streamDisconnectedAt > 0L) {
                this.streamDisconnectedAt = 0L;
            }
        }

        public synchronized void attachStream(NotificationSink sink) {
            NotificationSink previous = this.streamSink;
            this.streamSink = sink;
            this.streamDisconnectedAt = 0L;
            if (previous != null && previous != sink) {
                try {
                    previous.close();
                } catch (RuntimeException ignored) {
                }
            }
            touch();
        }

        public synchronized boolean markStreamDisconnected(NotificationSink sink) {
            if (this.streamSink == sink) {
                this.streamSink = null;
                this.streamDisconnectedAt = System.currentTimeMillis();
                return true;
            }
            return false;
        }

        public void detachStream(NotificationSink sink) {
            markStreamDisconnected(sink);
        }

        public boolean hasStream() { return streamSink != null; }

        public boolean probeStream() {
            NotificationSink current = streamSink;
            if (current == null) {
                return false;
            }
            try {
                if (!current.heartbeat()) {
                    markStreamDisconnected(current);
                    return false;
                }
                return true;
            } catch (RuntimeException failure) {
                markStreamDisconnected(current);
                return false;
            }
        }

        public void sendNotification(String payloadJson) {
            NotificationSink current = streamSink;
            if (current != null) {
                try {
                    current.send(payloadJson);
                } catch (RuntimeException failure) {
                    markStreamDisconnected(current);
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
                try {
                    current.close();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    public interface NotificationSink {
        void send(String jsonPayload);
        void close();
        default boolean heartbeat() { return true; }
    }
}
