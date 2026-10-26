import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, getActivePinia, setActivePinia } from "pinia";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultPanel from "./ResultPanel.vue";
import ResultVirtualGrid from "./ResultVirtualGrid.vue";
import ResultSingleRecordView from "./ResultSingleRecordView.vue";
import { useQueryStore } from "../stores/query";
import { useSettingsStore } from "../stores/settings";
import type { QueryExecutionState } from "../types";

enableAutoUnmount(afterEach);
const execution = (executionId = "one"): QueryExecutionState => ({
  executionId, editorId: "e", busy: false, cancelled: false, failed: false, durationMs: 0,
  results: [{ resultIndex: 0, sql: "select * from t", type: "QUERY", columns: Array.from({ length: 30 }, (_, i) => `field_${i}`),
    rows: Array.from({ length: 80 }, (_, row) => Array.from({ length: 30 }, (_, i) => `${row}:${i}`)),
    updateCount: -1, truncated: false, durationMs: 1, complete: true }]
});
function mountPanel(executions = [execution()], attachTo?: HTMLElement) {
  return mount(ResultPanel, { attachTo, props: { executions, activeResultIndex: executions[0].executionId },
    global: { plugins: [getActivePinia()!, ElementPlus] } });
}

describe("column jump integration", () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
  });
  afterEach(() => vi.useRealTimers());

  it.each([false, true])("focuses the search when manually opening the panel (pinned: %s)", async pinned => {
    useSettingsStore().initialize({ "result.columnJumpPanelPinned": String(pinned) }, []);
    const wrapper = mountPanel([execution()], document.body);
    if (pinned) await wrapper.get('[aria-label="关闭跳转列面板"]').trigger("click");
    await wrapper.get(".column-jump-button").trigger("click");
    expect(document.activeElement).toBe(wrapper.get('.column-jump-search input').element);
    await wrapper.get('[aria-label="关闭跳转列面板"]').trigger("click");
    await wrapper.get(".column-jump-button").trigger("click");
    expect(document.activeElement).toBe(wrapper.get('.column-jump-search input').element);
  });

  it("preserves outside focus when pinned panels mount, refresh and switch results", async () => {
    const editor = document.createElement("textarea");
    document.body.append(editor);
    editor.focus();
    try {
      useSettingsStore().initialize({ "result.columnJumpPanelPinned": "true" }, []);
      const wrapper = mountPanel([execution(), execution("two")], document.body);
      expect(wrapper.find('.column-jump-panel').exists()).toBe(true);
      expect(document.activeElement).toBe(editor);
      await wrapper.setProps({ activeResultIndex: "two" });
      expect(wrapper.find('.column-jump-panel').exists()).toBe(true);
      expect(document.activeElement).toBe(editor);
      for (const executionId of ["three", "four"]) {
        await wrapper.setProps({ executing: true });
        expect(wrapper.find('.column-jump-panel').exists()).toBe(false);
        await wrapper.setProps({ executions: [execution(executionId)], activeResultIndex: executionId, executing: false });
        expect(wrapper.find('.column-jump-panel').exists()).toBe(true);
        expect(document.activeElement).toBe(editor);
      }
    } finally {
      editor.remove();
    }
  });

  it("places the button before single record and retains per-result searches across close and tab switches", async () => {
    const wrapper = mountPanel([execution(), execution("two")]);
    const button = wrapper.get(".column-jump-button");
    expect(button.element.compareDocumentPosition(wrapper.get(".single-record-button").element) & 4).toBe(4);
    await button.trigger("click");
    await wrapper.get('.column-jump-search input').setValue("field_2");
    await wrapper.get('[data-column-index="29"]').trigger("click");
    expect(wrapper.get<HTMLInputElement>('.column-jump-search input').element.value).toBe("field_2");
    await wrapper.get('[aria-label="关闭跳转列面板"]').trigger("click");
    await button.trigger("click");
    expect(wrapper.get<HTMLInputElement>('.column-jump-search input').element.value).toBe("field_2");
    await wrapper.setProps({ activeResultIndex: "two" });
    expect(wrapper.find('.column-jump-panel').exists()).toBe(false);
    await button.trigger("click");
    expect(wrapper.get<HTMLInputElement>('.column-jump-search input').element.value).toBe("");
    await wrapper.get('.column-jump-search input').setValue("field_1");
    await wrapper.setProps({ activeResultIndex: "one" });
    await button.trigger("click");
    expect(wrapper.get<HTMLInputElement>('.column-jump-search input').element.value).toBe("field_2");
  });

  it("reveals a hidden column without moving vertically or changing selection and supports single record fields", async () => {
    const wrapper = mountPanel();
    const grid = wrapper.getComponent(ResultVirtualGrid);
    const viewport = grid.get(".result-virtual-grid__viewport").element;
    Object.defineProperties(viewport, { clientWidth: { configurable: true, value: 500 }, clientHeight: { configurable: true, value: 100 } });
    grid.vm.setScrollPosition({ left: 0, top: 400 });
    grid.vm.$emit("cell-pointerdown", { button: 0, preventDefault() {} }, 15, 0);
    await flushPromises();
    const selected = grid.props("selectedCellKeys");
    const selector = wrapper.findComponent({ name: "ElSelect" });
    selector.vm.$emit("update:modelValue", [0]);
    await flushPromises();
    await wrapper.get(".column-jump-button").trigger("click");
    await wrapper.get('[data-column-index="29"]').trigger("click");
    await flushPromises();
    expect(selector.props("modelValue")).toEqual([0, 29]);
    expect(grid.vm.getScrollPosition().top).toBe(400);
    expect(grid.props("selectedCellKeys")).toEqual(selected);
    expect(grid.get(".result-column-jump-highlight").text()).toContain("field_29");
    await wrapper.get(".single-record-button").trigger("click");
    const singleViewport = wrapper.getComponent(ResultSingleRecordView).get(".result-virtual-grid__viewport").element;
    Object.defineProperties(singleViewport, { clientWidth: { value: 500 }, clientHeight: { value: 100 } });
    await wrapper.get('[data-column-index="20"]').trigger("click");
    await flushPromises();
    const single = wrapper.getComponent(ResultSingleRecordView);
    expect(single.props("row").sourceIndex).toBe(15);
    expect(single.props("columns").map(column => column.index)).toEqual([0, 20, 29]);
    expect(single.get(".result-field-jump-highlight").text()).toContain("field_20");
  });

  it("opens pinned panels for new results, allows explicit close and disables invalid results", async () => {
    useSettingsStore().initialize({ "result.columnJumpPanelPinned": "true" }, []);
    const wrapper = mountPanel();
    expect(wrapper.find('.column-jump-panel').exists()).toBe(true);
    await wrapper.get('[aria-label="关闭跳转列面板"]').trigger("click");
    expect(wrapper.find('.column-jump-panel').exists()).toBe(false);
    const next = execution("two");
    next.results[0].rows = [];
    await wrapper.setProps({ executions: [next], activeResultIndex: "two" });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element;
    Object.defineProperties(viewport, { clientWidth: { configurable: true, value: 500 }, clientHeight: { configurable: true, value: 100 } });
    expect(wrapper.find('.column-jump-panel').exists()).toBe(true);
    await wrapper.get('[data-column-index="29"]').trigger("click");
    await flushPromises();
    expect(wrapper.get(".result-column-jump-highlight").text()).toContain("field_29");
    await wrapper.setProps({ executing: true });
    expect(wrapper.get(".column-jump-button").attributes("disabled")).toBeDefined();
    expect(wrapper.find('.column-jump-panel').exists()).toBe(false);
    await wrapper.setProps({ executing: false, executions: [{ ...next, results: [{ ...next.results[0], errorMessage: "error" }] }] });
    expect(wrapper.get(".column-jump-button").attributes("disabled")).toBeDefined();
  });

  it("cleans searches on replacement, result close and editor close while keeping retained results", () => {
    const queries = useQueryStore();
    queries.start("e", "one");
    queries.columnJumpQueries["one:0"] = "name";
    queries.start("e", "two", "append");
    queries.columnJumpQueries["two:0"] = "id";
    expect(queries.columnJumpQueries["one:0"]).toBe("name");
    queries.removeExecution("e", "two");
    expect(queries.columnJumpQueries).toEqual({ "one:0": "name" });
    queries.start("e", "three");
    expect(queries.columnJumpQueries).toEqual({});
    queries.columnJumpQueries["three:0"] = "id";
    queries.clearEditor("e");
    expect(queries.columnJumpQueries).toEqual({});
  });
});
