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
  maxSessions: number;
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
  disabledTools: string[];
}

export interface McpToolParameter {
  name: string;
  type: string;
  description: string;
  required: boolean;
}

export interface McpToolDescriptor {
  name: string;
  description: string;
  defaultEnabled?: boolean;
  parameters: readonly McpToolParameter[];
}

export interface McpSessionInfo {
  id: string;
  clientName: string;
  clientVersion: string;
  protocolVersion: string;
  createdAt: number;
  lastAccessAt: number;
  hasStream: boolean;
  initialized?: boolean;
  toolCallCount?: number;
}

export interface McpSessionsResponse {
  activeSessions: number;
  maxSessions: number;
  sessions: McpSessionInfo[];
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
  tools?: McpToolDescriptor[];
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
  maxSessions: { min: 1, max: 100, default: 10 },
} as const;

export const MCP_TOOL_CATALOG: readonly McpToolDescriptor[] = [
  {
    name: "list_connections",
    description: "列出当前被授权给 MCP 使用的数据库连接（包含所属系统、环境、数据库类型和连接 ID）。",
    defaultEnabled: true,
    parameters: [],
  },
  {
    name: "list_namespaces",
    description: "列出指定连接下可见的数据库或 Schema 命名空间列表。",
    defaultEnabled: true,
    parameters: [
      { name: "connectionId", type: "string", description: "由 list_connections 返回的连接 ID", required: true },
    ],
  },
  {
    name: "search_objects",
    description: "在指定连接和命名空间中按关键字与对象类型分页检索表、视图、存储过程等数据库对象。",
    defaultEnabled: true,
    parameters: [
      { name: "connectionId", type: "string", description: "连接 ID", required: true },
      { name: "namespace", type: "string", description: "可选，目标数据库或 Schema 名称，默认当前命名空间", required: false },
      { name: "objectTypes", type: "string[]", description: "可选对象类型列表，如 TABLE、VIEW、PROCEDURE、FUNCTION、PACKAGE、TRIGGER、SEQUENCE", required: false },
      { name: "keyword", type: "string", description: "可选，按名称或备注模糊过滤", required: false },
      { name: "limit", type: "integer", description: "可选，每页最大返回条数（1-200，默认50）", required: false },
      { name: "offset", type: "integer", description: "可选，分页偏移量（默认0）", required: false },
    ],
  },
  {
    name: "describe_object",
    description: "一次返回指定表或视图的字段列表、主键/唯一键、索引以及可选分区信息。",
    defaultEnabled: true,
    parameters: [
      { name: "connectionId", type: "string", description: "连接 ID", required: true },
      { name: "namespace", type: "string", description: "可选，数据库或 Schema 名称", required: false },
      { name: "objectName", type: "string", description: "表或视图名称", required: true },
      { name: "includePartitions", type: "boolean", description: "可选，是否附带分区概览（默认 false）", required: false },
    ],
  },
  {
    name: "get_object_ddl",
    description: "获取指定表、视图、存储过程、函数、包或触发器的定义 DDL 源码。",
    defaultEnabled: true,
    parameters: [
      { name: "connectionId", type: "string", description: "连接 ID", required: true },
      { name: "namespace", type: "string", description: "可选，数据库或 Schema 名称", required: false },
      { name: "objectName", type: "string", description: "对象名称", required: true },
      { name: "objectType", type: "string", description: "可选，对象类型，如 TABLE、VIEW、PROCEDURE、FUNCTION、TRIGGER", required: false },
    ],
  },
  {
    name: "validate_sql",
    description: "离线按目标数据库方言校验 SQL 语法、拆分语句并检查只读与高危 DML 风险（不连接数据库）。",
    defaultEnabled: true,
    parameters: [
      { name: "connectionId", type: "string", description: "连接 ID", required: true },
      { name: "sql", type: "string", description: "待校验的 SQL 脚本或单条语句", required: true },
    ],
  },
  {
    name: "explain_sql",
    description: "获取单条 SQL 的数据库估算执行计划（不实际执行目标语句）。",
    defaultEnabled: true,
    parameters: [
      { name: "connectionId", type: "string", description: "连接 ID", required: true },
      { name: "sql", type: "string", description: "待分析的单条 SQL", required: true },
      { name: "namespace", type: "string", description: "可选，执行计划使用的当前数据库或 Schema", required: false },
    ],
  },
  {
    name: "execute_query",
    description: "执行单条只读 SQL 查询（SELECT / WITH SELECT / SHOW / DESCRIBE / EXPLAIN），强制超时、行数上限与字段截断。",
    defaultEnabled: true,
    parameters: [
      { name: "connectionId", type: "string", description: "连接 ID", required: true },
      { name: "sql", type: "string", description: "单条只读查询语句", required: true },
      { name: "namespace", type: "string", description: "可选，执行查询前切换的数据库或 Schema", required: false },
      { name: "maxRows", type: "integer", description: "可选，最大返回行数（受全局上限约束，默认100）", required: false },
    ],
  },
  {
    name: "open_sql_in_editor",
    description: "将生成的 SQL 发送到 DBStudio 工作台新建未保存 SQL 标签页并绑定目标连接；只创建草稿，绝不自动执行。",
    defaultEnabled: true,
    parameters: [
      { name: "sql", type: "string", description: "要展示在编辑器中的 SQL 内容", required: true },
      { name: "connectionId", type: "string", description: "可选，自动绑定到标签页的已授权连接 ID", required: false },
      { name: "namespace", type: "string", description: "可选，提示性的命名空间名称", required: false },
      { name: "title", type: "string", description: "可选，新建标签页标题", required: false },
    ],
  },
  {
    name: "get_active_editor_context",
    description: "获取 DBStudio 当前激活 SQL 标签页中的完整 SQL、鼠标选区文本、光标所在当前语句及绑定连接。",
    defaultEnabled: false,
    parameters: [],
  },
];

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
      maxSessions: MCP_LIMIT_BOUNDS.maxSessions.default,
    },
    editorBridge: {
      allowOpenSql: true,
      allowReadActiveEditor: false,
    },
    disabledTools: ["get_active_editor_context"],
  };
}

export function cloneMcpConfig(config?: Partial<McpConfig> | null): McpConfig {
  const defaults = createDefaultMcpConfig();
  const baseBridge: McpEditorBridgeConfig = {
    allowOpenSql: config?.editorBridge?.allowOpenSql ?? defaults.editorBridge.allowOpenSql,
    allowReadActiveEditor: config?.editorBridge?.allowReadActiveEditor ?? defaults.editorBridge.allowReadActiveEditor,
  };
  let disabledTools: string[];
  let editorBridge: McpEditorBridgeConfig;
  if (Array.isArray(config?.disabledTools)) {
    disabledTools = dedupeStrings(config.disabledTools);
    const disabledSet = new Set(disabledTools);
    editorBridge = {
      allowOpenSql: !disabledSet.has("open_sql_in_editor"),
      allowReadActiveEditor: !disabledSet.has("get_active_editor_context"),
    };
  } else {
    const derived: string[] = [];
    if (!baseBridge.allowOpenSql) derived.push("open_sql_in_editor");
    if (!baseBridge.allowReadActiveEditor) derived.push("get_active_editor_context");
    disabledTools = derived;
    editorBridge = baseBridge;
  }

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
      maxSessions: clampInt(config?.limits?.maxSessions, MCP_LIMIT_BOUNDS.maxSessions),
    },
    editorBridge,
    disabledTools,
  };
}

export function isMcpToolEnabled(config: McpConfig, toolName: string): boolean {
  return !config.disabledTools.includes(toolName);
}

export function setMcpToolEnabled(config: McpConfig, toolName: string, enabled: boolean): void {
  const next = new Set(config.disabledTools);
  if (enabled) {
    next.delete(toolName);
  } else {
    next.add(toolName);
  }
  config.disabledTools = [...next];
  if (toolName === "open_sql_in_editor") {
    config.editorBridge.allowOpenSql = enabled;
  } else if (toolName === "get_active_editor_context") {
    config.editorBridge.allowReadActiveEditor = enabled;
  }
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
