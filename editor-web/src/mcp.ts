import type { ConnectionEnvironment, ConnectionSystem, SavedProfile } from "./types";

export interface McpScope {
  systemIds: string[];
  environmentIds: string[];
  profileIds: string[];
}

export interface McpLimits {
  maxRows: number;
  queryTimeoutSeconds: number;
  maxCellChars: number;
  maxPayloadBytes: number;
}

export interface McpEditorBridgeConfig {
  allowOpenSql: boolean;
  allowReadActiveEditor: boolean;
}

export interface McpConfig {
  enabled: boolean;
  requireAuth: boolean;
  scope: McpScope;
  limits: McpLimits;
  editorBridge: McpEditorBridgeConfig;
}

export interface McpPasswordStatus {
  requiresPassword: boolean;
  hasSavedPassword: boolean;
}

export interface McpUnsavedPasswordConnection {
  connectionId: string;
  name: string;
  systemName: string;
  environmentName: string;
}

export interface McpScopeSummary {
  connectionCount: number;
  environmentCount: number;
  systemCount: number;
}

export interface McpStatusResponse {
  config: McpConfig;
  endpointUrl: string;
  tokenConfigured: boolean;
  maskedToken: string;
  activeSessions: number;
  summary: McpScopeSummary;
  passwordStatus: Record<string, McpPasswordStatus>;
  unsavedPasswordConnections: McpUnsavedPasswordConnection[];
}

export interface McpTokenResponse {
  token: string;
  maskedToken: string;
  tokenConfigured: boolean;
  activeSessions?: number;
}

export type McpClientSnippetFormat = "json" | "codex" | "curl";

export const MCP_LIMIT_BOUNDS = {
  maxRows: { min: 1, max: 500, default: 100 },
  queryTimeoutSeconds: { min: 5, max: 300, default: 30 },
  maxCellChars: { min: 200, max: 20000, default: 2000 },
  maxPayloadBytes: { min: 16384, max: 2097152, default: 262144 },
} as const;

export const MCP_TOKEN_PLACEHOLDER = "<YOUR_DBSTUDIO_MCP_TOKEN>";

export function createDefaultMcpConfig(): McpConfig {
  return {
    enabled: false,
    requireAuth: true,
    scope: { systemIds: [], environmentIds: [], profileIds: [] },
    limits: {
      maxRows: MCP_LIMIT_BOUNDS.maxRows.default,
      queryTimeoutSeconds: MCP_LIMIT_BOUNDS.queryTimeoutSeconds.default,
      maxCellChars: MCP_LIMIT_BOUNDS.maxCellChars.default,
      maxPayloadBytes: MCP_LIMIT_BOUNDS.maxPayloadBytes.default,
    },
    editorBridge: {
      allowOpenSql: true,
      allowReadActiveEditor: false,
    },
  };
}

export function cloneMcpConfig(config?: Partial<McpConfig> | null): McpConfig {
  const defaults = createDefaultMcpConfig();
  return {
    enabled: Boolean(config?.enabled ?? defaults.enabled),
    requireAuth: true,
    scope: {
      systemIds: dedupeStrings(config?.scope?.systemIds ?? defaults.scope.systemIds),
      environmentIds: dedupeStrings(config?.scope?.environmentIds ?? defaults.scope.environmentIds),
      profileIds: dedupeStrings(config?.scope?.profileIds ?? defaults.scope.profileIds),
    },
    limits: {
      maxRows: clampInt(config?.limits?.maxRows, MCP_LIMIT_BOUNDS.maxRows),
      queryTimeoutSeconds: clampInt(config?.limits?.queryTimeoutSeconds, MCP_LIMIT_BOUNDS.queryTimeoutSeconds),
      maxCellChars: clampInt(config?.limits?.maxCellChars, MCP_LIMIT_BOUNDS.maxCellChars),
      maxPayloadBytes: clampInt(config?.limits?.maxPayloadBytes, MCP_LIMIT_BOUNDS.maxPayloadBytes),
    },
    editorBridge: {
      allowOpenSql: config?.editorBridge?.allowOpenSql ?? defaults.editorBridge.allowOpenSql,
      allowReadActiveEditor: config?.editorBridge?.allowReadActiveEditor ?? defaults.editorBridge.allowReadActiveEditor,
    },
  };
}

function dedupeStrings(values: readonly string[]): string[] {
  return [...new Set(values.map((item) => item.trim()).filter(Boolean))];
}

function clampInt(value: number | undefined, bounds: { min: number; max: number; default: number }): number {
  if (value === undefined || !Number.isFinite(value)) return bounds.default;
  return Math.max(bounds.min, Math.min(bounds.max, Math.round(value)));
}

export function isSystemAuthorized(scope: McpScope, systemId: string): boolean {
  return scope.systemIds.includes(systemId);
}

export function isEnvironmentAuthorized(
  scope: McpScope,
  environmentId: string,
  environments: readonly ConnectionEnvironment[],
): boolean {
  if (scope.environmentIds.includes(environmentId)) return true;
  const environment = environments.find((item) => item.id === environmentId);
  return Boolean(environment && scope.systemIds.includes(environment.systemId));
}

export function isProfileAuthorized(
  scope: McpScope,
  profile: SavedProfile,
  environments: readonly ConnectionEnvironment[],
): boolean {
  if (scope.profileIds.includes(profile.id)) return true;
  return isEnvironmentAuthorized(scope, profile.environmentId, environments);
}

export function computeEffectiveAuthorizedProfileIds(
  scope: McpScope,
  environments: readonly ConnectionEnvironment[],
  profiles: readonly SavedProfile[],
): Set<string> {
  const allowed = new Set<string>();
  const envMap = new Map(environments.map((item) => [item.id, item]));
  for (const profile of profiles) {
    const env = envMap.get(profile.environmentId);
    if (!env) continue;
    if (
      scope.profileIds.includes(profile.id)
      || scope.environmentIds.includes(env.id)
      || scope.systemIds.includes(env.systemId)
    ) {
      allowed.add(profile.id);
    }
  }
  return allowed;
}

export function toggleSystemScope(
  scope: McpScope,
  systemId: string,
  checked: boolean,
  environments: readonly ConnectionEnvironment[],
  profiles: readonly SavedProfile[],
): McpScope {
  const envIdsUnderSystem = new Set(
    environments.filter((item) => item.systemId === systemId).map((item) => item.id),
  );
  const profileIdsUnderSystem = new Set(
    profiles.filter((item) => envIdsUnderSystem.has(item.environmentId)).map((item) => item.id),
  );

  const nextSystemIds = scope.systemIds.filter((id) => id !== systemId);
  if (checked) nextSystemIds.push(systemId);

  return {
    systemIds: dedupeStrings(nextSystemIds),
    environmentIds: scope.environmentIds.filter((id) => !envIdsUnderSystem.has(id)),
    profileIds: scope.profileIds.filter((id) => !profileIdsUnderSystem.has(id)),
  };
}

export function toggleEnvironmentScope(
  scope: McpScope,
  environmentId: string,
  checked: boolean,
  environments: readonly ConnectionEnvironment[],
  profiles: readonly SavedProfile[],
): McpScope {
  const targetEnv = environments.find((item) => item.id === environmentId);
  if (!targetEnv) return scope;

  const profileIdsUnderEnv = new Set(
    profiles.filter((item) => item.environmentId === environmentId).map((item) => item.id),
  );
  let nextSystemIds = [...scope.systemIds];
  let nextEnvironmentIds = [...scope.environmentIds];
  const nextProfileIds = scope.profileIds.filter((id) => !profileIdsUnderEnv.has(id));

  if (checked) {
    if (!nextSystemIds.includes(targetEnv.systemId) && !nextEnvironmentIds.includes(environmentId)) {
      nextEnvironmentIds.push(environmentId);
    }
  } else {
    if (nextSystemIds.includes(targetEnv.systemId)) {
      nextSystemIds = nextSystemIds.filter((id) => id !== targetEnv.systemId);
      const siblingEnvs = environments.filter(
        (item) => item.systemId === targetEnv.systemId && item.id !== environmentId,
      );
      for (const sibling of siblingEnvs) {
        if (!nextEnvironmentIds.includes(sibling.id)) {
          nextEnvironmentIds.push(sibling.id);
        }
      }
    }
    nextEnvironmentIds = nextEnvironmentIds.filter((id) => id !== environmentId);
  }

  return {
    systemIds: dedupeStrings(nextSystemIds),
    environmentIds: dedupeStrings(nextEnvironmentIds),
    profileIds: dedupeStrings(nextProfileIds),
  };
}

export function toggleProfileScope(
  scope: McpScope,
  profileId: string,
  checked: boolean,
  environments: readonly ConnectionEnvironment[],
  profiles: readonly SavedProfile[],
): McpScope {
  const targetProfile = profiles.find((item) => item.id === profileId);
  if (!targetProfile) return scope;
  const parentEnv = environments.find((item) => item.id === targetProfile.environmentId);
  if (!parentEnv) return scope;

  let nextSystemIds = [...scope.systemIds];
  let nextEnvironmentIds = [...scope.environmentIds];
  let nextProfileIds = [...scope.profileIds];

  if (checked) {
    if (!isProfileAuthorized(scope, targetProfile, environments)) {
      nextProfileIds.push(profileId);
    }
  } else {
    if (nextSystemIds.includes(parentEnv.systemId)) {
      nextSystemIds = nextSystemIds.filter((id) => id !== parentEnv.systemId);
      for (const siblingEnv of environments) {
        if (siblingEnv.systemId === parentEnv.systemId && siblingEnv.id !== parentEnv.id) {
          if (!nextEnvironmentIds.includes(siblingEnv.id)) {
            nextEnvironmentIds.push(siblingEnv.id);
          }
        }
      }
      if (!nextEnvironmentIds.includes(parentEnv.id)) {
        nextEnvironmentIds.push(parentEnv.id);
      }
    }
    if (nextEnvironmentIds.includes(parentEnv.id)) {
      nextEnvironmentIds = nextEnvironmentIds.filter((id) => id !== parentEnv.id);
      for (const siblingProfile of profiles) {
        if (siblingProfile.environmentId === parentEnv.id && siblingProfile.id !== profileId) {
          if (!nextProfileIds.includes(siblingProfile.id)) {
            nextProfileIds.push(siblingProfile.id);
          }
        }
      }
    }
    nextProfileIds = nextProfileIds.filter((id) => id !== profileId);
  }

  return {
    systemIds: dedupeStrings(nextSystemIds),
    environmentIds: dedupeStrings(nextEnvironmentIds),
    profileIds: dedupeStrings(nextProfileIds),
  };
}

export function summarizeScope(
  scope: McpScope,
  systems: readonly ConnectionSystem[],
  environments: readonly ConnectionEnvironment[],
  profiles: readonly SavedProfile[],
): McpScopeSummary {
  const systemMap = new Map(systems.map((item) => [item.id, item]));
  const envMap = new Map(environments.map((item) => [item.id, item]));
  const allowedIds = computeEffectiveAuthorizedProfileIds(scope, environments, profiles);
  const envIds = new Set<string>();
  const systemIds = new Set<string>();
  for (const profile of profiles) {
    if (!allowedIds.has(profile.id)) continue;
    const env = envMap.get(profile.environmentId);
    if (!env) continue;
    const sys = systemMap.get(env.systemId);
    if (!sys) continue;
    envIds.add(env.id);
    systemIds.add(sys.id);
  }
  return {
    connectionCount: allowedIds.size,
    environmentCount: envIds.size,
    systemCount: systemIds.size,
  };
}

export function findUnsavedPasswordConnections(
  scope: McpScope,
  systems: readonly ConnectionSystem[],
  environments: readonly ConnectionEnvironment[],
  profiles: readonly SavedProfile[],
  passwordStatus: Record<string, McpPasswordStatus | undefined>,
): McpUnsavedPasswordConnection[] {
  const systemMap = new Map(systems.map((item) => [item.id, item]));
  const envMap = new Map(environments.map((item) => [item.id, item]));
  const allowedIds = computeEffectiveAuthorizedProfileIds(scope, environments, profiles);
  const missing: McpUnsavedPasswordConnection[] = [];
  for (const profile of profiles) {
    if (!allowedIds.has(profile.id)) continue;
    const status = passwordStatus[profile.id];
    if (!status || !status.requiresPassword || status.hasSavedPassword) continue;
    const env = envMap.get(profile.environmentId);
    const sys = env ? systemMap.get(env.systemId) : undefined;
    missing.push({
      connectionId: profile.id,
      name: profile.name,
      systemName: sys?.name ?? "",
      environmentName: env?.name ?? "",
    });
  }
  return missing;
}

export function extractCurrentSqlStatement(sql: string, cursorOffset: number): string {
  if (!sql || !sql.trim()) return "";
  const clampedOffset = Math.max(0, Math.min(sql.length, cursorOffset));

  const segments: Array<{ start: number; end: number; text: string }> = [];
  let start = 0;
  let inSingle = false;
  let inDouble = false;
  let inBacktick = false;
  let inLineComment = false;
  let inBlockComment = false;

  for (let i = 0; i < sql.length; i++) {
    const ch = sql[i];
    const next = i + 1 < sql.length ? sql[i + 1] : "";

    if (inLineComment) {
      if (ch === "\n" || ch === "\r") inLineComment = false;
      continue;
    }
    if (inBlockComment) {
      if (ch === "*" && next === "/") {
        inBlockComment = false;
        i++;
      }
      continue;
    }
    if (inSingle) {
      if (ch === "'") {
        if (next === "'") i++;
        else inSingle = false;
      } else if (ch === "\\") {
        i++;
      }
      continue;
    }
    if (inDouble) {
      if (ch === "\"") {
        if (next === "\"") i++;
        else inDouble = false;
      }
      continue;
    }
    if (inBacktick) {
      if (ch === "`") {
        if (next === "`") i++;
        else inBacktick = false;
      }
      continue;
    }

    if (ch === "-" && next === "-") {
      inLineComment = true;
      i++;
      continue;
    }
    if (ch === "/" && next === "*") {
      inBlockComment = true;
      i++;
      continue;
    }
    if (ch === "'") {
      inSingle = true;
      continue;
    }
    if (ch === "\"") {
      inDouble = true;
      continue;
    }
    if (ch === "`") {
      inBacktick = true;
      continue;
    }
    if (ch === ";") {
      const trimmed = sql.slice(start, i).trim();
      if (trimmed) {
        segments.push({ start, end: i, text: trimmed });
      }
      start = i + 1;
    }
  }

  const tail = sql.slice(start).trim();
  if (tail) {
    segments.push({ start, end: sql.length, text: tail });
  }
  if (!segments.length) return "";

  for (const seg of segments) {
    if (clampedOffset >= seg.start && clampedOffset <= seg.end) {
      return seg.text;
    }
  }

  let fallback = segments[0];
  for (const seg of segments) {
    if (seg.start <= clampedOffset) {
      fallback = seg;
    }
  }
  return fallback.text;
}

export function buildMcpClientSnippet(
  format: McpClientSnippetFormat,
  endpointUrl: string,
  _requireAuth = true,
  token?: string,
): string {
  const url = endpointUrl || "http://127.0.0.1:8088/mcp";
  const resolvedToken = token?.trim() ? token.trim() : MCP_TOKEN_PLACEHOLDER;

  if (format === "json") {
    const entry: Record<string, unknown> = {
      url,
      headers: { Authorization: `Bearer ${resolvedToken}` },
    };
    return JSON.stringify({ mcpServers: { dbstudio: entry } }, null, 2);
  }

  if (format === "codex") {
    const lines = [
      "[mcp_servers.dbstudio]",
      `url = "${url}"`,
      `http_headers = { Authorization = "Bearer ${resolvedToken}" }`,
    ];
    return lines.join("\n");
  }

  const parts = [
    `curl -sS -X POST "${url}"`,
    `  -H "Content-Type: application/json"`,
    `  -H "Authorization: Bearer ${resolvedToken}"`,
    `  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"curl-check","version":"1.0"}}}'`,
  ];
  return parts.join(" \\\n");
}
