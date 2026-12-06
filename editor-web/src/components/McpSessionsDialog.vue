<template>
  <el-dialog
    :model-value="modelValue"
    title="活跃连接会话"
    width="min(620px, calc(100vw - 32px))"
    :close-icon="CloseIcon"
    :close-on-click-modal="false"
    destroy-on-close
    append-to-body
    class="mcp-sessions-dialog"
    @update:model-value="$emit('update:modelValue', $event)"
  >
    <div v-loading="loading" class="mcp-sessions-body">
      <el-empty
        v-if="!loading && !sessions.length"
        :image-size="48"
        description="当前没有活跃的 MCP 会话"
        data-testid="mcp-sessions-empty"
      />

      <div v-else class="mcp-sessions-list" data-testid="mcp-sessions-list">
        <div
          v-for="session in sessions"
          :key="session.id"
          class="mcp-session-row"
          data-testid="mcp-session-item"
        >
          <div class="mcp-session-main">
            <div class="mcp-session-title-row">
              <span class="mcp-session-client">
                {{ formatClientLabel(session) }}
              </span>
              <span
                class="mcp-session-transport"
                :class="transportClass(session)"
              >
                {{ formatTransportLabel(session) }}
              </span>
              <span class="mcp-session-protocol">{{ session.protocolVersion }}</span>
            </div>

            <div class="mcp-session-meta-row">
              <code class="mcp-session-id" :title="session.id">ID: {{ shortenSessionId(session.id) }}</code>
              <span>建立于 {{ formatTimestamp(session.createdAt) }}</span>
              <span>最近活跃 {{ formatTimestamp(session.lastAccessAt) }}</span>
            </div>
          </div>

          <el-button
            size="small"
            text
            type="danger"
            :loading="removingId === session.id"
            :disabled="clearingAll"
            data-testid="mcp-session-remove"
            @click="removeSession(session.id)"
          >
            断开
          </el-button>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="mcp-sessions-footer">
        <span class="mcp-sessions-summary">
          活跃会话：{{ sessions.length }} / {{ maxSessions }}
        </span>
        <div class="mcp-sessions-actions">
          <el-button size="small" :disabled="loading" data-testid="mcp-sessions-refresh" @click="loadSessions">
            刷新
          </el-button>
          <el-button
            v-if="sessions.length > 0"
            size="small"
            text
            type="danger"
            :loading="clearingAll"
            :disabled="loading"
            data-testid="mcp-sessions-clear-all"
            @click="clearAllSessions"
          >
            断开全部
          </el-button>
          <el-button size="small" type="primary" @click="$emit('update:modelValue', false)">
            关闭
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, watch } from "vue";
import { rpc } from "../bridge/rpc";
import { CloseIcon } from "../icons";
import type { McpSessionInfo, McpSessionsResponse } from "../mcp";
import { notify } from "../notifications";

const props = defineProps<{
  modelValue: boolean;
}>();

const emit = defineEmits<{
  "update:modelValue": [value: boolean];
  updated: [activeSessions: number];
}>();

const loading = ref(false);
const clearingAll = ref(false);
const removingId = ref("");
const sessions = ref<McpSessionInfo[]>([]);
const maxSessions = ref(10);

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      void loadSessions();
    }
  },
  { immediate: true },
);

async function loadSessions(): Promise<void> {
  loading.value = true;
  try {
    const res = await rpc.request<McpSessionsResponse>("mcp.sessions.list");
    sessions.value = Array.isArray(res.sessions) ? res.sessions : [];
    maxSessions.value = typeof res.maxSessions === "number" && res.maxSessions > 0 ? res.maxSessions : 10;
    emit("updated", res.activeSessions ?? sessions.value.length);
  } catch (error) {
    notify.error(error instanceof Error && error.message ? error.message : "加载 MCP 会话列表失败", { title: "MCP 会话加载失败" });
  } finally {
    loading.value = false;
  }
}

async function removeSession(sessionId: string): Promise<void> {
  removingId.value = sessionId;
  try {
    const res = await rpc.request<{ removed: boolean; activeSessions: number }>("mcp.sessions.remove", { sessionId });
    sessions.value = sessions.value.filter((item) => item.id !== sessionId);
    emit("updated", res.activeSessions ?? sessions.value.length);
    notify.success("已断开该 MCP 会话");
  } catch (error) {
    notify.error(error instanceof Error && error.message ? error.message : "断开 MCP 会话失败", { title: "断开 MCP 会话失败" });
  } finally {
    removingId.value = "";
  }
}

async function clearAllSessions(): Promise<void> {
  clearingAll.value = true;
  try {
    const res = await rpc.request<{ cleared: boolean; activeSessions: number }>("mcp.sessions.clear");
    let nextSessions: McpSessionInfo[] = [];
    let nextCount = res.activeSessions ?? 0;
    try {
      const latest = await rpc.request<McpSessionsResponse>("mcp.sessions.list");
      nextSessions = Array.isArray(latest.sessions) ? latest.sessions : [];
      nextCount = latest.activeSessions ?? nextSessions.length;
    } catch {
      nextSessions = [];
    }
    sessions.value = nextSessions;
    emit("updated", nextCount);
    notify.success("已断开全部 MCP 会话");
  } catch (error) {
    notify.error(error instanceof Error && error.message ? error.message : "断开 MCP 会话失败", { title: "断开 MCP 会话失败" });
  } finally {
    clearingAll.value = false;
  }
}

function formatClientLabel(session: McpSessionInfo): string {
  const name = session.clientName?.trim();
  const version = session.clientVersion?.trim();
  if (!name) return "未知客户端";
  return version ? `${name} (${version})` : name;
}

function transportClass(session: McpSessionInfo): string {
  if (session.initialized === false) return "is-handshake";
  return session.hasStream ? "is-stream" : "is-polling";
}

function formatTransportLabel(session: McpSessionInfo): string {
  if (session.initialized === false) {
    return session.hasStream ? "SSE 握手中" : "待握手";
  }
  return session.hasStream ? "SSE 在线" : "HTTP 会话";
}

function shortenSessionId(id: string): string {
  if (!id || id.length <= 14) return id;
  return `${id.slice(0, 8)}...${id.slice(-4)}`;
}

function formatTimestamp(ms: number): string {
  if (!ms || !Number.isFinite(ms)) return "--";
  const date = new Date(ms);
  const hh = String(date.getHours()).padStart(2, "0");
  const mm = String(date.getMinutes()).padStart(2, "0");
  const ss = String(date.getSeconds()).padStart(2, "0");
  return `${hh}:${mm}:${ss}`;
}
</script>

<style scoped>
.mcp-sessions-body {
  min-height: 140px;
  max-height: 380px;
  overflow-y: auto;
}

.mcp-sessions-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.mcp-session-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: color-mix(in srgb, var(--db-content) 75%, transparent);
}

.mcp-session-main {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.mcp-session-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.mcp-session-client {
  font-size: 13px;
  font-weight: 600;
  color: var(--db-text);
}

.mcp-session-transport {
  font-size: 11px;
  font-weight: 550;
  padding: 1px 7px;
  border-radius: 999px;
}

.mcp-session-transport.is-stream {
  color: var(--db-success, #16a34a);
  background: color-mix(in srgb, var(--db-success, #16a34a) 12%, transparent);
}

.mcp-session-transport.is-handshake {
  color: var(--db-warning, #d97706);
  background: color-mix(in srgb, var(--db-warning, #d97706) 14%, transparent);
}

.mcp-session-transport.is-polling {
  color: var(--db-muted);
  background: color-mix(in srgb, var(--db-text) 6%, transparent);
}

.mcp-session-protocol {
  font-size: 11px;
  color: var(--db-muted);
}

.mcp-session-meta-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  font-size: 11.5px;
  color: var(--db-muted);
}

.mcp-session-id {
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
  font-size: 11px;
  color: var(--db-text-secondary);
}

.mcp-sessions-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.mcp-sessions-summary {
  font-size: 12px;
  color: var(--db-muted);
  font-variant-numeric: tabular-nums;
}

.mcp-sessions-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}
</style>
