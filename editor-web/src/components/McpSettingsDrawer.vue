<template>
  <el-drawer
    :model-value="modelValue"
    title="MCP 服务"
    size="480px"
    class="mcp-settings-drawer"
    @closed="handleClosed"
    @update:model-value="$emit('update:modelValue', $event)"
  >
    <div v-loading="loading" class="mcp-drawer-body">
      <!-- Card 1: 服务 -->
      <section class="settings-section">
        <div class="section-heading">
          <strong>服务</strong>
        </div>

        <div class="compact-setting-row">
          <div class="setting-label">
            <span>启用本机 MCP 服务</span>
            <el-tooltip content="仅监听本机回环地址，通过只读事务向 AI 客户端提供数据库能力。" placement="top">
              <el-icon class="setting-help" tabindex="0" aria-label="启用本机 MCP 服务说明"><HelpCircleIcon /></el-icon>
            </el-tooltip>
          </div>
          <el-switch
            v-model="draft.enabled"
            size="small"
            aria-label="启用本机 MCP 服务"
          />
        </div>

        <div class="compact-setting-row">
          <div class="setting-label">
            <span>服务地址</span>
          </div>
          <div class="mcp-inline-end">
            <code class="mcp-mono mcp-endpoint-text" data-testid="mcp-endpoint-url" :title="endpointUrl">
              {{ endpointUrl }}
            </code>
            <el-button
              size="small"
              text
              class="mcp-inline-action"
              :aria-label="copiedKey === 'endpoint' ? '已复制地址' : '复制地址'"
              @click="copyEndpoint"
            >
              <el-icon><CheckIcon v-if="copiedKey === 'endpoint'" /><CopyIcon v-else /></el-icon>
              <span>{{ copiedKey === "endpoint" ? "已复制" : "复制" }}</span>
            </el-button>
          </div>
        </div>

        <div v-if="activeSessions > 0" class="compact-setting-row">
          <div class="setting-label">
            <button
              type="button"
              class="mcp-session-trigger"
              data-testid="mcp-active-sessions-trigger"
              title="点击查看当前活跃连接会话"
              @click="sessionsDialogOpen = true"
            >
              <span>活跃会话</span>
              <span class="mcp-session-badge">{{ activeSessions }}</span>
            </button>
          </div>
          <el-button
            size="small"
            text
            type="danger"
            :disabled="sessionClearing"
            :loading="sessionClearing"
            data-testid="mcp-drawer-clear-sessions"
            @click="clearActiveSessions"
          >
            断开全部
          </el-button>
        </div>
      </section>

      <!-- Card 2: 数据库授权（只读） -->
      <section class="settings-section">
        <div class="section-heading">
          <strong>数据库授权</strong>
          <el-button
            size="small"
            data-testid="mcp-manage-scope"
            @click="scopeDialogOpen = true"
          >
            管理
          </el-button>
        </div>

        <div v-if="!authorizedConnections.length" class="mcp-scope-empty" data-testid="mcp-scope-empty">
          未授权连接
        </div>

        <div v-else class="mcp-scope-readonly-list" data-testid="mcp-scope-list">
          <div
            v-for="item in authorizedConnections"
            :key="item.profile.id"
            class="mcp-scope-readonly-row"
          >
            <span class="mcp-scope-conn-name" :title="item.profile.name">{{ item.profile.name }}</span>
            <span class="mcp-scope-conn-path" :title="item.path">{{ item.path }}</span>
            <el-tooltip
              v-if="item.missingPassword"
              content="MCP 后台无法弹窗输入密码，请先在连接配置中勾选「记住密码」并保存"
              placement="top"
            >
              <span class="mcp-password-warning">未保存密码</span>
            </el-tooltip>
            <el-button
              size="small"
              text
              type="danger"
              class="mcp-scope-remove-btn"
              data-testid="mcp-remove-scope-item"
              @click="removeAuthorizedConnection(item.profile.id)"
            >
              删除
            </el-button>
          </div>
        </div>
      </section>

      <!-- Card 3: 客户端接入（默认显示真实令牌） -->
      <section class="settings-section">
        <div class="section-heading">
          <strong>客户端接入</strong>
          <el-radio-group v-model="snippetFormat" size="small" aria-label="客户端配置格式">
            <el-radio-button value="json">通用 JSON</el-radio-button>
            <el-radio-button value="codex">Codex</el-radio-button>
            <el-radio-button value="curl">cURL</el-radio-button>
          </el-radio-group>
        </div>

        <pre class="mcp-snippet-preview" data-testid="mcp-snippet-preview">{{ clientSnippet }}</pre>

        <div class="mcp-snippet-actions">
          <el-button
            size="small"
            text
            type="danger"
            :loading="tokenBusy"
            @click="confirmRotateToken"
          >
            重置令牌
          </el-button>
          <el-button
            size="small"
            type="primary"
            text
            :loading="tokenBusy"
            @click="copyClientSnippet"
          >
            <el-icon><CheckIcon v-if="copiedKey === 'snippet'" /><CopyIcon v-else /></el-icon>
            <span>{{ copiedKey === "snippet" ? "已复制配置" : "复制配置" }}</span>
          </el-button>
        </div>
      </section>

      <!-- Card 4: 高级选项（默认折叠，展开为母设置同款卡片行） -->
      <section class="settings-section mcp-advanced-section">
        <button
          type="button"
          class="mcp-advanced-trigger"
          :aria-expanded="advancedOpen"
          data-testid="mcp-advanced-toggle"
          @click="advancedOpen = !advancedOpen"
        >
          <strong>高级选项</strong>
          <el-icon class="mcp-advanced-chevron" :class="{ 'is-open': advancedOpen }" aria-hidden="true">
            <ChevronRightIcon />
          </el-icon>
        </button>

        <div v-if="advancedOpen" class="mcp-advanced-body">
          <div class="compact-setting-row">
            <div class="setting-label"><span>最大会话数量</span></div>
            <el-input-number
              v-model="draft.limits.maxSessions"
              class="compact-number"
              size="small"
              :min="MCP_LIMIT_BOUNDS.maxSessions.min"
              :max="MCP_LIMIT_BOUNDS.maxSessions.max"
              controls-position="right"
              aria-label="最大会话数量"
            >
              <template #increase-icon><ChevronUpIcon /></template>
              <template #decrease-icon><ChevronDownIcon /></template>
            </el-input-number>
          </div>

          <div class="compact-setting-row">
            <div class="setting-label"><span>单次最大返回行数</span></div>
            <el-input-number
              v-model="draft.limits.maxRows"
              class="compact-number"
              size="small"
              :min="MCP_LIMIT_BOUNDS.maxRows.min"
              :max="MCP_LIMIT_BOUNDS.maxRows.max"
              controls-position="right"
              aria-label="单次最大返回行数"
            >
              <template #increase-icon><ChevronUpIcon /></template>
              <template #decrease-icon><ChevronDownIcon /></template>
            </el-input-number>
          </div>

          <div class="compact-setting-row">
            <div class="setting-label"><span>查询超时时间（秒）</span></div>
            <el-input-number
              v-model="draft.limits.queryTimeoutSeconds"
              class="compact-number"
              size="small"
              :min="MCP_LIMIT_BOUNDS.queryTimeoutSeconds.min"
              :max="MCP_LIMIT_BOUNDS.queryTimeoutSeconds.max"
              controls-position="right"
              aria-label="查询超时时间（秒）"
            >
              <template #increase-icon><ChevronUpIcon /></template>
              <template #decrease-icon><ChevronDownIcon /></template>
            </el-input-number>
          </div>

          <div class="compact-setting-row">
            <div class="setting-label"><span>单字段最大字符数</span></div>
            <el-input-number
              v-model="draft.limits.maxCellChars"
              class="compact-number"
              size="small"
              :min="MCP_LIMIT_BOUNDS.maxCellChars.min"
              :max="MCP_LIMIT_BOUNDS.maxCellChars.max"
              :step="100"
              controls-position="right"
              aria-label="单字段最大字符数"
            >
              <template #increase-icon><ChevronUpIcon /></template>
              <template #decrease-icon><ChevronDownIcon /></template>
            </el-input-number>
          </div>

          <div class="compact-setting-row">
            <div class="setting-label"><span>最大返回体积（KiB）</span></div>
            <el-input-number
              v-model="payloadKiB"
              class="compact-number"
              size="small"
              :min="16"
              :max="2048"
              :step="32"
              controls-position="right"
              aria-label="最大返回体积（KiB）"
            >
              <template #increase-icon><ChevronUpIcon /></template>
              <template #decrease-icon><ChevronDownIcon /></template>
            </el-input-number>
          </div>
        </div>
      </section>

      <!-- Card 5: Tools 授权（默认折叠） -->
      <section class="settings-section mcp-advanced-section">
        <button
          type="button"
          class="mcp-advanced-trigger"
          :aria-expanded="toolsOpen"
          data-testid="mcp-tools-toggle"
          @click="toolsOpen = !toolsOpen"
        >
          <span class="mcp-tools-trigger-title">
            <strong>Tools 授权</strong>
            <span class="mcp-session-badge">{{ enabledToolsCount }}/{{ toolCatalog.length }}</span>
          </span>
          <el-icon class="mcp-advanced-chevron" :class="{ 'is-open': toolsOpen }" aria-hidden="true">
            <ChevronRightIcon />
          </el-icon>
        </button>

        <div v-if="toolsOpen" class="mcp-advanced-body" data-testid="mcp-tools-list">
          <div
            v-for="tool in toolCatalog"
            :key="tool.name"
            class="compact-setting-row mcp-tool-row"
            data-testid="mcp-tool-row"
          >
            <div class="setting-label mcp-tool-label">
              <img
                v-if="toolIcon(tool.name)"
                :src="toolIcon(tool.name)"
                class="mcp-tool-icon"
                alt=""
                aria-hidden="true"
              />
              <code class="mcp-mono mcp-tool-name" :title="tool.name">{{ tool.name }}</code>
              <el-popover
                trigger="hover"
                placement="left"
                :width="340"
                :show-after="120"
                :hide-after="150"
                popper-class="mcp-tool-popover"
              >
                <template #reference>
                  <el-icon class="setting-help mcp-tool-info" tabindex="0" :aria-label="`${tool.name} 说明`">
                    <StatusInfoIcon />
                  </el-icon>
                </template>
                <div class="mcp-tool-pop-body" data-testid="mcp-tool-popover-body">
                  <div class="mcp-tool-pop-header">
                    <code class="mcp-mono mcp-tool-pop-name">{{ tool.name }}</code>
                  </div>
                  <div class="mcp-tool-pop-desc">{{ tool.description }}</div>
                  <div class="mcp-tool-pop-section">
                    <div class="mcp-tool-pop-section-title">parameters:</div>
                    <div v-if="!tool.parameters?.length" class="mcp-tool-pop-empty">无参数</div>
                    <div v-else class="mcp-tool-pop-params">
                      <div v-for="param in tool.parameters" :key="param.name" class="mcp-tool-param-item">
                        <div class="mcp-tool-param-head">
                          <code class="mcp-mono mcp-tool-param-name">{{ param.name }}</code>
                          <span class="mcp-tool-param-type">[{{ param.type }}]</span>
                          <span v-if="param.required" class="mcp-tool-param-required" title="必填">*</span>
                        </div>
                        <div class="mcp-tool-param-desc">{{ param.description }}</div>
                      </div>
                    </div>
                  </div>
                </div>
              </el-popover>
            </div>
            <el-switch
              :model-value="isMcpToolEnabled(draft, tool.name)"
              size="small"
              :aria-label="`授权工具 ${tool.name}`"
              @update:model-value="onToggleTool(tool.name, Boolean($event))"
            />
          </div>
        </div>
      </section>
    </div>

    <template #footer>
      <div class="mcp-drawer-footer">
        <span v-if="isDirty" class="mcp-dirty-hint">未保存更改</span>
        <span v-else />
        <div class="mcp-footer-actions">
          <el-button v-if="isDirty" :disabled="saving" @click="resetDraft">重置</el-button>
          <el-button
            type="primary"
            :loading="saving"
            :disabled="loading"
            @click="saveConfig"
          >
            保存配置
          </el-button>
        </div>
      </div>
    </template>

    <McpScopeDialog
      v-model="scopeDialogOpen"
      :scope="draft.scope"
      :systems="systems"
      :environments="environments"
      :profiles="profiles"
      :providers="providers"
      :password-status-map="passwordStatusMap"
      @confirm="applyScopeDraft"
    />

    <McpSessionsDialog
      v-model="sessionsDialogOpen"
      @updated="onSessionsUpdated"
    />
  </el-drawer>
</template>

<script setup lang="ts">
import { ElMessageBox } from "element-plus";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { rpc } from "../bridge/rpc";
import { writeClipboardText } from "../clipboard";
import {
  CheckIcon,
  ChevronDownIcon,
  ChevronRightIcon,
  ChevronUpIcon,
  CopyIcon,
  HelpCircleIcon,
  StatusInfoIcon,
} from "../icons";
import {
  MCP_LIMIT_BOUNDS,
  MCP_TOOL_CATALOG,
  buildMcpClientSnippet,
  cloneMcpConfig,
  computeEffectiveAuthorizedProfileIds,
  createDefaultMcpConfig,
  isMcpToolEnabled,
  setMcpToolEnabled,
  toggleProfileScope,
  type McpClientSnippetFormat,
  type McpConfig,
  type McpPasswordStatus,
  type McpScope,
  type McpStatusResponse,
  type McpTokenResponse,
} from "../mcp";
import { notify } from "../notifications";
import type { ConnectionEnvironment, ConnectionSystem, ProviderInfo, SavedProfile } from "../types";
import McpScopeDialog from "./McpScopeDialog.vue";
import McpSessionsDialog from "./McpSessionsDialog.vue";
import iconDescribeObject from "../assets/mcp-tools/describe_object.png";
import iconExecuteQuery from "../assets/mcp-tools/execute_query.png";
import iconExplainSql from "../assets/mcp-tools/explain_sql.png";
import iconGetActiveEditorContext from "../assets/mcp-tools/get_active_editor_context.png";
import iconGetObjectDdl from "../assets/mcp-tools/get_object_ddl.png";
import iconListConnections from "../assets/mcp-tools/list_connections.png";
import iconListNamespaces from "../assets/mcp-tools/list_namespaces.png";
import iconOpenSqlInEditor from "../assets/mcp-tools/open_sql_in_editor.png";
import iconSearchObjects from "../assets/mcp-tools/search_objects.png";
import iconValidateSql from "../assets/mcp-tools/validate_sql.png";

const MCP_TOOL_ICONS: Record<string, string> = {
  list_connections: iconListConnections,
  list_namespaces: iconListNamespaces,
  search_objects: iconSearchObjects,
  describe_object: iconDescribeObject,
  get_object_ddl: iconGetObjectDdl,
  validate_sql: iconValidateSql,
  explain_sql: iconExplainSql,
  execute_query: iconExecuteQuery,
  open_sql_in_editor: iconOpenSqlInEditor,
  get_active_editor_context: iconGetActiveEditorContext,
};

function toolIcon(name: string): string {
  return MCP_TOOL_ICONS[name] ?? "";
}

const props = defineProps<{
  modelValue: boolean;
  systems: ConnectionSystem[];
  environments: ConnectionEnvironment[];
  profiles: SavedProfile[];
  providers: ProviderInfo[];
}>();

defineEmits<{
  "update:modelValue": [value: boolean];
}>();

const loading = ref(false);
const saving = ref(false);
const tokenBusy = ref(false);
const sessionClearing = ref(false);
const status = ref<McpStatusResponse | null>(null);
const draft = ref<McpConfig>(createDefaultMcpConfig());
const baselineJson = ref(JSON.stringify(createDefaultMcpConfig()));
const revealedToken = ref("");
const snippetFormat = ref<McpClientSnippetFormat>("json");
const advancedOpen = ref(false);
const toolsOpen = ref(false);
const scopeDialogOpen = ref(false);
const sessionsDialogOpen = ref(false);
const copiedKey = ref<"" | "endpoint" | "snippet">("");
let copiedTimer: ReturnType<typeof setTimeout> | null = null;

const endpointUrl = computed(() => status.value?.endpointUrl || "http://127.0.0.1:8088/mcp");
const activeSessions = computed(() => status.value?.activeSessions ?? 0);
const isDirty = computed(() => JSON.stringify(cloneMcpConfig(draft.value)) !== baselineJson.value);
const toolCatalog = computed(() =>
  status.value?.tools && status.value.tools.length > 0 ? status.value.tools : MCP_TOOL_CATALOG,
);
const enabledToolsCount = computed(() =>
  toolCatalog.value.filter((tool) => isMcpToolEnabled(draft.value, tool.name)).length,
);

const clientSnippet = computed(() =>
  buildMcpClientSnippet(
    snippetFormat.value,
    endpointUrl.value,
    true,
    revealedToken.value || undefined,
  ),
);

const payloadKiB = computed({
  get: () => Math.max(16, Math.round((draft.value.limits.maxPayloadBytes || 262144) / 1024)),
  set: (kib: number | undefined) => {
    const clampedKiB = Math.max(16, Math.min(2048, Math.round(kib ?? 256)));
    draft.value.limits.maxPayloadBytes = clampedKiB * 1024;
  },
});

const passwordStatusMap = computed<Record<string, McpPasswordStatus | undefined>>(() => {
  const fromServer = status.value?.passwordStatus;
  if (fromServer) return fromServer;
  const fallback: Record<string, McpPasswordStatus> = {};
  for (const profile of props.profiles) {
    const usesPassword = profile.providerId !== "sqlite";
    fallback[profile.id] = {
      requiresPassword: usesPassword,
      hasSavedPassword: !usesPassword || Boolean(profile.rememberPassword),
    };
  }
  return fallback;
});

const authorizedConnections = computed(() => {
  const allowedIds = computeEffectiveAuthorizedProfileIds(
    draft.value.scope,
    props.environments,
    props.profiles,
  );
  const systemMap = new Map(props.systems.map((item) => [item.id, item]));
  const envMap = new Map(props.environments.map((item) => [item.id, item]));
  return props.profiles
    .filter((profile) => allowedIds.has(profile.id))
    .map((profile) => {
      const env = envMap.get(profile.environmentId);
      const sys = env ? systemMap.get(env.systemId) : undefined;
      const pwdStatus = passwordStatusMap.value[profile.id];
      const missingPassword = Boolean(pwdStatus && pwdStatus.requiresPassword && !pwdStatus.hasSavedPassword);
      const pathParts = [sys?.name, env?.name].filter(Boolean);
      return {
        profile,
        path: pathParts.join(" / "),
        missingPassword,
      };
    });
});

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      void loadStatus();
    } else {
      revealedToken.value = "";
    }
  },
  { immediate: true },
);

onBeforeUnmount(() => {
  if (copiedTimer) clearTimeout(copiedTimer);
});

function markCopied(key: "endpoint" | "snippet"): void {
  copiedKey.value = key;
  if (copiedTimer) clearTimeout(copiedTimer);
  copiedTimer = setTimeout(() => {
    copiedKey.value = "";
    copiedTimer = null;
  }, 1500);
}

function handleClosed(): void {
  revealedToken.value = "";
  advancedOpen.value = false;
  toolsOpen.value = false;
  scopeDialogOpen.value = false;
  sessionsDialogOpen.value = false;
  copiedKey.value = "";
}

async function loadStatus(): Promise<void> {
  loading.value = true;
  try {
    const response = await rpc.request<McpStatusResponse>("mcp.config.get");
    applyStatusResponse(response);
    try {
      await ensureRevealedToken();
    } catch {
      // Keep drawer usable with token placeholder; copyClientSnippet retries reveal.
    }
  } catch (error) {
    notify.error(errorMessage(error, "加载 MCP 配置失败"), { title: "MCP 配置加载失败" });
  } finally {
    loading.value = false;
  }
}

function applyStatusResponse(response: McpStatusResponse): void {
  status.value = response;
  const normalized = cloneMcpConfig(response.config);
  draft.value = normalized;
  baselineJson.value = JSON.stringify(normalized);
}

function resetDraft(): void {
  if (!status.value) return;
  draft.value = cloneMcpConfig(status.value.config);
}

async function saveConfig(): Promise<void> {
  saving.value = true;
  try {
    const normalized = cloneMcpConfig(draft.value);
    const response = await rpc.request<McpStatusResponse>("mcp.config.update", normalized);
    applyStatusResponse(response);
    notify.success("MCP 配置已保存");
  } catch (error) {
    notify.error(errorMessage(error, "保存 MCP 配置失败"), { title: "MCP 配置保存失败" });
  } finally {
    saving.value = false;
  }
}

async function copyEndpoint(): Promise<void> {
  try {
    await writeClipboardText(endpointUrl.value);
    markCopied("endpoint");
    notify.success("已复制 MCP 地址");
  } catch (error) {
    notify.toastError(errorMessage(error, "复制地址失败"));
  }
}

async function ensureRevealedToken(): Promise<string> {
  if (revealedToken.value) return revealedToken.value;
  tokenBusy.value = true;
  try {
    const res = await rpc.request<McpTokenResponse>("mcp.token.reveal");
    revealedToken.value = res.token;
    if (status.value) {
      status.value = {
        ...status.value,
        tokenConfigured: res.tokenConfigured,
        maskedToken: res.maskedToken,
      };
    }
    return res.token;
  } finally {
    tokenBusy.value = false;
  }
}

async function confirmRotateToken(): Promise<void> {
  try {
    await ElMessageBox.confirm(
      "重置令牌后，旧令牌将立即失效并断开所有活跃的 MCP 会话。是否继续？",
      "重置 MCP 访问令牌",
      {
        type: "warning",
        confirmButtonText: "确认重置",
        cancelButtonText: "取消",
      },
    );
  } catch {
    return;
  }
  tokenBusy.value = true;
  try {
    const res = await rpc.request<McpTokenResponse>("mcp.token.rotate");
    revealedToken.value = res.token;
    if (status.value) {
      status.value = {
        ...status.value,
        tokenConfigured: res.tokenConfigured,
        maskedToken: res.maskedToken,
        activeSessions: res.activeSessions ?? 0,
      };
    }
    notify.success("MCP 访问令牌已重置");
  } catch (error) {
    notify.error(errorMessage(error, "重置 MCP 访问令牌失败"), { title: "MCP 令牌重置失败" });
  } finally {
    tokenBusy.value = false;
  }
}

async function copyClientSnippet(): Promise<void> {
  try {
    const token = await ensureRevealedToken();
    const snippet = buildMcpClientSnippet(
      snippetFormat.value,
      endpointUrl.value,
      true,
      token,
    );
    await writeClipboardText(snippet);
    markCopied("snippet");
    notify.success("已复制客户端配置片段");
  } catch (error) {
    notify.toastError(errorMessage(error, "复制客户端配置失败"));
  }
}

async function clearActiveSessions(): Promise<void> {
  sessionClearing.value = true;
  try {
    const res = await rpc.request<{ cleared: boolean; activeSessions: number }>("mcp.sessions.clear");
    if (status.value) {
      status.value = { ...status.value, activeSessions: res.activeSessions };
    }
    notify.success("已断开全部 MCP 会话");
  } catch (error) {
    notify.error(errorMessage(error, "断开 MCP 会话失败"), { title: "MCP 会话操作失败" });
  } finally {
    sessionClearing.value = false;
  }
}

function applyScopeDraft(nextScope: McpScope): void {
  draft.value.scope = {
    systemIds: [...nextScope.systemIds],
    environmentIds: [...nextScope.environmentIds],
    profileIds: [...nextScope.profileIds],
  };
}

function removeAuthorizedConnection(profileId: string): void {
  draft.value.scope = toggleProfileScope(
    draft.value.scope,
    profileId,
    false,
    props.environments,
    props.profiles,
  );
}

function onToggleTool(toolName: string, enabled: boolean): void {
  setMcpToolEnabled(draft.value, toolName, enabled);
}

function onSessionsUpdated(count: number): void {
  if (status.value) {
    status.value = { ...status.value, activeSessions: count };
  }
}

function errorMessage(error: unknown, fallback: string): string {
  if (error instanceof Error && error.message) return error.message;
  return fallback;
}
</script>

<style scoped>
.mcp-drawer-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

/* Matches parent SettingsDrawer.vue .settings-section */
.settings-section {
  padding: 16px;
  border: 1px solid var(--db-border-soft);
  border-radius: 14px;
  background: var(--db-content);
  background: color-mix(in srgb, var(--db-content) 82%, transparent);
}

.section-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.section-heading strong {
  font-size: 14px;
  font-weight: 650;
  letter-spacing: -0.01em;
}

/* Matches parent SettingsDrawer.vue .compact-setting-row */
.compact-setting-row {
  display: grid;
  grid-template-columns: minmax(142px, 1fr) auto;
  min-height: 40px;
  margin: 0;
  padding: 4px 0;
  align-items: center;
  column-gap: 12px;
  border-bottom: 1px solid var(--db-border-soft);
}

.compact-setting-row:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}

.setting-label {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 5px;
  color: var(--db-text);
  font-size: 12px;
  font-weight: 550;
  line-height: 1.25;
}

.setting-label > span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.setting-help {
  flex: none;
  color: var(--db-muted);
  font-size: 13px;
  cursor: help;
}

.setting-help:hover,
.setting-help:focus-visible {
  color: var(--db-accent);
  outline: none;
}

.compact-number {
  width: 132px;
}

.mcp-inline-end {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.mcp-mono {
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.mcp-endpoint-text {
  color: var(--db-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  user-select: text;
}

.mcp-inline-action {
  flex-shrink: 0;
  gap: 4px;
  padding: 0 8px;
}

.mcp-session-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 6px;
  margin-left: -6px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font: inherit;
  cursor: pointer;
  transition: background-color 120ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1));
}

@media (hover: hover) and (pointer: fine) {
  .mcp-session-trigger:hover {
    background: color-mix(in srgb, var(--db-text) 5%, transparent);
  }
}

.mcp-session-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 18px;
  padding: 0 6px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--db-accent);
  background: var(--db-accent-soft);
}

/* Read-only Scope List */
.mcp-scope-empty {
  padding: 12px 0 2px;
  border-top: 1px solid var(--db-border-soft);
  font-size: 12px;
  color: var(--db-muted);
  text-align: center;
}

.mcp-scope-readonly-list {
  display: flex;
  flex-direction: column;
  max-height: 180px;
  overflow-y: auto;
  border-top: 1px solid var(--db-border-soft);
}

.mcp-scope-readonly-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 36px;
  padding: 6px 0;
  border-bottom: 1px solid var(--db-border-soft);
  font-size: 12px;
}

.mcp-scope-readonly-row:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}

.mcp-scope-conn-name {
  font-weight: 550;
  color: var(--db-text);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mcp-scope-conn-path {
  flex: 1;
  min-width: 0;
  font-size: 11.5px;
  color: var(--db-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mcp-scope-provider {
  font-size: 11px;
  color: var(--db-muted);
  flex-shrink: 0;
}

.mcp-password-warning {
  font-size: 11px;
  font-weight: 550;
  padding: 1px 6px;
  border-radius: 5px;
  color: var(--db-warning);
  background: var(--db-warning-soft);
  flex-shrink: 0;
  cursor: help;
}

/* Client Snippet */
.mcp-snippet-preview {
  margin: 0;
  padding: 11px 12px;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: color-mix(in srgb, var(--db-text) 3.5%, transparent);
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--db-text);
  overflow-x: auto;
  white-space: pre;
  user-select: text;
}

.mcp-snippet-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
  margin-top: 10px;
}

/* Collapsible Advanced Card */
.mcp-advanced-section {
  padding: 0;
  overflow: hidden;
}

.mcp-advanced-trigger {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 14px 16px;
  border: 0;
  background: transparent;
  color: var(--db-text);
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: background-color 120ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1));
}

@media (hover: hover) and (pointer: fine) {
  .mcp-advanced-trigger:hover {
    background: color-mix(in srgb, var(--db-text) 4%, transparent);
  }
}

.mcp-advanced-trigger strong {
  font-size: 14px;
  font-weight: 650;
  letter-spacing: -0.01em;
}

.mcp-advanced-chevron {
  color: var(--db-muted);
  font-size: 14px;
  transition: transform 180ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1));
}

.mcp-advanced-chevron.is-open {
  transform: rotate(90deg);
}

.mcp-advanced-body {
  padding: 0 16px 12px;
  border-top: 1px solid var(--db-border-soft);
}

.mcp-scope-remove-btn {
  flex-shrink: 0;
  padding: 0 4px;
}

.mcp-tools-trigger-title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.mcp-tool-label {
  gap: 8px;
}

.mcp-tool-icon {
  width: 18px;
  height: 18px;
  flex-shrink: 0;
  border-radius: 4px;
  object-fit: contain;
}

.mcp-tool-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mcp-tool-pop-body {
  display: flex;
  flex-direction: column;
  font-size: 12px;
  color: var(--db-text);
  line-height: 1.5;
}

.mcp-tool-pop-header {
  padding-bottom: 8px;
  border-bottom: 1px solid var(--db-border-soft);
}

.mcp-tool-pop-name {
  font-size: 12.5px;
  font-weight: 650;
  color: var(--db-text);
}

.mcp-tool-pop-desc {
  padding: 8px 0;
  border-bottom: 1px solid var(--db-border-soft);
  color: var(--db-text-secondary);
}

.mcp-tool-pop-section {
  padding-top: 8px;
}

.mcp-tool-pop-section-title {
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
  font-size: 11.5px;
  font-weight: 600;
  color: var(--db-muted);
  margin-bottom: 6px;
}

.mcp-tool-pop-empty {
  padding-left: 10px;
  font-size: 11.5px;
  color: var(--db-muted);
}

.mcp-tool-pop-params {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 220px;
  overflow-y: auto;
  padding-left: 10px;
}

.mcp-tool-param-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.mcp-tool-param-head {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}

.mcp-tool-param-name {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--db-text);
}

.mcp-tool-param-type {
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
  font-size: 11px;
  color: var(--db-accent);
}

.mcp-tool-param-required {
  font-size: 12px;
  font-weight: 700;
  color: var(--el-color-danger, #ef4444);
  line-height: 1;
}

.mcp-tool-param-desc {
  font-size: 11.5px;
  color: var(--db-text-secondary);
  line-height: 1.4;
}

/* Footer */
.mcp-drawer-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.mcp-dirty-hint {
  font-size: 12px;
  color: var(--db-warning);
  font-weight: 550;
}

.mcp-footer-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>
