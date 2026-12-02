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
      limits: { maxRows: 100, queryTimeoutSeconds: 30, maxCellChars: 2000, maxPayloadBytes: 262144 },
      editorBridge: { allowOpenSql: true, allowReadActiveEditor: false },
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
      scope: { systemIds: ["sys-1"], environmentIds: [], profileIds: [] },
    });

    wrapper.unmount();
  });

  it("collapses advanced options by default, omits Bearer toggle, and hides active sessions when 0", async () => {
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

    const advancedToggle = wrapper.get('[data-testid="mcp-advanced-toggle"]');
    expect(advancedToggle.attributes("aria-expanded")).toBe("false");
    expect(wrapper.text()).not.toContain("允许向编辑器发送 SQL 草稿");
    expect(wrapper.text()).not.toContain("单次最大返回行数");

    await advancedToggle.trigger("click");
    await flushPromises();

    expect(advancedToggle.attributes("aria-expanded")).toBe("true");
    expect(wrapper.text()).not.toContain("要求 Bearer 访问令牌");
    expect(wrapper.text()).toContain("允许向编辑器发送 SQL 草稿");
    expect(wrapper.text()).toContain("允许读取当前编辑器内容与选区");
    expect(wrapper.text()).toContain("单次最大返回行数");
    expect(wrapper.text()).toContain("最大返回体积（KiB）");

    wrapper.unmount();
  });
});
