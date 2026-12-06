import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount, enableAutoUnmount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import { defineComponent, onMounted } from "vue";
import HistoryDrawer from "./HistoryDrawer.vue";
import HistoryFilterPopover from "./HistoryFilterPopover.vue";
const request = vi.hoisted(() => vi.fn());
const unsubscribe = vi.hoisted(() => vi.fn());
const copy = vi.hoisted(() => vi.fn());
vi.mock("../bridge/rpc", () => ({ rpc: { request, on: vi.fn(() => unsubscribe) } }));
vi.mock("../clipboard", () => ({ writeClipboardText: copy }));
const drawer = defineComponent({ props: { closeOnPressEscape: Boolean }, emits: ["open"], setup(_, { emit }) { onMounted(() => emit("open")); }, template: `<section><slot name="header" title-id="history-title" title-class="history-title" /><slot /></section>` });
const popover = defineComponent({ props: { visible: Boolean },
  template: `<div><slot name="reference" /><slot v-if="visible" /></div>` });
const select = defineComponent({ props: { modelValue: String }, emits: ["update:modelValue"],
  template: `<select :value="modelValue" @change="$emit('update:modelValue', $event.target.value)"><slot /></select>` });
const option = defineComponent({ props: { value: String, label: String }, template: `<option :value="value">{{ label }}</option>` });
const datePicker = defineComponent({ props: { modelValue: String }, template: `<input :value="modelValue" />` });
enableAutoUnmount(afterEach);
const row = { id: "1", executedAt: "2026-10-14T06:00:00Z", status: "SUCCESS", durationMs: 10,
  rowCount: 2, categories: ["QUERY"], contextSource: "snapshot", sqlPreview: "SELECT * FROM user_data", systemName: "系统甲", environmentName: "DEV", profileName: "开发库" };
function render(extraProps: Record<string, unknown> = {}) {
  return mount(HistoryDrawer, {
    props: { modelValue: true, loadQuery: vi.fn(async () => undefined), ...extraProps },
    global: { plugins: [ElementPlus], stubs: { ElDrawer: drawer, HistoryDetailDialog: true, ElPopover: popover, ElSelect: select, ElOption: option, ElDatePicker: datePicker } }
  });
}
function lastSearchPayload() {
  const call = [...request.mock.calls].reverse().find(args => args[0] === "history.search");
  return call?.[1];
}
beforeEach(() => {
  request.mockReset(); unsubscribe.mockClear(); copy.mockReset().mockResolvedValue(undefined);
  request.mockImplementation(async (type: string) => {
    if (type === "history.filters") {
      return [
        { systemId: "a", systemName: "系统甲", environmentId: "dev", environmentName: "DEV", profileId: "p1", profileName: "开发库" },
        { systemId: "b", systemName: "系统乙", environmentId: "sit", environmentName: "SIT", profileId: "p2", profileName: "测试库" }
      ];
    }
    if (type === "history.detail") return { ...row, sql: "SELECT * FROM user_data /* full */" };
    return { items: [row], total: 1001 };
  });
});
afterEach(() => vi.useRealTimers());
describe("query history drawer", () => {
  it("uses service paging and opens separate details on row click", async () => {
    const wrapper = render(); await flushPromises();
    expect(lastSearchPayload()).toMatchObject({ page: 1, pageSize: 50, category: "ALL", status: "ALL", sortBy: "executedAt", sortDir: "desc" });
    expect(wrapper.text()).toContain("共 1001 条"); expect(wrapper.text()).toContain("成功");
    await wrapper.get(".el-table__row").trigger("click");
    expect(wrapper.getComponent({ name: "HistoryDetailDialog" }).props()).toMatchObject({ modelValue: true, entryId: "1" });
    expect(wrapper.emitted("update:modelValue")).toBeUndefined();
    await wrapper.get(".el-pager li:nth-child(2)").trigger("click"); await flushPromises();
    expect(lastSearchPayload()).toMatchObject({ page: 2 });
  });

  it("debounces searches, aborts in-flight requests, highlights multi-terms and ignores stale responses", async () => {
    const wrapper = render(); await flushPromises();
    let finish!: (value: unknown) => void;
    let firstSignal: AbortSignal | undefined;
    request.mockImplementation((type: string, _payload: unknown, _timeout: unknown, signal?: AbortSignal) => {
      if (type === "history.search") {
        if (!firstSignal) firstSignal = signal;
        return new Promise(resolve => { finish = resolve; });
      }
      return Promise.resolve([]);
    });
    await wrapper.get(".el-pager li:nth-child(2)").trigger("click"); await flushPromises();
    const previous = finish;
    expect(firstSignal?.aborted).toBe(false);
    vi.useFakeTimers();
    await wrapper.get('input[aria-label="搜索历史 SQL"]').setValue("sel data");
    expect(firstSignal?.aborted).toBe(true);
    previous({ items: [{ ...row, sqlPreview: "stale result" }], total: 1 }); await flushPromises();
    expect(wrapper.text()).not.toContain("stale result");
    const count = request.mock.calls.length;
    await vi.advanceTimersByTimeAsync(299); expect(request.mock.calls).toHaveLength(count);
    await vi.advanceTimersByTimeAsync(1);
    expect(lastSearchPayload()).toMatchObject({ keyword: "sel data", page: 1 });
    finish({ items: [row], total: 1 }); await flushPromises();
    const marks = wrapper.findAll("mark.history-sql-hit").map(m => m.text());
    expect(marks).toEqual(["SEL", "data"]);
  });

  it("closes only the active popover on Escape without closing the drawer", async () => {
    const wrapper = render(); await flushPromises();
    const statusPop = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史状态")!;
    statusPop.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    expect(statusPop.props("visible")).toBe(true);
    expect(wrapper.getComponent(drawer).props("closeOnPressEscape")).toBe(false);
    window.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true }));
    await wrapper.vm.$nextTick();
    expect(statusPop.props("visible")).toBe(false);
    expect(wrapper.emitted("update:modelValue")).toBeUndefined();
    expect(wrapper.getComponent(drawer).props("closeOnPressEscape")).toBe(true);
  });

  it("applies status & category immediately and exposes removable active filter chips", async () => {
    const wrapper = render({ currentProfileId: "p1", currentProfileName: "开发库" }); await flushPromises();
    const statusPop = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史状态")!;
    const categoryPop = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史类别")!;

    statusPop.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    await statusPop.findAll("button.history-option-item").find(b => b.text().includes("失败"))!.trigger("click");
    await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(lastSearchPayload()).toMatchObject({ status: "FAILED" });
    expect(wrapper.text()).toContain("状态: 失败");

    categoryPop.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    await categoryPop.findAll("button.history-option-item").find(b => b.text().includes("数据变更"))!.trigger("click");
    await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(lastSearchPayload()).toMatchObject({ status: "FAILED", category: "DATA_CHANGE" });
    expect(wrapper.text()).toContain("类别: 数据变更");

    await wrapper.get(".history-current-conn-btn").trigger("click");
    await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(lastSearchPayload()).toMatchObject({ profileId: "p1" });
    expect(wrapper.text()).toContain("当前连接: 开发库");

    await wrapper.get('button[aria-label="重置历史筛选"]').trigger("click");
    await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(lastSearchPayload()).toMatchObject({ status: "ALL", category: "ALL", profileId: "" });
    expect(wrapper.find(".history-active-chips").exists()).toBe(false);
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
    expect(lastSearchPayload()).toMatchObject({ systemId: "a", environmentId: "dev", profileId: "p1" });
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
    expect(lastSearchPayload()).toMatchObject({ systemId: "", environmentId: "", profileId: "" });
  });

  it("validates date drafts, supports duration sorting and quick row copy", async () => {
    const wrapper = render(); await flushPromises();
    const vm = wrapper.vm as unknown as { draftFrom: string | null; draftTo: string | null; dateRange: string[] | null };
    const time = wrapper.findAllComponents(HistoryFilterPopover).find(item => item.props("label") === "筛选历史时间")!;
    time.vm.$emit("update:visible", true); await wrapper.vm.$nextTick();
    const count = request.mock.calls.length;
    vm.draftFrom = "2026-10-14"; await wrapper.vm.$nextTick(); expect(time.props("applyDisabled")).toBe(true);
    vm.draftTo = "2026-10-13"; await wrapper.vm.$nextTick(); expect(time.props("applyDisabled")).toBe(true);
    time.vm.$emit("apply"); expect(vm.dateRange).toBeNull(); expect(request.mock.calls).toHaveLength(count);
    vm.draftTo = "2026-10-14"; await wrapper.vm.$nextTick(); expect(time.props("applyDisabled")).toBe(false);
    time.vm.$emit("apply"); await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(lastSearchPayload()).toMatchObject({ from: "2026-10-13T16:00:00.000Z", to: "2026-10-14T16:00:00.000Z" });

    await wrapper.findAll("button.history-sort-header").find(b => b.text().includes("耗时"))!.trigger("click");
    await wrapper.vm.$nextTick(); await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises();
    expect(lastSearchPayload()).toMatchObject({ sortBy: "durationMs", sortDir: "desc" });

    await wrapper.findAll("button.history-row-action-btn").find(b => b.text() === "复制")!.trigger("click");
    await flushPromises();
    expect(request).toHaveBeenCalledWith("history.detail", { id: "1" });
    expect(copy).toHaveBeenCalledWith("SELECT * FROM user_data /* full */");
  });

  it("preserves stale rows on refresh error, allows recovery and unsubscribes on disposal", async () => {
    const wrapper = render(); await flushPromises();
    expect(wrapper.text()).toContain("SELECT * FROM user_data");
    request.mockRejectedValueOnce(new Error("请求超时：/api/v1/history/search"));
    await wrapper.get('button[aria-label="刷新查询历史"]').trigger("click"); await flushPromises();
    expect(wrapper.text()).toContain("请求超时：/api/v1/history/search");
    expect(wrapper.text()).toContain("SELECT * FROM user_data");
    await wrapper.findAll("button").find(button => button.text() === "重试")!.trigger("click"); await flushPromises();
    expect(wrapper.text()).toContain("SELECT * FROM user_data");
    wrapper.unmount(); expect(unsubscribe).toHaveBeenCalledOnce();
  });
});
