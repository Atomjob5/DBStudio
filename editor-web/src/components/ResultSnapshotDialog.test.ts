import { afterEach, describe, expect, it, vi } from "vitest";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultSnapshotDialog from "./ResultSnapshotDialog.vue";
import { createResultSnapshot } from "../resultSnapshot";
import { resultColumnOptions } from "../columnFilter";

enableAutoUnmount(afterEach);
const exportMocks = vi.hoisted(() => ({ png: vi.fn(), download: vi.fn(), copy: vi.fn() }));
vi.mock("../resultSnapshot", async importOriginal => ({
  ...await importOriginal<typeof import("../resultSnapshot")>(), resultSnapshotPng: exportMocks.png,
  downloadSnapshotPng: exportMocks.download, copySnapshotPng: exportMocks.copy
}));
const source = () => createResultSnapshot(resultColumnOptions(["id", "中文"], ["id", "中文"].map(label => ({
  label, name: label, typeName: "VARCHAR", remarks: `${label}备注`, table: "t", catalog: "db", schema: ""
}))), [{ sourceIndex: 0, cells: ["1", '<img src=x>\n中文'] }, { sourceIndex: 1, cells: [null, ""] }], "db.t");
function dialog(value = source()) {
  return mount(ResultSnapshotDialog, { props: { modelValue: true, theme: "light", source: value },
    global: { plugins: [ElementPlus], stubs: { teleport: true, transition: false } } });
}
afterEach(() => vi.clearAllMocks());

describe("snapshot dialog", () => {
  it("renders data as text, transposes it and retains original counts", async () => {
    const wrapper = dialog();
    await flushPromises();
    expect(wrapper.find(".result-snapshot-table img").exists()).toBe(false);
    expect(wrapper.get(".result-snapshot-table").text()).toContain("<img src=x>\n中文");
    expect(wrapper.get(".snapshot-null").text()).toBe("NULL");
    expect(wrapper.get(".result-snapshot-counts").text()).toBe("2 行2 列4 个单元格");
    await wrapper.get('[aria-label="转置"]').setValue(true);
    expect(wrapper.findAll("thead th").map(node => node.text())).toEqual(["#", "字段名", "#1", "#2"]);
    expect(wrapper.findAll("tbody th").map(node => node.text())).toEqual(["id", "中文"]);
    expect(wrapper.get(".result-snapshot-counts").text()).toBe("2 行2 列4 个单元格");
  });

  it("links metadata controls to field names and supports title clearing and reset", async () => {
    const wrapper = dialog();
    await flushPromises();
    await wrapper.get('[aria-label="字段类型"]').setValue(true);
    await wrapper.get('[aria-label="字段描述"]').setValue(true);
    expect(wrapper.findAll(".snapshot-meta")).toHaveLength(4);
    await wrapper.get('[aria-label="字段名"]').setValue(false);
    expect(wrapper.get('[aria-label="字段类型"]').attributes("disabled")).toBeDefined();
    expect(wrapper.get('[aria-label="字段描述"]').attributes("disabled")).toBeDefined();
    await wrapper.get('[aria-label="字段名"]').setValue(true);
    expect(wrapper.findAll(".snapshot-meta")).toHaveLength(0);
    await wrapper.get('[aria-label="截图标题"]').setValue("");
    await wrapper.get('[aria-label="窗口按钮"]').setValue(false);
    expect(wrapper.find(".result-snapshot-bar").exists()).toBe(false);
    await wrapper.findAll("button").find(button => button.text() === "深色")!.trigger("click");
    expect(wrapper.get(".result-snapshot-export").attributes("data-snapshot-theme")).toBe("dark");
    await wrapper.findAll("button").find(button => button.text() === "重置")!.trigger("click");
    expect(wrapper.get(".result-snapshot-title").text()).toBe("db.t");
    expect(wrapper.get(".result-snapshot-export").attributes("data-snapshot-theme")).toBe("light");
    await wrapper.setProps({ modelValue: false });
    await wrapper.setProps({ modelValue: true, theme: "dark" });
    expect(wrapper.get(".result-snapshot-export").attributes("data-snapshot-theme")).toBe("dark");
  });

  it("disables absent metadata and locks export until it completes", async () => {
    const value = source();
    value.columns.forEach(column => { column.typeName = ""; column.remarks = ""; });
    const wrapper = dialog(value);
    await flushPromises();
    expect(wrapper.get('[aria-label="字段类型"]').attributes("disabled")).toBeDefined();
    expect(wrapper.get('[aria-label="字段描述"]').attributes("disabled")).toBeDefined();
    let finish!: (value: Blob) => void;
    exportMocks.png.mockReturnValue(new Promise<Blob>(resolve => { finish = resolve; }));
    const save = wrapper.findAll("button").find(button => button.text() === "保存 PNG")!;
    await save.trigger("click");
    const close = wrapper.findAll("button").find(button => button.text() === "关闭")!;
    expect(close.attributes("disabled")).toBeDefined();
    expect(wrapper.get('[aria-label="截图标题"]').attributes("disabled")).toBeDefined();
    finish(new Blob(["png"]));
    await flushPromises();
    expect(exportMocks.download).toHaveBeenCalledWith(expect.any(Blob), "db.t");
    expect(wrapper.findAll("button").find(button => button.text() === "关闭")!.attributes("disabled")).toBeUndefined();
  });
});
