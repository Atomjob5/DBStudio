import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import HistoryDetailDialog from "./HistoryDetailDialog.vue";
const request = vi.hoisted(() => vi.fn());
const copy = vi.hoisted(() => vi.fn());
vi.mock("../bridge/rpc", () => ({ rpc: { request } }));
vi.mock("../clipboard", () => ({ writeClipboardText: copy }));
vi.mock("./ObjectDdlViewer.vue", () => ({ default: { props: ["value"], template: "<pre>{{ value }}</pre>" } }));
enableAutoUnmount(afterEach);
const record = { id: "4", sql: "select 1;\nupdate t set n=2;", categories: ["QUERY", "DATA_CHANGE"],
  contextSource: "snapshot", profileName: "原链接", systemName: "订单系统", environmentName: "DEV",
  executedAt: "2026-10-14T06:00:00Z", durationMs: 40, rowCount: 1, status: "FAILED", errorMessage: "syntax error" };
const render = (loadQuery = vi.fn(async () => undefined)) => mount(HistoryDetailDialog, {
  props: { modelValue: true, entryId: "4", loadQuery }, global: { plugins: [ElementPlus], stubs: { teleport: true, transition: false } }
});
beforeEach(() => { request.mockReset().mockResolvedValue(record); copy.mockReset().mockResolvedValue(undefined); });
describe("history detail dialog", () => {
  it("shows full SQL and error, copies them and closes after successful loading", async () => {
    const loadQuery = vi.fn(async () => undefined), wrapper = render(loadQuery); await flushPromises();
    expect(wrapper.getComponent({ name: "ElDialog" }).props("closeOnClickModal")).toBe(true);
    expect(request).toHaveBeenCalledWith("history.detail", { id: "4" });
    expect(wrapper.text()).toContain("混合脚本"); expect(wrapper.text()).toContain("订单系统");
    expect(wrapper.text()).toContain("syntax error"); expect(wrapper.get(".history-sql-view").text()).toBe(record.sql);
    await wrapper.findAll("button").find(item => item.text() === "复制 SQL")!.trigger("click"); await flushPromises();
    expect(copy).toHaveBeenCalledWith(record.sql);
    await wrapper.findAll("button").find(item => item.text() === "复制错误信息")!.trigger("click"); await flushPromises();
    expect(copy).toHaveBeenCalledWith(record.errorMessage);
    await wrapper.findAll("button").find(item => item.text() === "载入新查询")!.trigger("click"); await flushPromises();
    expect(loadQuery).toHaveBeenCalledWith(record); expect(wrapper.emitted("loaded")).toHaveLength(1);
    expect(wrapper.emitted("update:modelValue")).toEqual([[false]]);
  });
  it("warns about reconstructed data and allows retry", async () => {
    request.mockRejectedValueOnce(new Error("历史记录已过期"));
    const wrapper = render(); await flushPromises(); expect(wrapper.text()).toContain("历史记录已过期");
    request.mockResolvedValue({ ...record, contextSource: "reconstructed" });
    await wrapper.findAll("button").find(item => item.text() === "重试")!.trigger("click"); await flushPromises();
    expect(wrapper.text()).toContain("链接归属由当前配置补全"); expect(wrapper.emitted("loaded")).toBeUndefined();
  });
  it("keeps details open when creating the query fails", async () => {
    const wrapper = render(vi.fn(async () => { throw new Error("创建失败"); })); await flushPromises();
    await wrapper.findAll("button").find(item => item.text() === "载入新查询")!.trigger("click"); await flushPromises();
    expect(wrapper.emitted("loaded")).toBeUndefined(); expect(wrapper.emitted("update:modelValue")).toBeUndefined();
  });
  it("deletes an entry and emits deleted", async () => {
    const wrapper = render(); await flushPromises();
    request.mockResolvedValueOnce({ deleted: true });
    await wrapper.findAll("button").find(item => item.text() === "删除")!.trigger("click"); await flushPromises();
    expect(request).toHaveBeenCalledWith("history.delete", { id: "4" });
    expect(wrapper.emitted("deleted")).toEqual([["4"]]);
    expect(wrapper.emitted("update:modelValue")).toEqual([[false]]);
  });
});
