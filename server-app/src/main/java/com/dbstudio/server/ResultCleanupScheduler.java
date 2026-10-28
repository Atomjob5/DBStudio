package com.dbstudio.server;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Delays only unexpected-disconnect cleanup; deferred, protected results belong to Workspace. */
final class ResultCleanupScheduler implements AutoCloseable {
    private final ScheduledExecutorService scheduler;
    private final Map<String, Ticket> pending = new HashMap<String, Ticket>();

    ResultCleanupScheduler(ScheduledExecutorService scheduler) { this.scheduler = scheduler; }

    synchronized void disconnected(final Workspace workspace) {
        Ticket existing = pending.get(workspace.id());
        if (existing != null && existing.workspace == workspace
                && existing.generation == workspace.disconnectionGeneration()) return;
        cancel(workspace.id());
        final Ticket ticket = new Ticket(workspace, workspace.disconnectionGeneration());
        pending.put(workspace.id(), ticket);
        ticket.future = scheduler.schedule(() -> {
            synchronized (ResultCleanupScheduler.this) {
                if (pending.get(workspace.id()) != ticket) return;
                pending.remove(workspace.id());
            }
            workspace.releaseDisconnectedResults(ticket.generation);
        }, 30L, TimeUnit.SECONDS);
    }

    synchronized void cancel(String workspaceId) {
        Ticket ticket = pending.remove(workspaceId);
        if (ticket != null && ticket.future != null) ticket.future.cancel(false);
    }

    @Override public synchronized void close() {
        for (String id : new java.util.ArrayList<String>(pending.keySet())) cancel(id);
    }

    private static final class Ticket {
        final Workspace workspace;
        final long generation;
        ScheduledFuture<?> future;
        Ticket(Workspace workspace, long generation) { this.workspace = workspace; this.generation = generation; }
    }
}
