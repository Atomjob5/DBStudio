import { beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount } from "@vue/test-utils";
import ElementPlus, { ElMessageBox } from "element-plus";
import McpSettingsDrawer from "./McpSettingsDrawer.vue";
import { rpc } from "../bridge/rpc";
import type { McpStatusResponse } from "../mcp";
import type { ConnectionEnvironment, ConnectionSystem, ProviderInfo, SavedProfile } from "../types";

const systems: ConnectionSystem[] = [
  { id: "sys-1", name: "核心系统", revision: "1" },
];
const environments: ConnectionEnvironment[] = [
  { id: "env-dev", systemId: "sys-1", name: "DEV", revision: "1" },
];
const profiles: SavedProfile[] = [
  { id: "prof-mysql", providerId: "mysql", name: "测试 MySQL", environmentId: "env-dev", revision: "1", settings: {}, rememberPassword: false },
  { id: "prof-sqlite", providerId: "sqlite", name: "本地 SQLite", environmentId: "env-dev", revision: "1", settings: {}, rememberPassword: false },
];
const providers: ProviderInfo[] = [
  { id: "mysql", displayName: "MySQL", capabilities: [], fields: [] },
  { id: "sqlite", displayName: "SQLite", capabilities: [], fields: [] },
];

function createStatus(overrides?: Partial<McpStatusResponse>): McpStatusResponse {
  return {
    config: {
      enabled: false,
      requireAuth: true,
      scope: { systemIds: [], environmentIds: [], profileIds: [] },
      limits: { maxRows: 100, queryTimeoutSeconds: 30, maxCellChars: 2000, maxPayloadBytes: 262144, maxSessions: 10 },
      editorBridge: { allowOpenSql: true, allowReadActiveEditor: false },
      disabledTools: ["get_active_editor_context"],
    },
    endpointUrl: "http://127.0.0.1:8088/mcp",
    tokenConfigured: true,
    maskedToken: "dbst_12••••abcd",
    activeSessions: 2,
    summary: { connectionCount: 0, environmentCount: 0, systemCount: 0 },
    passwordStatus: {
      "prof-mysql": { requiresPassword: true, hasSavedPassword: false },
      "prof-sqlite": { requiresPassword: false, hasSavedPassword: true },
    },
    unsavedPasswordConnections: [],
    ...overrides,
  };
}

describe("McpSettingsDrawer", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  function mountDrawer() {
    return mount(McpSettingsDrawer, {
      props: {
        modelValue: true,
        systems,
        environments,
        profiles,
        providers,
      },
      global: { plugins: [ElementPlus], stubs: { teleport: true } },
    });
  }

  it("reveals real token in snippet by default, manages scope in dialog, rotates token, and saves unified config", async () => {
    const status = createStatus();
    const requestSpy = vi.spyOn(rpc, "request").mockImplementation(async (type, payload) => {
      if (type === "mcp.config.get") return status;
      if (type === "mcp.token.reveal") {
        return { token: "dbst_real_secret_token_1234", maskedToken: "dbst_re••••1234", tokenConfigured: true };
      }
      if (type === "mcp.token.rotate") {
        return { token: "dbst_rotated_token_5678", maskedToken: "dbst_ro••••5678", tokenConfigured: true, activeSessions: 0 };
      }
      if (type === "mcp.config.update") {
        return createStatus({
          config: payload as McpStatusResponse["config"],
          summary: { connectionCount: 2, environmentCount: 1, systemCount: 1 },
        });
      }
      return {};
    });

    vi.spyOn(ElMessageBox, "confirm").mockResolvedValue("confirm" as never);

    const wrapper = mountDrawer();
    await flushPromises();

    // Real token is shown directly inside client snippet by default; no separate token row or reveal button
    expect(wrapper.get('[data-testid="mcp-endpoint-url"]').text()).toBe("http://127.0.0.1:8088/mcp");
    expect(wrapper.get('[data-testid="mcp-snippet-preview"]').text()).toContain("dbst_real_secret_token_1234");
    expect(wrapper.find('[data-testid="mcp-token-display"]').exists()).toBe(false);
    expect(wrapper.text()).not.toContain("显示令牌");
    expect(wrapper.text()).not.toContain("复制时自动填入真实令牌");
    expect(wrapper.text()).not.toContain("运行中");

    // Reset token button appears before Copy config button
    const actionTexts = wrapper.findAll(".mcp-snippet-actions button").map((b) => b.text().trim());
    expect(actionTexts).toEqual(["重置令牌", "复制配置"]);

    // Read-only scope is empty initially
    expect(wrapper.get('[data-testid="mcp-scope-empty"]').text()).toBe("未授权连接");

    // Switch snippet format to Codex
    const codexRadio = wrapper.findAllComponents({ name: "ElRadioButton" }).find((b) => b.props("value") === "codex");
    expect(codexRadio).toBeDefined();
    await codexRadio!.find("input").setValue(true);
    await flushPromises();
    expect(wrapper.get('[data-testid="mcp-snippet-preview"]').text()).toContain("[mcp_servers.dbstudio]");
    expect(wrapper.get('[data-testid="mcp-snippet-preview"]').text()).toContain("dbst_real_secret_token_1234");

    // Rotate token -> updates snippet in place
    const rotateBtn = wrapper.findAll("button").find((b) => b.text().includes("重置令牌"));
    await rotateBtn!.trigger("click");
    await flushPromises();
    expect(wrapper.get('[data-testid="mcp-snippet-preview"]').text()).toContain("dbst_rotated_token_5678");

    // Open scope management dialog via "管理"
    await wrapper.get('[data-testid="mcp-manage-scope"]').trigger("click");
    await flushPromises();

    const dialog = wrapper.findComponent({ name: "McpScopeDialog" });
    expect(dialog.exists()).toBe(true);
    const systemCheckbox = dialog.find(".mcp-tree-row--system").findComponent({ name: "ElCheckbox" });
    systemCheckbox.vm.$emit("change", true);
    await flushPromises();

    // Confirm scope dialog -> updates drawer draft (unified save, not saved yet)
    await dialog.get('[data-testid="confirm-mcp-scope"]').trigger("click");
    await flushPromises();
    expect(requestSpy.mock.calls.some(([type]) => type === "mcp.config.update")).toBe(false);

    const scopeList = wrapper.get('[data-testid="mcp-scope-list"]');
    expect(scopeList.text()).toContain("测试 MySQL");
    expect(scopeList.text()).toContain("本地 SQLite");
    expect(scopeList.text()).toContain("未保存密码");
    expect(scopeList.find(".mcp-scope-provider").exists()).toBe(false);

    // Quick-delete first authorized connection from draft without confirmation dialog
    const removeButtons = scopeList.findAll('[data-testid="mcp-remove-scope-item"]');
    expect(removeButtons).toHaveLength(2);
    expect(removeButtons[0]!.text()).toBe("删除");
    await removeButtons[0]!.trigger("click");
    await flushPromises();
    expect(scopeList.text()).not.toContain("测试 MySQL");
    expect(scopeList.text()).toContain("本地 SQLite");

    // Enable MCP and save unified config
    const enableSwitch = wrapper.findAllComponents({ name: "ElSwitch" })[0]!;
    enableSwitch.vm.$emit("update:modelValue", true);
    await flushPromises();

    const saveBtn = wrapper.findAll("button").find((b) => b.text().includes("保存配置"));
    expect(saveBtn).toBeDefined();
    await saveBtn!.trigger("click");
    await flushPromises();

    const updateCall = requestSpy.mock.calls.find(([type]) => type === "mcp.config.update");
    expect(updateCall).toBeDefined();
    expect(updateCall![1]).toMatchObject({
      enabled: true,
      requireAuth: true,
      scope: { systemIds: [], environmentIds: [], profileIds: ["prof-sqlite"] },
    });

    wrapper.unmount();
  }, 15_000);

  it("collapses advanced options and tools authorization by default, shows maxSessions, and opens active sessions dialog", async () => {
    const requestSpy = vi.spyOn(rpc, "request").mockImplementation(async (type, payload) => {
      if (type === "mcp.config.get") return createStatus({ activeSessions: 2 });
      if (type === "mcp.token.reveal") {
        return { token: "dbst_token_1234", maskedToken: "dbst_to••••1234", tokenConfigured: true };
      }
      if (type === "mcp.sessions.list") {
        return {
          activeSessions: 2,
          maxSessions: 10,
          sessions: [
            {
              id: "sess-1234567890abcdef",
              clientName: "codex",
              clientVersion: "1.2.0",
              protocolVersion: "2025-03-26",
              createdAt: 1700000000000,
              lastAccessAt: 1700000060000,
              hasStream: true,
              initialized: true,
            },
            {
              id: "sess-handshake-only",
              clientName: "probe",
              clientVersion: "1.0.0",
              protocolVersion: "2025-03-26",
              createdAt: 1700000070000,
              lastAccessAt: 1700000070000,
              hasStream: true,
              initialized: false,
            },
          ],
        };
      }
      if (type === "mcp.sessions.remove") {
        return { removed: true, activeSessions: 0 };
      }
      if (type === "mcp.sessions.clear") {
        return { cleared: true, activeSessions: 0 };
      }
      if (type === "mcp.config.update") {
        return createStatus({ config: payload as McpStatusResponse["config"] });
      }
      return {};
    });

    const wrapper = mountDrawer();
    await flushPromises();

    // Clicking active sessions opens McpSessionsDialog
    await wrapper.get('[data-testid="mcp-active-sessions-trigger"]').trigger("click");
    await flushPromises();
    const sessionsDialog = wrapper.findComponent({ name: "McpSessionsDialog" });
    expect(sessionsDialog.exists()).toBe(true);
    expect(sessionsDialog.text()).toContain("codex (1.2.0)");
    expect(sessionsDialog.text()).toContain("SSE 在线");
    expect(sessionsDialog.text()).toContain("SSE 握手中");
    await sessionsDialog.get('[data-testid="mcp-session-remove"]').trigger("click");
    await flushPromises();
    expect(requestSpy).toHaveBeenCalledWith("mcp.sessions.remove", { sessionId: "sess-1234567890abcdef" });

    // Reopen/refresh and test 断开全部 in McpSessionsDialog
    await sessionsDialog.get('[data-testid="mcp-sessions-refresh"]').trigger("click");
    await flushPromises();
    await sessionsDialog.get('[data-testid="mcp-sessions-clear-all"]').trigger("click");
    await flushPromises();
    expect(requestSpy).toHaveBeenCalledWith("mcp.sessions.clear");

    // Advanced options collapsed by default
    const advancedToggle = wrapper.get('[data-testid="mcp-advanced-toggle"]');
    expect(advancedToggle.attributes("aria-expanded")).toBe("false");
    expect(wrapper.text()).not.toContain("最大会话数量");
    expect(wrapper.text()).not.toContain("单次最大返回行数");

    await advancedToggle.trigger("click");
    await flushPromises();

    expect(advancedToggle.attributes("aria-expanded")).toBe("true");
    expect(wrapper.text()).not.toContain("要求 Bearer 访问令牌");
    expect(wrapper.text()).not.toContain("允许向编辑器发送 SQL 草稿");
    expect(wrapper.text()).not.toContain("允许读取当前编辑器内容与选区");
    expect(wrapper.text()).toContain("最大会话数量");
    expect(wrapper.text()).toContain("单次最大返回行数");
    expect(wrapper.text()).toContain("最大返回体积（KiB）");

    // Tools authorization collapsed by default
    const toolsToggle = wrapper.get('[data-testid="mcp-tools-toggle"]');
    expect(toolsToggle.attributes("aria-expanded")).toBe("false");
    expect(wrapper.find('[data-testid="mcp-tools-list"]').exists()).toBe(false);

    await toolsToggle.trigger("click");
    await flushPromises();

    expect(toolsToggle.attributes("aria-expanded")).toBe("true");
    const toolRows = wrapper.findAll('[data-testid="mcp-tool-row"]');
    expect(toolRows).toHaveLength(10);
    expect(toolRows[0]!.text()).toContain("list_connections");

    // Rich tool popovers render description and structured parameters
    const popoverBodies = wrapper.findAll('[data-testid="mcp-tool-popover-body"]');
    expect(popoverBodies).toHaveLength(10);
    expect(popoverBodies[0]!.text()).toContain("list_connections");
    expect(popoverBodies[0]!.text()).toContain("parameters:");
    expect(popoverBodies[0]!.text()).toContain("无参数");
    const searchBody = popoverBodies.find((b) => b.text().includes("search_objects"));
    expect(searchBody).toBeDefined();
    expect(searchBody!.text()).toContain("connectionId");
    expect(searchBody!.text()).toContain("[string]");
    expect(searchBody!.text()).toContain("[string[]]");

    // Disable list_connections and save
    const firstToolSwitch = toolRows[0]!.findComponent({ name: "ElSwitch" });
    firstToolSwitch.vm.$emit("update:modelValue", false);
    await flushPromises();

    const saveBtn = wrapper.findAll("button").find((b) => b.text().includes("保存配置"));
    await saveBtn!.trigger("click");
    await flushPromises();

    const updateCall = requestSpy.mock.calls.find(([type]) => type === "mcp.config.update");
    expect(updateCall).toBeDefined();
    expect((updateCall![1] as McpStatusResponse["config"]).disabledTools).toEqual([
      "get_active_editor_context",
      "list_connections",
    ]);

    wrapper.unmount();
  }, 15_000);

  it("hides active sessions row when 0", async () => {
    vi.spyOn(rpc, "request").mockImplementation(async (type) => {
      if (type === "mcp.config.get") return createStatus({ activeSessions: 0 });
      if (type === "mcp.token.reveal") {
        return { token: "dbst_token_1234", maskedToken: "dbst_to••••1234", tokenConfigured: true };
      }
      return {};
    });

    const wrapper = mountDrawer();
    await flushPromises();

    expect(wrapper.text()).not.toContain("断开全部");
    expect(wrapper.find('[data-testid="mcp-active-sessions-trigger"]').exists()).toBe(false);
    wrapper.unmount();
  }, 15_000);
});
