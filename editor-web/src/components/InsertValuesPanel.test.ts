import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { defineComponent } from "vue";
import ElementPlus, { ElMessageBox } from "element-plus";
import InsertValuesPanel from "./InsertValuesPanel.vue";
import { parseInsertAt, type InsertSnapshot } from "../sqlInsert";
import type { InsertEditorOpenRequest } from "../insertEditor";

const rpc = vi.hoisted(() => vi.fn());
vi.mock("../bridge/rpc", () => ({ rpc: { request: rpc } }));
const Single = defineComponent({ name: "ResultSingleRecordView", props: ["columns", "row", "editingColumnIndex", "editingValue", "cellStates"],
  emits: ["cell-dblclick", "update:editing-value", "commit-edit", "cancel-edit"], template: "<div class='single-stub' />" });
const Grid = defineComponent({ name: "ResultVirtualGrid", props: ["columns", "rows", "cellStates"],
  emits: ["cell-dblclick", "update:editing-value", "commit-edit"], template: "<div class='grid-stub' />" });
const columns = [{ name: "id", remarks: "用户编号", typeName: "INT", ordinal: 1 }, { name: "name", remarks: "用户姓名", typeName: "VARCHAR", ordinal: 2 }];
let wrapper: VueWrapper | undefined;
function snapshot(sql = "INSERT INTO users(id,name) VALUES(1,'张三'),(2,'李四')", versionId = 1): InsertSnapshot {
  return { modelKey: "editor-1", versionId, sql, offset: 0, statement: parseInsertAt(sql, 0, "mysql")! };
}
function setup(source = snapshot()) {
  const request: InsertEditorOpenRequest = { snapshot: source, editorId: "editor-1", providerId: "mysql", connectionDisplay: "DEV", x: 10, y: 10,
    read: vi.fn(() => snapshot()), apply: vi.fn((value, edits) => {
      let sql = value.sql;
      for (const edit of [...edits].sort((a, b) => b.start - a.start)) sql = sql.slice(0, edit.start) + edit.text + sql.slice(edit.end);
      return snapshot(sql, value.versionId + 1);
    }), dispose: vi.fn() };
  wrapper = mount(InsertValuesPanel, { props: { request, sourceVersion: source.versionId, released: false, opacity: 70 },
    attachTo: document.body, global: { plugins: [ElementPlus], stubs: { ResultSingleRecordView: Single, ResultVirtualGrid: Grid } } });
  return { request, panel: wrapper };
}
function button(text: string) { return wrapper!.findAll("button").find(button => button.attributes("aria-label") === text || button.text() === text)!; }
async function editSingle(column: number, text: string) {
  const single = wrapper!.findComponent(Single);
  single.vm.$emit("cell-dblclick", column); await flushPromises();
  single.vm.$emit("update:editing-value", text); single.vm.$emit("commit-edit"); await flushPromises();
}
beforeEach(() => { rpc.mockReset(); rpc.mockResolvedValue({ supported: true, items: columns }); });
afterEach(() => { wrapper?.unmount(); wrapper = undefined; vi.restoreAllMocks(); });

describe("INSERT value panel", () => {
  it("searches names and comments, shares drafts across views and applies hidden edits across records", async () => {
    const { request } = setup(); await flushPromises();
    expect(document.activeElement).toBe(wrapper!.get(".insert-search").element);
    await editSingle(1, "'王五'");
    expect(wrapper!.attributes("class")).not.toContain("pinned");
    await wrapper!.get('input[aria-label="搜索字段名或字段注释"]').setValue("编号");
    expect(wrapper!.findComponent(Single).props("columns").map((column: { name: string }) => column.name)).toEqual(["id"]);
    await button("网格").trigger("click");
    const grid = wrapper!.findComponent(Grid);
    expect(grid.props("rows")[0].cells[1]).toBe("'王五'");
    grid.vm.$emit("cell-dblclick", 1, 0); await flushPromises();
    grid.vm.$emit("update:editing-value", "200"); grid.vm.$emit("commit-edit"); await flushPromises();
    await button("单行").trigger("click");
    expect(wrapper!.findComponent(Single).props("row").sourceIndex).toBe(1);
    await wrapper!.get(".insert-search").setValue("not found");
    expect(wrapper!.text()).toContain("没有匹配的字段");
    await button("应用到 SQL").trigger("click");
    expect(request.apply).toHaveBeenCalledOnce();
    const edits = vi.mocked(request.apply).mock.calls[0][1];
    expect(edits.map(edit => edit.text).sort()).toEqual(["'王五'", "200"]);
    expect(wrapper!.text()).toContain("0 处修改");
    expect(wrapper!.emitted("close")).toHaveLength(1);
  });
  it("keeps invalid values out of drafts, then commits an active valid value when applying", async () => {
    const { request } = setup(); await flushPromises();
    await editSingle(1, "'unfinished");
    expect(wrapper!.get('[role="alert"]').text()).toContain("未闭合");
    expect(request.apply).not.toHaveBeenCalled();
    expect(wrapper!.emitted("close")).toBeUndefined();
    expect(button("钉住窗口").attributes("aria-pressed")).toBe("false");
    wrapper!.findComponent(Single).vm.$emit("update:editing-value", "NULL");
    await button("应用到 SQL").trigger("click");
    expect(vi.mocked(request.apply).mock.calls[0][1][0].text).toBe("NULL");
  });
  it("blocks stale and released sources and reloads only after confirming discard", async () => {
    const { panel, request } = setup(); await flushPromises();
    await editSingle(0, "99");
    await panel.setProps({ sourceVersion: 2 });
    expect(button("应用到 SQL").attributes("disabled")).toBeDefined();
    expect(panel.text()).toContain("来源 SQL 已变化");
    expect(button("钉住窗口").attributes("aria-pressed")).toBe("false");
    const confirm = vi.spyOn(ElMessageBox, "confirm").mockRejectedValueOnce("cancel");
    await button("重新加载").trigger("click"); await flushPromises();
    expect(request.read).not.toHaveBeenCalled();
    confirm.mockResolvedValueOnce("confirm" as never);
    vi.mocked(request.read).mockReturnValue(snapshot("INSERT INTO users(id,name) VALUES(3,'新值')", 2));
    await button("重新加载").trigger("click"); await flushPromises();
    expect(panel.text()).toContain("0 处修改");
    expect(panel.findComponent(Single).props("row").cells).toEqual(["3", "'新值'"]);
    await panel.setProps({ released: true });
    expect(panel.text()).toContain("来源编辑器已释放");
    expect(button("应用到 SQL").attributes("disabled")).toBeDefined();
  });
  it("does not dismiss dirty panels outside and asks before explicit close", async () => {
    const { panel } = setup(); await flushPromises(); await editSingle(0, "10");
    document.body.dispatchEvent(new Event("pointerdown", { bubbles: true })); await flushPromises();
    expect(panel.emitted("close")).toBeUndefined();
    vi.spyOn(ElMessageBox, "confirm").mockRejectedValueOnce("cancel").mockResolvedValueOnce("confirm" as never);
    await panel.get('button[aria-label="关闭"]').trigger("click"); await flushPromises();
    expect(panel.emitted("close")).toBeUndefined();
    await panel.get('button[aria-label="关闭"]').trigger("click"); await flushPromises();
    expect(panel.emitted("close")).toHaveLength(1);
  });
  it("allows explicit columns without metadata but refuses uncertain implicit mapping", async () => {
    rpc.mockRejectedValue(new Error("offline"));
    setup(); await flushPromises();
    expect(wrapper!.text()).toContain("仍可按显式字段名编辑");
    await editSingle(0, "10");
    expect(button("应用到 SQL").attributes("disabled")).toBeUndefined();
    wrapper!.unmount();
    setup(snapshot("INSERT INTO users VALUES(1,'张三')")); await flushPromises();
    expect(wrapper!.text()).toContain("无法读取隐式插入字段顺序");
    expect(button("应用到 SQL").attributes("disabled")).toBeDefined();
  });
  it("uses the dedicated implicit mapping and verifies every row count", async () => {
    setup(snapshot("INSERT INTO users VALUES(1,'张三'),(2,'李四')")); await flushPromises();
    expect(rpc).toHaveBeenCalledWith("metadata.objectSection", expect.objectContaining({ editorId: "editor-1", name: "users", section: "insert-columns" }));
    expect(wrapper!.findComponent(Single).props("columns").map((column: { name: string }) => column.name)).toEqual(["id", "name"]);
    wrapper!.unmount(); rpc.mockResolvedValue({ supported: true, items: columns.slice(0, 1) });
    setup(snapshot("INSERT INTO users VALUES(1,'张三')")); await flushPromises();
    expect(wrapper!.text()).toContain("表字段数量与 VALUES 值数量不匹配");
  });
  it("resets pending edits in both views and preserves NULL as SQL text", async () => {
    setup(); await flushPromises(); await editSingle(1, "NULL");
    await button("重置修改").trigger("click");
    await button("网格").trigger("click");
    expect(wrapper!.findComponent(Grid).props("rows")[0].cells[1]).toBe("'张三'");
    expect(wrapper!.findComponent(Grid).props("cellStates")).toEqual({});
  });
  it("uses icon-only toolbar controls and moves the current record position to the footer", async () => {
    setup(); await flushPromises();
    expect(wrapper!.find(".insert-match-count").exists()).toBe(false);
    expect(wrapper!.find('input[type="number"]').exists()).toBe(false);
    expect(button("单行").text()).toBe("");
    expect(button("网格").text()).toBe("");
    expect(wrapper!.get(".insert-toolbar").find('[aria-label="数据行导航"]').exists()).toBe(true);
    await button("下一条记录").trigger("click");
    expect(wrapper!.get(".insert-footer").text()).toContain("第 2/2 条 · 0 处修改");
    await button("网格").trigger("click");
    expect(wrapper!.find('[aria-label="数据行导航"]').exists()).toBe(false);
    expect(wrapper!.get(".insert-footer").text()).toContain("2 条数据 · 0 处修改");
  });
  it("lets the user pin and unpin dirty panels and retains explicitly pinned panels after applying", async () => {
    setup(); await flushPromises(); await editSingle(0, "10");
    await button("钉住窗口").trigger("click");
    expect(button("取消钉住").attributes("aria-pressed")).toBe("true");
    await button("取消钉住").trigger("click");
    expect(button("钉住窗口").attributes("aria-pressed")).toBe("false");
    expect(wrapper!.text()).toContain("1 处修改");
    await button("钉住窗口").trigger("click");
    await button("应用到 SQL").trigger("click");
    expect(wrapper!.emitted("close")).toBeUndefined();
    expect(wrapper!.text()).toContain("0 处修改");
    expect(button("取消钉住").attributes("aria-pressed")).toBe("true");
  });
  it("keeps an unpinned panel and its draft when applying fails", async () => {
    const { request } = setup(); await flushPromises(); await editSingle(0, "10");
    vi.mocked(request.apply).mockReturnValue(undefined);
    await button("应用到 SQL").trigger("click");
    expect(wrapper!.emitted("close")).toBeUndefined();
    expect(wrapper!.text()).toContain("未应用修改");
    expect(wrapper!.text()).toContain("1 处修改");
    expect(button("钉住窗口").attributes("aria-pressed")).toBe("false");
  });
});
