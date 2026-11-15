import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import ElementPlus, { ElMessageBox, ElUpload } from "element-plus";
import ConnectionImportClassification from "./ConnectionImportClassification.vue";
import ConnectionImportDialog from "./ConnectionImportDialog.vue";
import type { ProviderInfo } from "../types";

const rpcRequest = vi.hoisted(() => vi.fn());
const previewConnectionWorkbook = vi.hoisted(() => vi.fn());
const downloadConnectionTemplate = vi.hoisted(() => vi.fn());
vi.mock("../bridge/rpc", () => ({ rpc: {
  request: rpcRequest, previewConnectionWorkbook, downloadConnectionTemplate
} }));

const providers: ProviderInfo[] = [{ id: "mysql", displayName: "MySQL", capabilities: [], fields: [
  { key: "host", label: "主机", type: "TEXT", required: true, defaultValue: "127.0.0.1", description: "主机" },
  { key: "port", label: "端口", type: "NUMBER", required: true, defaultValue: "3306", description: "端口" },
  { key: "database", label: "数据库", type: "TEXT", required: false, defaultValue: "", description: "数据库" },
  { key: "username", label: "用户名", type: "TEXT", required: true, defaultValue: "root", description: "用户名" },
  { key: "password", label: "密码", type: "PASSWORD", required: false, defaultValue: "", description: "密码" },
  { key: "timeoutSeconds", label: "连接超时（秒）", type: "NUMBER", required: true, defaultValue: "10", description: "超时" }
] }];
const systems = [{ id: "system-a", name: "订单系统", revision: "1" }];
const environments = [{ id: "environment-a", systemId: "system-a", name: "DEV", revision: "1" }];
const profiles = [{ id: "profile-a", providerId: "mysql", name: "订单库", environmentId: "environment-a",
  revision: "1", settings: { host: "127.0.0.1" }, rememberPassword: true }];

function preview(errors: string[] = []) {
  return { filename: "connections.xlsx", summary: { total: 1, created: 1, updated: 0, invalid: errors.length,
    newSystems: 1, newEnvironments: 1 }, rows: [{
    rowId: "row-1", sourceRow: 2, profileId: "new-profile", systemName: "资金系统",
    environmentName: "SIT", name: "资金库", providerId: "mysql",
    settings: { host: "10.0.0.8", port: "3306", database: "fund", username: "root", timeoutSeconds: "10" },
    createsSystem: true, createsEnvironment: true, operation: "create", matchedProfileId: "",
    matchedRevision: "", errors, warnings: [], rememberPassword: false
  }] };
}

describe("ConnectionImportDialog", () => {
  let wrapper: VueWrapper;

  beforeEach(() => {
    rpcRequest.mockReset(); previewConnectionWorkbook.mockReset(); downloadConnectionTemplate.mockReset();
    previewConnectionWorkbook.mockResolvedValue(preview());
    downloadConnectionTemplate.mockResolvedValue(undefined);
    rpcRequest.mockImplementation((type: string) => type === "connection.test"
      ? Promise.resolve({ success: true, message: "连接成功", serverVersion: "MySQL 8" })
      : Promise.resolve({ createdSystems: 1, createdEnvironments: 1, createdProfiles: 1,
        updatedProfiles: 0, rows: [] }));
    wrapper = mount(ConnectionImportDialog, {
      attachTo: document.body,
      props: { modelValue: true, providers, systems, environments, profiles },
      global: { plugins: [ElementPlus] }
    });
  });

  afterEach(() => {
    wrapper.unmount();
    document.body.innerHTML = "";
    vi.restoreAllMocks();
  });

  it("downloads the template and previews a selected xlsx workbook", async () => {
    await button("下载导入模板").trigger("click");
    expect(downloadConnectionTemplate).toHaveBeenCalledTimes(1);

    const file = new File(["xlsx"], "connections.xlsx", { type: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" });
    const upload = wrapper.findComponent(ElUpload);
    (upload.props("onChange") as (value: unknown) => void)({ name: file.name, raw: file });
    await flushPromises();
    expect(document.body.textContent).toContain("已选择文件");
    expect(document.body.textContent).toContain("connections.xlsx");
    await button("导入并预览").trigger("click");
    await flushPromises();

    expect(previewConnectionWorkbook).toHaveBeenCalledWith(file);
    expect(document.body.textContent).toContain("资金系统");
    expect(wrapper.findAll("thead th")).toHaveLength(4);
    expect(document.body.textContent).toContain("新增");
  });

  it("tests rows and sends the password only in the final local import request", async () => {
    await openPreview(); await openPassword();
    await wrapper.find('.password-details input[type="password"]').setValue("session-secret");
    await wrapper.find('.password-details input[type="checkbox"]').setValue(true);
    await testDetails();
    await flushPromises();
    expect(rpcRequest.mock.calls.some(([type]) => type === "connection.test")).toBe(true);

    await button("确认导入").trigger("click");
    await flushPromises();
    const call = rpcRequest.mock.calls.find(([type]) => type === "connection.import.commit");
    expect(call).toBeTruthy();
    expect(JSON.stringify(call?.[1])).not.toContain("testPassword");
    expect(JSON.stringify(call?.[1])).toContain("session-secret");
    expect(JSON.stringify(call?.[1])).toContain('"rememberPassword":true');
    expect(wrapper.emitted("update:modelValue")?.at(-1)).toEqual([false]);
    expect(wrapper.findComponent(ConnectionImportClassification).exists()).toBe(false);
  });

  it("keeps testing optional and discards detail edits when returning without saving", async () => {
    await openPreview(); await openPassword();
    await wrapper.find('.password-details input[type="password"]').setValue("discard-me");
    await button("测试连通性（可选）").trigger("click"); await flushPromises();
    expect(document.body.textContent).toContain("连接成功");
    await button("取消修改").trigger("click");
    const row = wrapper.findComponent(ConnectionImportClassification).props("rows")[0];
    expect(row.password).toBe(""); expect(row.testStatus).toBe("untested");
    expect(wrapper.find('input[type="password"]').exists()).toBe(false);
  });

  it("ignores a connection test result if its password changes while the request is in flight", async () => {
    await openPreview(); await openPassword();
    let resolveTest!: (value: unknown) => void;
    rpcRequest.mockImplementationOnce(() => new Promise(resolve => { resolveTest = resolve; }));
    await button("测试连通性（可选）").trigger("click"); await flushPromises();
    await wrapper.find('.password-details input[type="password"]').setValue("changed-during-test");
    resolveTest({ success: true, message: "stale-success" }); await flushPromises();
    expect(document.body.textContent).not.toContain("stale-success");
    await button("保存修改").trigger("click");
    expect(wrapper.findComponent(ConnectionImportClassification).props("rows")[0].testStatus).toBe("untested");
  });

  it("shows upload errors inline and keeps the workbook selection step active", async () => {
    const upload = wrapper.findComponent(ElUpload);
    const file = new File(["bad"], "connections.csv", { type: "text/csv" });
    (upload.props("onChange") as (value: unknown) => void)({ name: file.name, raw: file });
    await flushPromises();
    expect(document.body.textContent).toContain("仅支持 .xlsx、.ncx");
    expect((button("导入并预览").element as HTMLButtonElement).disabled).toBe(true);
  });

  it("requires a password before a new link can be remembered", async () => {
    await openPreview(); await openPassword();
    await wrapper.find('.password-details input[type="checkbox"]').setValue(true);
    await flushPromises();
    expect(document.body.textContent).toContain("勾选记住密码时必须填写密码");
    await button("保存修改").trigger("click");
    expect((button("确认导入").element as HTMLButtonElement).disabled).toBe(true);
  });

  it("inherits an existing remembered password without returning its value", async () => {
    const existing = preview();
    Object.assign(existing.rows[0], {
      profileId: "profile-a", systemName: "订单系统", environmentName: "DEV", name: "订单库",
      createsSystem: false, createsEnvironment: false, operation: "update",
      matchedProfileId: "profile-a", matchedRevision: "1", rememberPassword: true
    });
    previewConnectionWorkbook.mockResolvedValue(existing);
    await openPreview(); await openPassword();

    expect((wrapper.find('.password-details input[type="checkbox"]').element as HTMLInputElement).checked).toBe(true);
    expect(wrapper.find('.password-details input[type="password"]').attributes("placeholder"))
      .toBe("留空沿用已保存密码");
    expect((wrapper.find('.password-details input[type="password"]').element as HTMLInputElement).value).toBe("");
  });

  it("invalidates a successful connection test after the row password changes", async () => {
    await openPreview(); await openPassword();
    await button("测试连通性（可选）").trigger("click");
    await flushPromises();
    expect(document.body.textContent).toContain("连接成功");

    await wrapper.find('.password-details input[type="password"]').setValue("changed-secret");
    await flushPromises();
    expect(wrapper.find(".detail-test").text()).not.toContain("连接成功");
  });

  it("keeps invalid rows visible and blocks final confirmation until removed or edited", async () => {
    previewConnectionWorkbook.mockResolvedValue(preview(["端口必须是大于0的整数"]));
    await openPreview();
    expect(document.body.textContent).toContain("1 项待修正");
    expect((button("确认导入").element as HTMLButtonElement).disabled).toBe(true);
    await button("详情").trigger("click");
    expect(document.body.textContent).toContain("端口必须是大于0的整数");
    await button("从导入列表移除").trigger("click");
    expect(document.body.textContent).toContain("没有符合条件的连接");
  });

  it("asks for confirmation when untested rows are imported", async () => {
    await openPreview();
    const confirm = vi.spyOn(ElMessageBox, "confirm")
      .mockResolvedValue({ value: "", action: "confirm" } as never);
    await button("确认导入").trigger("click");
    await flushPromises();
    expect(confirm).toHaveBeenCalledWith(expect.stringContaining("未测试或测试失败"), "确认导入",
      expect.objectContaining({ confirmButtonText: "继续导入" }));
  });

  it("classifies external connections without losing recovered passwords when matching an existing profile", async () => {
    await openExternal();
    expect((button("确认导入").element as HTMLButtonElement).disabled).toBe(true);
    wrapper.findComponent(ConnectionImportClassification).vm.$emit("apply", ["row-1"], "订单系统", "DEV");
    await flushPromises();
    await openPassword();
    expect((wrapper.find('.password-details input[type="password"]').element as HTMLInputElement).value).toBe("recovered-secret");
    expect(document.body.textContent).toContain("已恢复密码");
    expect(document.body.textContent).toContain("将更新已有连接");
    await button("返回列表").trigger("click");
    wrapper.findComponent(ConnectionImportClassification).vm.$emit("apply", ["row-1"], "新系统", "新环境");
    await flushPromises(); await openPassword();
    expect((wrapper.find('.password-details input[type="password"]').element as HTMLInputElement).value).toBe("recovered-secret");
    expect((wrapper.find('.password-details input[type="checkbox"]').element as HTMLInputElement).checked).toBe(true);
    await testDetails(); await flushPromises();
    await button("确认导入").trigger("click"); await flushPromises();
    const payload = rpcRequest.mock.calls.find(([type]) => type === "connection.import.commit")![1];
    expect(payload.rows[0]).toMatchObject({ systemName: "新系统", environmentName: "新环境", password: "recovered-secret", operation: "create", matchedProfileId: "" });
    expect(payload.rows[0].profileId).not.toBe("profile-a");
  });

  it("preserves compatibility errors through classification and row editing", async () => {
    await openExternal([{ code: "SSH", severity: "error", message: "暂不支持 SSH 配置" }]);
    wrapper.findComponent(ConnectionImportClassification).vm.$emit("apply", ["row-1"], "订单系统", "DEV");
    await flushPromises(); await button("详情").trigger("click");
    await flushPromises();
    const save = Array.from(document.querySelectorAll("button")).find((item) => item.textContent?.includes("保存修改"))!;
    save.click(); await flushPromises();
    expect((button("确认导入").element as HTMLButtonElement).disabled).toBe(true);
    await button("详情").trigger("click");
    expect(document.body.textContent).toContain("暂不支持 SSH 配置");
    expect(button("测试连通性（可选）").attributes("disabled")).toBeDefined();
  });

  it("keeps category edits on returning to file selection and clears them when selecting another file", async () => {
    await openExternal();
    wrapper.findComponent(ConnectionImportClassification).vm.$emit("apply", ["row-1"], "订单系统", "DEV");
    await flushPromises(); await button("上一步").trigger("click");
    await button("导入并预览").trigger("click"); await flushPromises();
    expect(previewConnectionWorkbook).toHaveBeenCalledTimes(1);
    expect(wrapper.findComponent(ConnectionImportClassification).props("rows")[0].systemName).toBe("订单系统");
    await wrapper.setProps({ modelValue: false }); await wrapper.setProps({ modelValue: true });
    expect(wrapper.findComponent(ConnectionImportClassification).exists()).toBe(false);
    expect(document.body.textContent).not.toContain("recovered-secret");
    expect(rpcRequest).not.toHaveBeenCalled();
  });

  it("passes the optional credentials file to preview", async () => {
    const file = new File(["{}"], "data-sources.json");
    const credentials = new File(["encrypted"], "credentials-config.json");
    (wrapper.findComponent(ElUpload).props("onChange") as Function)({ raw: file }); await flushPromises();
    (wrapper.findAllComponents(ElUpload)[1].props("onChange") as Function)({ raw: credentials }); await flushPromises();
    await button("导入并预览").trigger("click"); await flushPromises();
    expect(previewConnectionWorkbook).toHaveBeenCalledWith(file, credentials);
  });

  it("refreshes stale catalog matches without discarding classifications or passwords", async () => {
    await openExternal();
    wrapper.findComponent(ConnectionImportClassification).vm.$emit("apply", ["row-1"], "订单系统", "DEV");
    await flushPromises();
    rpcRequest.mockResolvedValueOnce({ systems, environments, profiles: [{ ...profiles[0], revision: "new-revision" }] });
    wrapper.findComponent(ConnectionImportClassification).vm.$emit("refresh"); await flushPromises();
    await testDetails(); await flushPromises();
    await button("确认导入").trigger("click"); await flushPromises();
    const payload = rpcRequest.mock.calls.find(([type]) => type === "connection.import.commit")![1];
    expect(payload.rows[0]).toMatchObject({ matchedRevision: "new-revision", password: "recovered-secret", systemName: "订单系统" });
  });

  it("ignores an in-flight preview after the dialog has been closed", async () => {
    let resolvePreview!: (value: ReturnType<typeof preview>) => void;
    previewConnectionWorkbook.mockImplementation(() => new Promise((resolve) => { resolvePreview = resolve; }));
    const file = new File(["ncx"], "connections.ncx");
    (wrapper.findComponent(ElUpload).props("onChange") as Function)({ raw: file }); await flushPromises();
    await button("导入并预览").trigger("click");
    await wrapper.setProps({ modelValue: false }); resolvePreview(preview()); await flushPromises();
    await wrapper.setProps({ modelValue: true });
    expect(wrapper.findComponent(ConnectionImportClassification).exists()).toBe(false);
    expect((button("导入并预览").element as HTMLButtonElement).disabled).toBe(true);
  });

  async function openPassword() {
    expect(wrapper.find('input[type="password"]').exists()).toBe(false);
    await button("详情").trigger("click");
    expect(wrapper.find('input[type="password"]').exists()).toBe(false);
    await button("修改密码").trigger("click"); await flushPromises();
  }
  async function testDetails() {
    if (!wrapper.find('[aria-label="连接详情"]').exists()) await button("详情").trigger("click");
    await button("测试连通性（可选）").trigger("click"); await flushPromises();
    await button("保存修改").trigger("click"); await flushPromises();
  }

  async function openExternal(issues: Array<{ code: string; severity: string; message: string }> = []) {
    const external = preview(["系统不能为空", "环境不能为空", ...issues.map((item) => item.message)]);
    Object.assign(external.rows[0], { systemName: "", environmentName: "", name: "订单库", sourceFormat: "navicat",
      password: "recovered-secret", credentialStatus: "recovered", rememberPassword: true, issues });
    previewConnectionWorkbook.mockResolvedValue(external);
    const file = new File(["ncx"], "connections.ncx");
    (wrapper.findComponent(ElUpload).props("onChange") as Function)({ raw: file }); await flushPromises();
    await button("导入并预览").trigger("click"); await flushPromises();
  }

  async function openPreview(): Promise<void> {
    const file = new File(["xlsx"], "connections.xlsx");
    const upload = wrapper.findComponent(ElUpload);
    (upload.props("onChange") as (value: unknown) => void)({ name: file.name, raw: file });
    await flushPromises();
    await button("导入并预览").trigger("click");
    await flushPromises();
  }

  function button(text: string) {
    const found = wrapper.findAll("button").find((item) => item.text().includes(text));
    if (!found) throw new Error(`Button not found: ${text}`);
    return found;
  }
});
