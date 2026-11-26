import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ConnectionDialog from "./ConnectionDialog.vue";
import type { RpcClient } from "../bridge/rpc";
import type { ProviderInfo } from "../types";

const providers: ProviderInfo[] = [
  {
    id: "mysql",
    displayName: "MySQL",
    capabilities: ["TABLES"],
    fields: [
      { key: "host", label: "主机", type: "TEXT", required: true, defaultValue: "127.0.0.1", description: "数据库主机" },
      { key: "password", label: "密码", type: "PASSWORD", required: false, defaultValue: "", description: "密码" },
      { key: "timeoutSeconds", label: "连接超时（秒）", type: "NUMBER", required: true, defaultValue: "10", description: "超时" }
    ]
  },
  {
    id: "sqlite",
    displayName: "SQLite",
    capabilities: ["CATALOGS", "TABLES", "VIEWS", "INDEXES", "TRIGGERS"],
    fields: [
      { key: "filePath", label: "数据库文件", type: "FILE", required: true, defaultValue: "", description: "本地 SQLite 数据库文件路径" },
      { key: "timeoutSeconds", label: "连接超时（秒）", type: "NUMBER", required: true, defaultValue: "10", description: "忙等待超时" }
    ]
  }
];

describe("ConnectionDialog", () => {
  let wrapper: VueWrapper;
  const request = vi.fn();

  beforeEach(() => {
    request.mockReset().mockImplementation(async (type: string, body: Record<string, unknown> = {}) => {
      if (type === "files.directoryRoots") {
        return { home: "/home", locations: [{ name: "主目录", path: "/home", selectable: true, kind: "home" }] };
      }
      if (type === "files.browseFiles") {
        return {
          path: String(body.path || "/home"),
          parent: "/",
          ancestors: [{ name: "/", path: "/" }, { name: "home", path: "/home" }],
          entries: [
            { name: "app.sqlite", path: "/home/app.sqlite", kind: "file", selectable: true, size: 1024 }
          ]
        };
      }
      if (type === "connection.profile.create") {
        return {
          id: "p-sqlite",
          providerId: "sqlite",
          name: body.name,
          environmentId: body.environmentId,
          settings: body.settings,
          rememberPassword: false,
          revision: "1"
        };
      }
      return {};
    });
  });

  afterEach(() => {
    wrapper?.unmount();
    document.body.innerHTML = "";
  });

  function mountDialog(providerProfile?: any) {
    wrapper = mount(ConnectionDialog, {
      attachTo: document.body,
      props: {
        modelValue: true,
        providers,
        systems: [{ id: "sys-1", name: "测试系统", revision: "1" }],
        environments: [{ id: "env-1", systemId: "sys-1", name: "DEV", revision: "1" }],
        profile: providerProfile,
        rpc: { request, activeWorkspaceId: "workspace" } as unknown as RpcClient
      },
      global: { plugins: [ElementPlus] }
    });
  }

  it("renders FILE picker without password controls for passwordless providers like SQLite and saves cleanly", async () => {
    mountDialog({
      id: "p-1",
      providerId: "sqlite",
      name: "本地库",
      environmentId: "env-1",
      settings: { filePath: "/home/existing.sqlite", timeoutSeconds: "10" },
      rememberPassword: true,
      revision: "1"
    });
    await flushPromises();

    expect(document.body.textContent).not.toContain("使用系统密钥库记住密码");
    expect(document.body.textContent).toContain("请选择已存在的本地数据库文件，不会自动创建新文件。");

    const browseButton = Array.from(document.querySelectorAll<HTMLButtonElement>("button"))
      .find((item) => item.textContent?.trim() === "浏览…");
    expect(browseButton).toBeDefined();
    browseButton!.click();
    await flushPromises();

    expect(request).toHaveBeenCalledWith("files.browseFiles", expect.objectContaining({ path: "/home" }));
    const fileRow = Array.from(document.querySelectorAll<HTMLButtonElement>("button.file-row"))
      .find((item) => item.textContent?.includes("app.sqlite"));
    expect(fileRow).toBeDefined();
    fileRow!.click();
    await flushPromises();

    const confirmFile = Array.from(document.querySelectorAll<HTMLButtonElement>("button"))
      .find((item) => item.textContent?.trim() === "选择此文件");
    confirmFile!.click();
    await flushPromises();

    const saveButton = Array.from(document.querySelectorAll<HTMLButtonElement>("button"))
      .find((item) => item.textContent?.trim() === "保存");
    saveButton!.click();
    await flushPromises();

    const updateCall = request.mock.calls.find((call) => call[0] === "connection.profile.update");
    expect(updateCall).toBeDefined();
    expect(updateCall![1]).toMatchObject({
      providerId: "sqlite",
      rememberPassword: false,
      settings: { filePath: "/home/app.sqlite", timeoutSeconds: "10" }
    });
    expect(updateCall![1]).not.toHaveProperty("password");
  });
});
