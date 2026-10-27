import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultPanel from "./ResultPanel.vue";
import ResultVirtualGrid from "./ResultVirtualGrid.vue";
import ResultDataContextMenu from "./ResultDataContextMenu.vue";
import ResultSnapshotDialog from "./ResultSnapshotDialog.vue";
import type { QueryExecutionState } from "../types";
import type { VNode } from "vue";
import { useColumnLayoutStore } from "../stores/columnLayout";
import { columnIdentityKeys } from "../columnLayout";

enableAutoUnmount(afterEach);
beforeEach(() => setActivePinia(createPinia()));
const pointer = (modifiers = {}) => ({ button: 0, preventDefault: vi.fn(), stopPropagation: vi.fn(),
  ctrlKey: false, metaKey: false, shiftKey: false, ...modifiers });
const context = () => ({ preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 });
function fixture(): QueryExecutionState {
  return { editorId: "e", executionId: "one", busy: false, cancelled: false, failed: false, durationMs: 1,
    results: [{ resultIndex: 0, sql: "select * from t", type: "QUERY", columns: ["id", "value", "extra"],
      columnDetails: ["id", "value", "extra"].map(label => ({ label, name: label, typeName: "VARCHAR",
        remarks: `${label} 备注`, catalog: "db", schema: "", table: "t" })),
      rows: Array.from({ length: 80 }, (_, row) => [String(row), `value ${row}`, null]),
      updateCount: -1, truncated: false, durationMs: 1, complete: true }] };
}
function panel(execution = fixture()) {
  return mount(ResultPanel, { props: { execution, activeResultIndex: 0 },
    global: { plugins: [ElementPlus], stubs: { ResultSnapshotDialog: true } } });
}

describe("result screenshot entry points", () => {
  it("captures offscreen selected rows, preserves selection and freezes values across refresh", async () => {
    const execution = fixture();
    const wrapper = panel(execution);
    const grid = wrapper.getComponent(ResultVirtualGrid);
    grid.vm.$emit("row-pointerdown", pointer(), 0);
    grid.vm.$emit("row-pointerenter", 79);
    window.dispatchEvent(new Event("pointerup"));
    grid.vm.$emit("row-contextmenu", context(), 30);
    await flushPromises();
    const menu = wrapper.getComponent(ResultDataContextMenu);
    expect(menu.props()).toMatchObject({ mode: "rows", showSnapshot: true, canSnapshot: true });
    menu.vm.$emit("command", "snapshot");
    await flushPromises();
    const dialog = wrapper.getComponent(ResultSnapshotDialog);
    expect(dialog.props("source")).toMatchObject({ title: "db.t", selectedCellCount: 240 });
    expect(dialog.props("source")!.rows).toHaveLength(80);
    expect(dialog.props("source")!.rows[79]).toEqual(["79", "value 79", null]);
    expect(grid.props("selectedRowSources")).toHaveLength(80);
    dialog.vm.$emit("update:modelValue", false);
    await flushPromises();
    expect(grid.props("selectedRowSources")).toHaveLength(80);
    const replacement = fixture();
    replacement.results[0].rows[79][1] = "new value";
    await wrapper.setProps({ execution: replacement });
    expect(dialog.props("source")!.rows[79][1]).toBe("value 79");
  });

  it("captures sparse rectangles without unselected values and replaces a right-clicked outside target", async () => {
    const wrapper = panel();
    const grid = wrapper.getComponent(ResultVirtualGrid);
    grid.vm.$emit("cell-pointerdown", pointer(), 0, 0);
    window.dispatchEvent(new Event("pointerup"));
    grid.vm.$emit("cell-pointerdown", pointer({ ctrlKey: true }), 2, 2);
    window.dispatchEvent(new Event("pointerup"));
    const row = grid.props("rows")[2];
    grid.vm.$emit("cell-contextmenu", context(), 2, 2, row);
    await flushPromises();
    const menu = wrapper.getComponent(ResultDataContextMenu);
    expect(menu.props()).toMatchObject({ mode: "cells", canSnapshot: true });
    menu.vm.$emit("command", "snapshot");
    await flushPromises();
    const dialog = wrapper.getComponent(ResultSnapshotDialog);
    expect(dialog.props("source")!.rows).toEqual([["0", "", ""], ["", "", ""], ["", "", null]]);
    expect(dialog.props("source")!.selectedCellCount).toBe(2);
    dialog.vm.$emit("update:modelValue", false);
    grid.vm.$emit("cell-contextmenu", context(), 1, 1, grid.props("rows")[1]);
    await flushPromises();
    menu.vm.$emit("command", "snapshot");
    await flushPromises();
    expect(dialog.props("source")!.rows).toEqual([["value 1"]]);
  });

  it("captures a full rectangular range using current grid values", async () => {
    const execution = fixture();
    execution.results[0].rows[1][1] = "edited draft";
    const wrapper = panel(execution);
    const grid = wrapper.getComponent(ResultVirtualGrid);
    grid.vm.$emit("cell-pointerdown", pointer(), 0, 0);
    grid.vm.$emit("cell-pointerenter", 1, 1);
    window.dispatchEvent(new Event("pointerup"));
    grid.vm.$emit("cell-contextmenu", context(), 0, 0, grid.props("rows")[0]);
    await flushPromises();
    wrapper.getComponent(ResultDataContextMenu).vm.$emit("command", "snapshot");
    await flushPromises();
    expect(wrapper.getComponent(ResultSnapshotDialog).props("source")!.rows).toEqual([
      ["0", "value 0"], ["1", "edited draft"]
    ]);
  });

  it("keeps row filters, sorting, column visibility and reordered metadata aligned", async () => {
    const execution = fixture();
    const wrapper = panel(execution);
    const grid = wrapper.getComponent(ResultVirtualGrid);
    const header = grid.props("columns")[0].headerCellRenderer!() as VNode;
    const tools = (header.children as VNode[]).find(child => child?.props?.columnIndex === 0)!;
    tools.props!.onApply({ columnIndex: 0, operator: "lt", value: "3" });
    tools.props!.onSort();
    await flushPromises();
    const sortedHeader = grid.props("columns")[0].headerCellRenderer!() as VNode;
    (sortedHeader.children as VNode[]).find(child => child?.props?.columnIndex === 0)!.props!.onSort();
    wrapper.findComponent({ name: "ElSelect" }).vm.$emit("update:modelValue", [0, 1]);
    await flushPromises();
    const layouts = useColumnLayoutStore();
    const keys = Object.keys(layouts.layouts)[0];
    const identities = columnIdentityKeys(execution.results[0].columns, execution.results[0].columnDetails);
    const viewKey = Object.keys(layouts.views)[0];
    layouts.setSelection(viewKey, [identities[1]]);
    layouts.reorder(keys, viewKey, identities.slice(0, 2), identities[0], "before", true);
    await flushPromises();
    expect(grid.props("columns").map(column => column.sourceIndex)).toEqual([1, 0]);
    expect(grid.props("rows").map(row => row.cells[0])).toEqual(["2", "1", "0"]);
    grid.vm.$emit("row-pointerdown", pointer(), 2);
    grid.vm.$emit("row-pointerenter", 0);
    window.dispatchEvent(new Event("pointerup"));
    grid.vm.$emit("row-contextmenu", context(), 1);
    await flushPromises();
    wrapper.getComponent(ResultDataContextMenu).vm.$emit("command", "snapshot");
    await flushPromises();
    const snapshot = wrapper.getComponent(ResultSnapshotDialog).props("source")!;
    expect(snapshot.columns.map(column => [column.label, column.remarks])).toEqual([
      ["value", "value 备注"], ["id", "id 备注"]
    ]);
    expect(snapshot.rows).toEqual([["value 2", "2"], ["value 1", "1"], ["value 0", "0"]]);
  });
});
