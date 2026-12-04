import { describe, expect, it } from "vitest";
import {
  MCP_TOOL_CATALOG,
  buildMcpClientSnippet,
  cloneMcpConfig,
  computeEffectiveAuthorizedProfileIds,
  createDefaultMcpConfig,
  extractCurrentSqlStatement,
  isMcpToolEnabled,
  setMcpToolEnabled,
  summarizeScope,
  toggleEnvironmentScope,
  toggleProfileScope,
  toggleSystemScope,
  type McpScope,
} from "./mcp";
import type { ConnectionEnvironment, ConnectionSystem, SavedProfile } from "./types";

const systems: ConnectionSystem[] = [
  { id: "sys-1", name: "核心系统", revision: "1" },
  { id: "sys-2", name: "报表系统", revision: "1" },
];

const environments: ConnectionEnvironment[] = [
  { id: "env-dev", systemId: "sys-1", name: "DEV", revision: "1" },
  { id: "env-prod", systemId: "sys-1", name: "PROD", revision: "1" },
  { id: "env-bi", systemId: "sys-2", name: "BI", revision: "1" },
];

const profiles: SavedProfile[] = [
  { id: "p1", providerId: "mysql", name: "Order Dev", environmentId: "env-dev", revision: "1", settings: {}, rememberPassword: true },
  { id: "p2", providerId: "mysql", name: "Pay Dev", environmentId: "env-dev", revision: "1", settings: {}, rememberPassword: true },
  { id: "p3", providerId: "oracle", name: "Order Prod", environmentId: "env-prod", revision: "1", settings: {}, rememberPassword: true },
  { id: "p4", providerId: "sqlite", name: "BI Local", environmentId: "env-bi", revision: "1", settings: {}, rememberPassword: false },
];

describe("mcp scope helpers", () => {
  it("inherits and expands hierarchical selections when toggling systems, environments, and profiles", () => {
    let scope: McpScope = { systemIds: [], environmentIds: [], profileIds: [] };

    scope = toggleSystemScope(scope, "sys-1", true, environments, profiles);
    expect(scope).toEqual({ systemIds: ["sys-1"], environmentIds: [], profileIds: [] });
    expect([...computeEffectiveAuthorizedProfileIds(scope, environments, profiles)]).toEqual(["p1", "p2", "p3"]);

    // Uncheck env-prod under authorized sys-1 -> expands to env-dev only
    scope = toggleEnvironmentScope(scope, "env-prod", false, environments, profiles);
    expect(scope).toEqual({ systemIds: [], environmentIds: ["env-dev"], profileIds: [] });
    expect([...computeEffectiveAuthorizedProfileIds(scope, environments, profiles)]).toEqual(["p1", "p2"]);

    // Uncheck p2 under authorized env-dev -> expands to p1 only
    scope = toggleProfileScope(scope, "p2", false, environments, profiles);
    expect(scope).toEqual({ systemIds: [], environmentIds: [], profileIds: ["p1"] });
    expect(summarizeScope(scope, systems, environments, profiles)).toEqual({
      connectionCount: 1,
      environmentCount: 1,
      systemCount: 1,
    });

    // Check sys-1 again -> prunes child p1
    scope = toggleSystemScope(scope, "sys-1", true, environments, profiles);
    expect(scope).toEqual({ systemIds: ["sys-1"], environmentIds: [], profileIds: [] });

    // Uncheck p3 while sys-1 is selected -> expands to env-dev (for sibling env) + p3 excluded from env-prod (no other profiles in env-prod)
    scope = toggleProfileScope(scope, "p3", false, environments, profiles);
    expect([...computeEffectiveAuthorizedProfileIds(scope, environments, profiles)]).toEqual(["p1", "p2"]);
  });
});

describe("extractCurrentSqlStatement", () => {
  it("extracts statement at cursor while ignoring semicolons inside quotes and comments", () => {
    const sql = [
      "SELECT 'a;b' AS txt FROM dual;",
      "/* comment ; ignored */",
      "SELECT id, name -- inline ; ignored\nFROM users WHERE note = 'x''y;z';",
      "SELECT 99;",
    ].join("\n");

    const secondStart = sql.indexOf("SELECT id");
    expect(extractCurrentSqlStatement(sql, secondStart + 10)).toBe(
      "/* comment ; ignored */\nSELECT id, name -- inline ; ignored\nFROM users WHERE note = 'x''y;z'",
    );

    const firstStart = sql.indexOf("SELECT 'a;b'");
    expect(extractCurrentSqlStatement(sql, firstStart + 3)).toBe("SELECT 'a;b' AS txt FROM dual");

    // Trailing position after last semicolon falls back to last statement
    expect(extractCurrentSqlStatement(sql, sql.length)).toBe("SELECT 99");
  });
});

describe("buildMcpClientSnippet", () => {
  it("always builds JSON, Codex TOML, and curl snippets with mandatory Bearer auth", () => {
    expect(cloneMcpConfig({ requireAuth: false }).requireAuth).toBe(true);

    const jsonSnippet = JSON.parse(buildMcpClientSnippet("json", "http://127.0.0.1:8088/mcp", true, "dbst_abc"));
    expect(jsonSnippet).toEqual({
      mcpServers: {
        dbstudio: {
          url: "http://127.0.0.1:8088/mcp",
          headers: { Authorization: "Bearer dbst_abc" },
        },
      },
    });

    const codexSnippet = buildMcpClientSnippet("codex", "http://127.0.0.1:8088/mcp", true);
    expect(codexSnippet).toContain("[mcp_servers.dbstudio]");
    expect(codexSnippet).toContain("Bearer <YOUR_DBSTUDIO_MCP_TOKEN>");

    const curlWithForcedBearer = buildMcpClientSnippet("curl", "http://127.0.0.1:9000/mcp", false, "dbst_forced");
    expect(curlWithForcedBearer).toContain("http://127.0.0.1:9000/mcp");
    expect(curlWithForcedBearer).toContain("Authorization: Bearer dbst_forced");
  });
});

describe("mcp limits and tool authorization", () => {
  it("clamps maxSessions and migrates legacy editorBridge into disabledTools", () => {
    const defaults = createDefaultMcpConfig();
    expect(defaults.limits.maxSessions).toBe(10);
    expect(defaults.disabledTools).toEqual(["get_active_editor_context"]);
    expect(MCP_TOOL_CATALOG).toHaveLength(10);

    const clampedHigh = cloneMcpConfig({ limits: { maxRows: 100, queryTimeoutSeconds: 30, maxCellChars: 2000, maxPayloadBytes: 262144, maxSessions: 999 } });
    expect(clampedHigh.limits.maxSessions).toBe(100);

    const clampedLow = cloneMcpConfig({ limits: { maxRows: 100, queryTimeoutSeconds: 30, maxCellChars: 2000, maxPayloadBytes: 262144, maxSessions: 0 } });
    expect(clampedLow.limits.maxSessions).toBe(1);

    const legacy = cloneMcpConfig({
      editorBridge: { allowOpenSql: false, allowReadActiveEditor: true },
    });
    expect(legacy.disabledTools).toEqual(["open_sql_in_editor"]);
    expect(isMcpToolEnabled(legacy, "open_sql_in_editor")).toBe(false);
    expect(isMcpToolEnabled(legacy, "get_active_editor_context")).toBe(true);

    setMcpToolEnabled(legacy, "get_active_editor_context", false);
    expect(legacy.editorBridge.allowReadActiveEditor).toBe(false);
    expect(legacy.disabledTools).toContain("get_active_editor_context");
  });
});
