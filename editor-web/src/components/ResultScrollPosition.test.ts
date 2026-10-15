import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { computed, defineComponent, ref } from "vue";
import { createPinia, getActivePinia, setActivePinia } from "pinia";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultPanel from "./ResultPanel.vue";
import ResultVirtualGrid from "./ResultVirtualGrid.vue";
import { useQueryStore } from "../stores/query";
import { useSettingsStore } from "../stores/settings";

enableAutoUnmount(afterEach);

function addResult(editorId: string, executionId: string, resultIndex = 0, small = false): void {
  const columns = Array.from({ length: small ? 1 : 30 }, (_, index) => `field_${index + 1}`);
  useQueryStore().addResult(editorId, { resultIndex, sql: "select * from t", type: "QUERY", columns,
    rows: Array.from({ length: small ? 1 : 200 }, (_, row) => columns.map((_, column) => `${row + 1}:${column + 1}`)),
    updateCount: -1, truncated: false, durationMs: 1, complete: true }, executionId);
  useQueryStore().complete(editorId, {}, executionId);
}

function mountBrowser() {
  const queries = useQueryStore();
  const editorId = ref("a");
  const Harness = defineComponent({
    components: { ResultPanel },
    setup() {
      return {
        executions: computed(() => queries.executionList(editorId.value)),
        active: computed({ get: () => queries.activeResultKeys[editorId.value] ?? 0,
          set: value => { queries.activeResultKeys[editorId.value] = value; } })
      };
    },
    template: '<ResultPanel :executions="executions" v-model:active-result-index="active" />'
  });
  const wrapper = mount(Harness, { global: {
    plugins: [getActivePinia()!, ElementPlus],
    stubs: { ResultHeaderTools: true, IconTooltip: { template: "<span><slot /></span>" } }
  } });
  const grid = () => wrapper.getComponent(ResultVirtualGrid);
  const select = async (editor: string, key?: string) => {
    editorId.value = editor;
    if (key) queries.activeResultKeys[editor] = key;
    await flushPromises();
  };
  return { wrapper, grid, select };
}

describe("result scroll restoration", () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    useSettingsStore().scrollOptimizationBufferScreens = 0;
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(514);
    vi.spyOn(HTMLElement.prototype, "clientHeight", "get").mockReturnValue(200);
    vi.stubGlobal("ResizeObserver", class { observe() {} disconnect() {} });
  });
  afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); });

  it("restores row 10 and column 10 across results, smaller results, editors and empty editors", async () => {
    const queries = useQueryStore();
    queries.start("a", "one");
    addResult("a", "one");
    addResult("a", "one", 1, true);
    queries.start("b", "two");
    addResult("b", "two");
    const { grid, select } = mountBrowser();
    const left = grid().props("columns").slice(0, 9).reduce((total, column) => total + column.width, 0);
    const position = { left, top: 9 * 32 };
    grid().vm.setScrollPosition(position);
    await select("a", "one:1");
    expect(grid().vm.getScrollPosition()).toEqual({ left: 0, top: 0 });
    await select("a", "one");
    expect(grid().vm.getScrollPosition()).toEqual(position);
    expect(grid().get(".result-virtual-grid__header-canvas").attributes("style"))
      .toContain(`translate3d(${-left}px, 0, 0)`);
    await select("b");
    grid().vm.setScrollPosition({ left: 540, top: 960 });
    await select("empty");
    await select("a");
    expect(grid().vm.getScrollPosition()).toEqual(position);
    await select("b");
    expect(grid().vm.getScrollPosition()).toEqual({ left: 540, top: 960 });
    // No scroll event: unmount must still capture the last DOM position.
    grid().get(".result-virtual-grid__viewport").element.scrollTop = 1200;
    await select("a");
    await select("b");
    expect(grid().vm.getScrollPosition().top).toBe(1200);
    await Promise.all([select("a", "one"), select("b"), select("a", "one:1")]);
    expect(grid().vm.getScrollPosition()).toEqual({ left: 0, top: 0 });
    await select("a", "one");
    expect(grid().vm.getScrollPosition()).toEqual(position);
  }, 20_000);

  it("retains independent field filters and positions across both kinds of switching", async () => {
    const queries = useQueryStore();
    queries.start("a", "one"); addResult("a", "one"); addResult("a", "one", 1);
    queries.start("b", "two"); addResult("b", "two");
    const { wrapper, grid, select } = mountBrowser();
    const fields = () => wrapper.findComponent({ name: "ElSelect" });
    const firstFields = Array.from({ length: 22 }, (_, index) => index + 1);
    fields().vm.$emit("update:modelValue", firstFields);
    await flushPromises();
    grid().vm.setScrollPosition({ left: 700, top: 288 });
    await select("a", "one:1");
    const secondFields = Array.from({ length: 20 }, (_, index) => index + 4);
    fields().vm.$emit("update:modelValue", secondFields);
    await flushPromises();
    grid().vm.setScrollPosition({ left: 450, top: 640 });
    await select("b");
    const otherFields = Array.from({ length: 25 }, (_, index) => index);
    fields().vm.$emit("update:modelValue", otherFields);
    await flushPromises();
    grid().vm.setScrollPosition({ left: 900, top: 1280 });
    for (let round = 0; round < 3; round++) {
      await select("a");
      expect(fields().props("modelValue")).toEqual(secondFields);
      expect(grid().vm.getScrollPosition()).toEqual({ left: 450, top: 640 });
      await select("a", "one");
      expect(fields().props("modelValue")).toEqual(firstFields);
      expect(grid().props("columns").map(column => column.sourceIndex)).toEqual(firstFields);
      expect(grid().vm.getScrollPosition()).toEqual({ left: 700, top: 288 });
      await select("a", "one:1");
      await select("b");
      expect(fields().props("modelValue")).toEqual(otherFields);
      expect(grid().vm.getScrollPosition()).toEqual({ left: 900, top: 1280 });
    }
  }, 20_000);

  it("preserves positions through append, streamed rows and single-record return", async () => {
    const queries = useQueryStore();
    queries.start("a", "one"); addResult("a", "one");
    const { wrapper, grid, select } = mountBrowser();
    grid().vm.setScrollPosition({ left: 600, top: 288 });
    grid().vm.$emit("cell-pointerdown", { button: 0, preventDefault() {} }, 9, 9);
    await flushPromises();
    await wrapper.get(".single-record-button").trigger("click");
    await wrapper.get(".single-record-button").trigger("click");
    await flushPromises();
    expect(grid().vm.getScrollPosition()).toEqual({ left: 600, top: 288 });
    await wrapper.get(".single-record-button").trigger("click");
    queries.start("a", "appended", "append"); addResult("a", "appended");
    await flushPromises();
    expect(grid().vm.getScrollPosition()).toEqual({ left: 0, top: 0 });
    grid().vm.setScrollPosition({ left: 350, top: 640 });
    queries.appendRows("a", 0, [Array.from({ length: 30 }, () => "extra")], "appended");
    await flushPromises();
    expect(grid().vm.getScrollPosition()).toEqual({ left: 350, top: 640 });
    await select("a", "one");
    expect(grid().vm.getScrollPosition()).toEqual({ left: 600, top: 288 });
    await select("a", "appended");
    expect(grid().vm.getScrollPosition()).toEqual({ left: 350, top: 640 });
    queries.start("a", "replacement"); addResult("a", "replacement");
    await flushPromises();
    expect(grid().vm.getScrollPosition()).toEqual({ left: 0, top: 0 });
  }, 20_000);
});
