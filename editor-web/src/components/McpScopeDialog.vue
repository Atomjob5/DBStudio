<template>
  <el-dialog
    :model-value="modelValue"
    title="管理数据库授权"
    width="min(560px, calc(100vw - 32px))"
    :close-icon="CloseIcon"
    :close-on-click-modal="false"
    destroy-on-close
    append-to-body
    class="mcp-scope-dialog"
    @update:model-value="$emit('update:modelValue', $event)"
  >
    <el-input
      v-model="scopeKeyword"
      clearable
      :prefix-icon="SearchIcon"
      :clear-icon="ClearIcon"
      placeholder="筛选系统、环境或连接"
      aria-label="筛选授权连接"
    />

    <div class="mcp-dialog-tree-box">
      <el-empty
        v-if="!filteredTree.length"
        :image-size="48"
        description="没有匹配的连接"
      />

      <div v-else class="mcp-dialog-tree" role="tree" aria-label="数据库授权范围">
        <div v-for="sysNode in filteredTree" :key="sysNode.system.id" class="mcp-tree-system">
          <div class="mcp-tree-row mcp-tree-row--system">
            <button
              type="button"
              class="mcp-tree-disclosure"
              :class="{ 'is-expanded': isSystemExpanded(sysNode.system.id) }"
              :aria-expanded="isSystemExpanded(sysNode.system.id)"
              :aria-label="`${isSystemExpanded(sysNode.system.id) ? '收起' : '展开'}${sysNode.system.name}`"
              @click="toggleSystemExpanded(sysNode.system.id)"
            >
              <el-icon><ChevronRightIcon /></el-icon>
            </button>
            <label class="mcp-tree-check-label">
              <el-checkbox
                :model-value="sysNode.checked"
                :indeterminate="sysNode.indeterminate"
                @change="onToggleSystem(sysNode.system.id, $event === true)"
              />
              <span class="mcp-tree-name">{{ sysNode.system.name }}</span>
            </label>
            <span class="mcp-tree-count">{{ sysNode.selectedCount }}/{{ sysNode.profileCount }}</span>
          </div>

          <div v-if="isSystemExpanded(sysNode.system.id)" class="mcp-tree-children">
            <div v-for="envNode in sysNode.environments" :key="envNode.environment.id" class="mcp-tree-env">
              <label class="mcp-tree-row mcp-tree-row--env">
                <el-checkbox
                  :model-value="envNode.checked"
                  :indeterminate="envNode.indeterminate"
                  @change="onToggleEnvironment(envNode.environment.id, $event === true)"
                />
                <span class="mcp-tree-name">{{ envNode.environment.name }}</span>
                <span class="mcp-tree-count">{{ envNode.profiles.length }}</span>
              </label>

              <div class="mcp-tree-profiles">
                <label
                  v-for="profNode in envNode.profiles"
                  :key="profNode.profile.id"
                  class="mcp-tree-row mcp-tree-row--profile"
                >
                  <el-checkbox
                    :model-value="profNode.checked"
                    @change="onToggleProfile(profNode.profile.id, $event === true)"
                  />
                  <span class="mcp-tree-name">{{ profNode.profile.name }}</span>
                  <span class="mcp-provider-label">{{ providerLabel(profNode.profile.providerId) }}</span>
                  <span
                    v-if="isPasswordMissing(profNode.passwordStatus)"
                    class="mcp-password-warning"
                    title="MCP 后台无法弹窗输入密码，请在连接配置中勾选记住密码"
                  >
                    未保存密码
                  </span>
                </label>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="mcp-dialog-footer">
        <el-button
          text
          type="danger"
          :disabled="isLocalScopeEmpty"
          @click="clearLocalScope"
        >
          清空授权
        </el-button>
        <div class="mcp-dialog-actions">
          <el-button @click="cancel">取消</el-button>
          <el-button type="primary" data-testid="confirm-mcp-scope" @click="confirm">确定</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { ChevronRightIcon, ClearIcon, CloseIcon, SearchIcon } from "../icons";
import {
  isEnvironmentAuthorized,
  isProfileAuthorized,
  isSystemAuthorized,
  toggleEnvironmentScope,
  toggleProfileScope,
  toggleSystemScope,
  type McpPasswordStatus,
  type McpScope,
} from "../mcp";
import type { ConnectionEnvironment, ConnectionSystem, ProviderInfo, SavedProfile } from "../types";

const props = defineProps<{
  modelValue: boolean;
  scope: McpScope;
  systems: ConnectionSystem[];
  environments: ConnectionEnvironment[];
  profiles: SavedProfile[];
  providers: ProviderInfo[];
  passwordStatusMap: Record<string, McpPasswordStatus | undefined>;
}>();

const emit = defineEmits<{
  "update:modelValue": [value: boolean];
  "confirm": [scope: McpScope];
}>();

const localScope = ref<McpScope>({ systemIds: [], environmentIds: [], profileIds: [] });
const scopeKeyword = ref("");
const collapsedSystemIds = ref<Set<string>>(new Set());

watch(
  () => props.modelValue,
  (opened) => {
    if (!opened) return;
    localScope.value = {
      systemIds: [...props.scope.systemIds],
      environmentIds: [...props.scope.environmentIds],
      profileIds: [...props.scope.profileIds],
    };
    scopeKeyword.value = "";
  },
  { immediate: true },
);

const isLocalScopeEmpty = computed(() =>
  localScope.value.systemIds.length === 0
  && localScope.value.environmentIds.length === 0
  && localScope.value.profileIds.length === 0,
);

const filteredTree = computed(() => {
  const keyword = scopeKeyword.value.trim().toLowerCase();
  return props.systems
    .map((system) => {
      const systemMatches = !keyword || system.name.toLowerCase().includes(keyword);
      const envs = props.environments
        .filter((env) => env.systemId === system.id)
        .map((env) => {
          const envMatches = systemMatches || env.name.toLowerCase().includes(keyword);
          const envProfiles = props.profiles
            .filter((profile) => profile.environmentId === env.id)
            .filter((profile) => envMatches || profile.name.toLowerCase().includes(keyword));
          const allProfilesUnderEnv = props.profiles.filter((profile) => profile.environmentId === env.id);
          const selectedCount = allProfilesUnderEnv.filter((profile) =>
            isProfileAuthorized(localScope.value, profile, props.environments),
          ).length;
          const envDirect = isEnvironmentAuthorized(localScope.value, env.id, props.environments);
          const checked = envDirect || (allProfilesUnderEnv.length > 0 && selectedCount === allProfilesUnderEnv.length);
          const indeterminate = !checked && selectedCount > 0;
          return {
            environment: env,
            checked,
            indeterminate,
            profiles: envProfiles.map((profile) => ({
              profile,
              checked: isProfileAuthorized(localScope.value, profile, props.environments),
              passwordStatus: props.passwordStatusMap[profile.id],
            })),
          };
        })
        .filter((envNode) => envNode.profiles.length > 0 || (systemMatches && !keyword));

      const allSystemProfiles = props.profiles.filter((profile) =>
        props.environments.some((env) => env.id === profile.environmentId && env.systemId === system.id),
      );
      const selectedSystemProfiles = allSystemProfiles.filter((profile) =>
        isProfileAuthorized(localScope.value, profile, props.environments),
      ).length;
      const sysDirect = isSystemAuthorized(localScope.value, system.id);
      const checked = sysDirect || (allSystemProfiles.length > 0 && selectedSystemProfiles === allSystemProfiles.length);
      const indeterminate = !checked && selectedSystemProfiles > 0;

      return {
        system,
        checked,
        indeterminate,
        selectedCount: selectedSystemProfiles,
        profileCount: allSystemProfiles.length,
        environments: envs,
      };
    })
    .filter((sysNode) => sysNode.environments.length > 0 || (!keyword && props.systems.length > 0));
});

function isSystemExpanded(systemId: string): boolean {
  if (scopeKeyword.value.trim()) return true;
  return !collapsedSystemIds.value.has(systemId);
}

function toggleSystemExpanded(systemId: string): void {
  const next = new Set(collapsedSystemIds.value);
  if (next.has(systemId)) next.delete(systemId);
  else next.add(systemId);
  collapsedSystemIds.value = next;
}

function clearLocalScope(): void {
  localScope.value = { systemIds: [], environmentIds: [], profileIds: [] };
}

function onToggleSystem(systemId: string, checked: boolean): void {
  localScope.value = toggleSystemScope(
    localScope.value,
    systemId,
    checked,
    props.environments,
    props.profiles,
  );
}

function onToggleEnvironment(environmentId: string, checked: boolean): void {
  localScope.value = toggleEnvironmentScope(
    localScope.value,
    environmentId,
    checked,
    props.environments,
    props.profiles,
  );
}

function onToggleProfile(profileId: string, checked: boolean): void {
  localScope.value = toggleProfileScope(
    localScope.value,
    profileId,
    checked,
    props.environments,
    props.profiles,
  );
}

function providerLabel(providerId: string): string {
  return props.providers.find((item) => item.id === providerId)?.displayName || providerId;
}

function isPasswordMissing(item?: McpPasswordStatus): boolean {
  return Boolean(item && item.requiresPassword && !item.hasSavedPassword);
}

function cancel(): void {
  emit("update:modelValue", false);
}

function confirm(): void {
  emit("confirm", {
    systemIds: [...localScope.value.systemIds],
    environmentIds: [...localScope.value.environmentIds],
    profileIds: [...localScope.value.profileIds],
  });
  emit("update:modelValue", false);
}
</script>

<style scoped>
.mcp-dialog-tree-box {
  max-height: 360px;
  margin-top: 12px;
  overflow-y: auto;
  border: 1px solid var(--db-border-soft);
  border-radius: 12px;
  background: color-mix(in srgb, var(--db-content) 82%, transparent);
  padding: 6px;
}

.mcp-tree-system + .mcp-tree-system {
  margin-top: 4px;
  padding-top: 4px;
  border-top: 1px solid var(--db-border-soft);
}

.mcp-tree-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 32px;
  padding: 0 8px;
  border-radius: 7px;
  font-size: 12.5px;
  cursor: pointer;
  transition: background-color 120ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1));
}

@media (hover: hover) and (pointer: fine) {
  .mcp-tree-row:hover {
    background: var(--db-control-bg);
  }
}

.mcp-tree-row--system {
  cursor: default;
  padding-left: 4px;
}

.mcp-tree-disclosure {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  padding: 0;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--db-muted);
  cursor: pointer;
  transition: transform 160ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1)),
              color 120ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1)),
              background-color 120ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1));
}

.mcp-tree-disclosure.is-expanded {
  transform: rotate(90deg);
}

@media (hover: hover) and (pointer: fine) {
  .mcp-tree-disclosure:hover {
    color: var(--db-text);
    background: var(--db-control-hover);
  }
}

.mcp-tree-check-label {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 0;
  cursor: pointer;
}

.mcp-tree-row--system .mcp-tree-name {
  font-weight: 600;
  color: var(--db-text);
}

.mcp-tree-row--env .mcp-tree-name {
  font-weight: 500;
  color: var(--db-text-secondary);
}

.mcp-tree-children {
  padding-left: 22px;
}

.mcp-tree-profiles {
  padding-left: 20px;
}

.mcp-tree-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--db-text);
}

.mcp-tree-count {
  font-size: 11.5px;
  color: var(--db-muted);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

.mcp-provider-label {
  font-size: 11.5px;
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
}

.mcp-dialog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.mcp-dialog-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>
