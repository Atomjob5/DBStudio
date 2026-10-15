import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount, enableAutoUnmount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import { defineComponent, onMounted } from "vue";
import HistoryDrawer from "./HistoryDrawer.vue";
import HistoryFilterPopover from "./HistoryFilterPopover.vue";
const request = vi.hoisted(() => vi.fn());
const unsubscribe = vi.hoisted(() => vi.fn());
vi.mock("../bridge/rpc", () => ({ rpc: { request, on: vi.fn(() => unsubscribe) } }));
const drawer = defineComponent({ emits: ["open"], setup(_, { emit }) { onMounted(() => emit("open")); }, template: `<section><slot name="header" title-id="history-title" title-class="history-title" /><slot /></section>` });
const popover = defineComponent({ props: { visible: Boolean },
  template: `<div><slot name="reference" /><slot v-if="visible" /></div>` });
const select = defineComponent({ props: { modelValue: String }, emits: ["update:modelValue"],
  template: `<select :value="modelValue" @change="$emit('update:modelValue', $event.target.value)"><slot /></select>` });
const option = defineComponent({ props: { value: String, label: String }, template: `<option :value="value">{{ label }}</option>` });
const datePicker = defineComponent({ props: { modelValue: String }, template: `<input :value="modelValue" />` });
enableAutoUnmount(afterEach);
const row = { id: "1", executedAt: "2026-10-14T06:00:00Z", status: "SUCCESS", durationMs: 10,
  rowCount: 2, categories: ["QUERY"], contextSource: "snapshot", sqlPreview: "select 1", systemName: "系统甲" };
function render() { return mount(HistoryDrawer, { props: { modelValue: true, loadQuery: vi.fn() },
  global: { plugins: [ElementPlus], stubs: { ElDrawer: drawer, HistoryDetailDialog: true, ElPopover: popover, ElSelect: select, ElOption: option, ElDatePicker: datePicker } } }); }
beforeEach(() => {
  request.mockReset(); unsubscribe.mockClear();
  request.mockImplementation(async (type: string) => type === "history.filters" ? [
    { systemId: "a", systemName: "系统甲", environmentId: "dev", environmentName: "DEV", profileId: "p1", profileName: "开发库" },
    { systemId: "b", systemName: "系统乙", environmentId: "sit", environmentName: "SIT", profileId: "p2", profileName: "测试库" }
  ] : { items: [row], total: 1001 });
});
afterEach(() => vi.useRealTimers());
describe("query history drawer", () => {
  it("uses service paging and opens separate details on row click", async () => {
    const wrapper = render(); await flushPromises();
    expect(request).toHaveBeenCalledWith("history.search", expect.objectContaining({ page: 1, pageSize: 50, category: "ALL" }));
    expect(wrapper.text()).toContain("共 1001 条"); expect(wrapper.text()).toContain("成功");
    expect(wrapper.findAll("button").some(button => button.text() === "打开")).toBe(false);
    await wrapper.get(".el-table__row").trigger("click");
    expect(wrapper.getComponent({ name: "HistoryDetailDialog" }).props()).toMatchObject({ modelValue: true, entryId: "1" });
    expect(wrapper.emitted("update:modelValue")).toBeUndefined();
    await wrapper.get(".el-pager li:nth-child(2)").trigger("click"); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ page: 2 }));
  });
  it("debounces searches, resets paging and ignores stale responses", async () => {
    const wrapper = render(); await flushPromises();
    let finish!: (value: unknown) => void;
    request.mockImplementation((type: string) => type === "history.search" ? new Promise(resolve => { finish = resolve; }) : Promise.resolve([]));
    await wrapper.get(".el-pager li:nth-child(2)").trigger("click"); await flushPromises();
    const previous = finish;
    vi.useFakeTimers();
    await wrapper.get('input[aria-label="搜索历史 SQL"]').setValue("needle");
    previous({ items: [{ ...row, sqlPreview: "stale result" }], total: 1 }); await flushPromises();
    expect(wrapper.text()).not.toContain("stale result");
    const count = request.mock.calls.length;
    await vi.advanceTimersByTimeAsync(299); expect(request.mock.calls).toHaveLength(count);
    await vi.advanceTimersByTimeAsync(1);
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ keyword: "needle", page: 1 }));
    finish({ items: [{ ...row, sqlPreview: "needle result" }], total: 1 }); await flushPromises();
    expect(wrapper.text()).toContain("needle result");
  });
  it("applies category drafts only after confirmation, discards Escape and clears only the category", async () => {
    const wrapper = render(); await flushPromises();
    const vm = wrapper.vm as unknown as { category: string; draftCategory: string; keyword: string; activeFilter: string };
    const category = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史类别")!;
    const count = request.mock.calls.length;
    category.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    vm.draftCategory = "FAILED"; await wrapper.vm.$nextTick();
    expect(request.mock.calls).toHaveLength(count); expect(vm.category).toBe("ALL");
    await category.get('[role="dialog"]').trigger("keydown", { key: "Escape" });
    expect(vm.activeFilter).toBe("");
    category.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    expect(vm.draftCategory).toBe("ALL");
    vm.draftCategory = "FAILED"; category.vm.$emit("apply");
    await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ category: "FAILED" }));
    expect(category.props("active")).toBe(true); expect(category.props("summary")).toContain("失败");
    vm.keyword = "needle"; await wrapper.vm.$nextTick();
    category.vm.$emit("clear"); await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ category: "ALL", keyword: "needle" }));
    expect(category.props("active")).toBe(false);
  });
  it("keeps ownership drafts separate, cascades invalid children and opens only one popover", async () => {
    const wrapper = render(); await flushPromises();
    const vm = wrapper.vm as unknown as { systemId: string; environmentId: string; profileId: string;
      draftSystemId: string; draftEnvironmentId: string; draftProfileId: string; activeFilter: string };
    const context = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史归属")!;
    const time = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史时间")!;
    context.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    const count = request.mock.calls.length;
    vm.draftSystemId = "a"; vm.draftEnvironmentId = "dev"; vm.draftProfileId = "p1";
    await wrapper.vm.$nextTick();
    expect(vm.systemId).toBe(""); expect(request.mock.calls).toHaveLength(count);
    context.vm.$emit("apply"); await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ systemId: "a", environmentId: "dev", profileId: "p1" }));
    expect(context.props("active")).toBe(true); expect(context.props("summary")).toContain("系统甲 / DEV / 开发库");
    context.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    vm.draftSystemId = "b"; await wrapper.vm.$nextTick();
    expect(vm.draftEnvironmentId).toBe(""); expect(vm.draftProfileId).toBe("");
    expect(vm.systemId).toBe("a");
    time.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    expect(context.props("visible")).toBe(false); expect(time.props("visible")).toBe(true);
    context.vm.$emit("update:visible", false); expect(vm.activeFilter).toBe("time");
    context.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    expect(vm.draftSystemId).toBe("a"); expect(vm.draftEnvironmentId).toBe("dev"); expect(vm.draftProfileId).toBe("p1");
    context.vm.$emit("clear"); await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ systemId: "", environmentId: "", profileId: "" }));
  });
  it("validates date drafts, applies Beijing ranges and retains category when clearing dates", async () => {
    const wrapper = render(); await flushPromises();
    const vm = wrapper.vm as unknown as { draftFrom: string | null; draftTo: string | null; dateRange: string[] | null;
      category: string; activeFilter: string; chooseDates: (days: number) => void };
    const time = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史时间")!;
    time.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    const count = request.mock.calls.length;
    vm.draftFrom = "2026-10-14"; await wrapper.vm.$nextTick(); expect(time.props("applyDisabled")).toBe(true);
    vm.draftTo = "2026-10-13"; await wrapper.vm.$nextTick(); expect(time.props("applyDisabled")).toBe(true);
    time.vm.$emit("apply"); expect(vm.dateRange).toBeNull(); expect(request.mock.calls).toHaveLength(count);
    vm.draftTo = "2026-10-14"; await wrapper.vm.$nextTick(); expect(time.props("applyDisabled")).toBe(false);
    time.vm.$emit("apply"); await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ from: "2026-10-13T16:00:00.000Z", to: "2026-10-14T16:00:00.000Z" }));
    expect(time.props("active")).toBe(true);
    vm.category = "FAILED"; time.vm.$emit("clear"); await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ category: "FAILED" }));
    expect(request.mock.calls.at(-1)?.[1]).not.toHaveProperty("from");
    expect(time.props("active")).toBe(false);
    time.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    vm.chooseDates(7); expect(vm.draftFrom).toBeTruthy(); expect(vm.dateRange).toBeNull();
    await wrapper.get('button[aria-label="重置历史筛选"]').trigger("click");
    expect(vm.activeFilter).toBe(""); expect(vm.category).toBe("ALL");
  });
  it("shows only search and filter icons and does not freeze table columns", async () => {
    const wrapper = render(); await flushPromises();
    expect(wrapper.find(".history-filters").exists()).toBe(false);
    expect(wrapper.find(".history-categories").exists()).toBe(false);
    expect(wrapper.findAllComponents(HistoryFilterPopover)).toHaveLength(3);
    expect(wrapper.findAll(".el-table__cell.is-fixed-column--left")).toHaveLength(0);
    expect(wrapper.find('button[aria-label="刷新查询历史"]').exists()).toBe(true);
  });
  it("returns to the first page when unchanged filters are applied", async () => {
    const wrapper = render(); await flushPromises();
    await wrapper.get(".el-pager li:nth-child(2)").trigger("click"); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ page: 2 }));
    const category = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史类别")!;
    category.vm.$emit("update:visible", true); await wrapper.vm.$nextTick(); category.vm.$emit("apply");
    await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(request).toHaveBeenLastCalledWith("history.search", expect.objectContaining({ page: 1, category: "ALL" }));
  });
  it("keeps load errors recoverable and unsubscribes on disposal", async () => {
    request.mockRejectedValueOnce(new Error("服务暂时不可用"));
    const wrapper = render(); await flushPromises(); expect(wrapper.text()).toContain("服务暂时不可用");
    await wrapper.findAll("button").find(button => button.text() === "重试")!.trigger("click"); await flushPromises();
    expect(wrapper.text()).toContain("select 1"); wrapper.unmount(); expect(unsubscribe).toHaveBeenCalledOnce();
  });
});
