import { afterEach, describe, expect, it } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import ElementPlus, { ElDropdown, ElPagination, ElSelect } from "element-plus";
import ConnectionImportClassification from "./ConnectionImportClassification.vue";
import type { ConnectionImportRow } from "../types";

function rows(count: number): ConnectionImportRow[] {
  return Array.from({ length: count }, (_, i) => ({ rowId: `row-${i}`, sourceRow: i + 1, profileId: `id-${i}`,
    sourceFolder: i < 110 ? "订单" : "资金", sourceFormat: "navicat", name: `库-${i}`, providerId: "mysql",
    systemName: "", environmentName: "", settings: { host: `host-${i}`, username: "root" },
    createsSystem: false, createsEnvironment: false, operation: "create", matchedProfileId: "",
    matchedRevision: "", errors: ["系统不能为空"], warnings: [], rememberPassword: false }));
}
let wrapper: VueWrapper;
afterEach(() => { wrapper?.unmount(); document.body.innerHTML = ""; });
function mountRows(count = 201) {
  wrapper = mount(ConnectionImportClassification, { attachTo: document.body, global: { plugins: [ElementPlus] },
    props: { rows: rows(count), systems: [{ id: "s", name: "订单系统", revision: "1" }],
      environments: [{ id: "e", name: "DEV", systemId: "s", revision: "1" }], providers: [], credentialLabel: () => "已恢复密码" } });
  return wrapper;
}
function button(text: string) { return wrapper.findAll("button").find((item) => item.text().includes(text))!; }
async function target() {
  if (!wrapper.find('[aria-label="设置目标分类"]').exists()) await button("归类所选").trigger("click");
  const selects = wrapper.findAllComponents(ElSelect).slice(-2);
  selects[0].vm.$emit("update:modelValue", "订单系统"); await flushPromises();
  selects[1].vm.$emit("update:modelValue", "DEV"); await flushPromises();
}
describe("ConnectionImportClassification", () => {
  it("starts with four columns and reveals filters and batch actions only on demand", async () => {
    mountRows(3); await flushPromises();
    expect(wrapper.find(".classification-actions").exists()).toBe(false);
    expect(wrapper.find(".classification-target").exists()).toBe(false);
    expect(wrapper.find(".classification-filters").exists()).toBe(false);
    expect(wrapper.findAll("thead th")).toHaveLength(4);
    const input = rows(3); input[0].operation = "update"; input[0].errors = [];
    await wrapper.setProps({ rows: input });
    await button("更新 1").trigger("click");
    expect(wrapper.findAll('[aria-label^="选择 库-"] input')).toHaveLength(1);
    await button("待处理 2").trigger("click");
    expect(wrapper.findAll('[aria-label^="选择 库-"] input')).toHaveLength(2);
    await button("待处理 2").trigger("click");
    expect(wrapper.findAll('[aria-label^="选择 库-"] input')).toHaveLength(3);
  });

  it("renders at most one page even with 5000 connections and selects across pages", async () => {
    mountRows(5000); await flushPromises();
    expect(wrapper.findAll('[aria-label^="选择 库-"] input')).toHaveLength(100);
    await wrapper.find('[aria-label="选择当前页"] input').setValue(true);
    expect(wrapper.text()).toContain("已选择 100 条");
    wrapper.findComponent(ElPagination).vm.$emit("update:current-page", 2); await flushPromises();
    await wrapper.find('[aria-label="选择 库-100"] input').setValue(true);
    expect(wrapper.text()).toContain("已选择 101 条");
    await target(); await button("应用分类").trigger("click");
    const [ids, system, environment] = wrapper.emitted("apply")![0] as [string[], string, string];
    expect(ids).toHaveLength(101); expect(ids).toContain("row-100");
    expect(system).toBe("订单系统"); expect(environment).toBe("DEV");
  });

  it("clears selection on filtering and applies only the complete filtered set", async () => {
    mountRows(); await flushPromises(); await wrapper.find('[aria-label="选择当前页"] input').setValue(true); await button("选择全部筛选结果").trigger("click");
    expect(wrapper.text()).toContain("已选择 201 条");
    await button("筛选").trigger("click");
    wrapper.findAllComponents(ElSelect)[0].vm.$emit("update:modelValue", "订单"); await flushPromises();
    expect(wrapper.find(".classification-actions").exists()).toBe(false);
    await wrapper.find('[aria-label="选择当前页"] input').setValue(true);
    await button("选择全部筛选结果").trigger("click");
    expect(wrapper.text()).toContain("已选择 110 条");
    await target(); await button("应用分类").trigger("click");
    const ids = wrapper.emitted("apply")![0][0] as string[];
    expect(ids).toHaveLength(110); expect(ids).not.toContain("row-110");
  });

  it("closes the category editor when selection changes so it cannot apply to stale targets", async () => {
    mountRows(2); await flushPromises();
    await wrapper.find('[aria-label="选择当前页"] input').setValue(true);
    await button("归类所选").trigger("click");
    expect(wrapper.find('[aria-label="设置目标分类"]').exists()).toBe(true);
    await wrapper.find('[aria-label="选择 库-0"] input').setValue(false);
    expect(wrapper.find('[aria-label="设置目标分类"]').exists()).toBe(false);
    await target(); await button("应用分类").trigger("click");
    expect(wrapper.emitted("apply")![0][0]).toEqual(["row-1"]);
  });

  it("allows draft categories and resets environment when the system changes", async () => {
    mountRows(2); wrapper.findComponent(ElDropdown).vm.$emit("command", "classify"); await flushPromises(); await target();
    const selects = wrapper.findAllComponents(ElSelect).slice(-2);
    selects[0].vm.$emit("update:modelValue", "新系统"); selects[0].vm.$emit("change", "新系统");
    await flushPromises();
    expect(selects[1].props("modelValue")).toBe("");
    expect(button("应用分类").attributes("disabled")).toBeDefined();
    selects[1].vm.$emit("update:modelValue", "新环境"); await flushPromises();
    await button("应用分类").trigger("click");
    expect(wrapper.emitted("apply")![0]).toEqual([["row-0", "row-1"], "新系统", "新环境"]);
  });

  it("excludes assigned rows from apply-all-unassigned and supports removing selected rows", async () => {
    mountRows(3);
    const input = rows(3); input[0].systemName = "已有系统"; input[0].environmentName = "PROD";
    await wrapper.setProps({ rows: input }); wrapper.findComponent(ElDropdown).vm.$emit("command", "classify"); await flushPromises(); await target();
    await button("应用分类").trigger("click");
    expect(wrapper.emitted("apply")![0][0]).toEqual(["row-1", "row-2"]);
    await wrapper.find('[aria-label="选择 库-0"] input').setValue(true);
    await button("移除所选").trigger("click");
    expect(wrapper.emitted("remove")![0]).toEqual([["row-0"]]);
  });
});
