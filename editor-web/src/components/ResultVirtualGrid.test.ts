import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { h, nextTick } from "vue";
import { mount } from "@vue/test-utils";
import ResultVirtualGrid from "./ResultVirtualGrid.vue";
import type { ResultVirtualColumn } from "../resultVirtualGrid";

const columns = Array.from({ length: 30 }, (_, index): ResultVirtualColumn => ({
  key: `c${index}`,
  label: `column ${index}`,
  sourceIndex: index,
  visibleIndex: index,
  width: 120,
  headerRenderer: () => h("span", `column ${index}`)
}));
const rows = Array.from({ length: 200 }, (_, row) => ({
  sourceIndex: row,
  cells: Array.from({ length: 30 }, (_, column) => `${row}:${column}`)
}));

describe("ResultVirtualGrid", () => {
  it("looks up row styles only for rendered rows and supports the legacy class map", async () => {
    const manyRows = Array.from({ length: 120000 }, (_, sourceIndex) => ({ sourceIndex, cells: [] }));
    const rowClass = vi.fn((index: number) => index === 0 ? "sparse-insert" : undefined);
    const wrapper = mount(ResultVirtualGrid, { props: { rows: manyRows, columns, headerHeight: 32,
      bufferScreens: 1, selectionMode: "cells", selectedRowSources: [], rowClass,
      rowClasses: { 1: "legacy-delete" } } });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element;
    Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 200 } });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();
    const rendered = wrapper.findAll(".result-virtual-grid__row");
    expect(rendered[0].classes()).toContain("sparse-insert");
    expect(rendered[1].classes()).toContain("legacy-delete");
    expect(rowClass.mock.calls.length).toBeLessThan(100);
    wrapper.unmount();
  });

  it("restores after measurement and publishes debounced native, programmatic and final positions with their owner", async () => {
    vi.useFakeTimers();
    const identity = { editorId: "a", executionId: "one", resultIndex: 1 };
    const wrapper = mount(ResultVirtualGrid, { props: { rows, columns, headerHeight: 32,
      bufferScreens: 1, selectionMode: "cells", selectedRowSources: [], scrollIdentity: identity,
      initialScrollPosition: { left: 1080, top: 288 } } });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element;
    expect(wrapper.emitted("scroll-position-change")).toBeUndefined();
    Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 200 } });
    await nextTick();
    expect(wrapper.vm.getScrollPosition()).toEqual({ left: 1080, top: 288 });
    expect(wrapper.emitted("scroll-position-change")?.at(-1)).toEqual([{ left: 1080, top: 288 }, identity]);
    const countAfterRestore = wrapper.emitted("scroll-position-change")!.length;
    viewport.scrollTop = 320;
    viewport.scrollLeft = 360;
    await wrapper.get(".result-virtual-grid__viewport").trigger("scroll");
    viewport.scrollTop = 640;
    viewport.scrollLeft = 720;
    await wrapper.get(".result-virtual-grid__viewport").trigger("scroll");
    expect(wrapper.emitted("scroll-position-change")).toHaveLength(countAfterRestore);
    vi.advanceTimersByTime(150);
    expect(wrapper.emitted("scroll-position-change")).toHaveLength(countAfterRestore + 1);
    expect(wrapper.emitted("scroll-position-change")?.at(-1)).toEqual([{ left: 720, top: 640 }, identity]);
    wrapper.vm.scrollToColumn(15);
    expect(wrapper.emitted("scroll-position-change")?.at(-1)).toEqual([wrapper.vm.getScrollPosition(), identity]);
    viewport.scrollTop = 960;
    await wrapper.get(".result-virtual-grid__viewport").trigger("scroll");
    const finalPosition = wrapper.vm.getScrollPosition();
    wrapper.unmount();
    expect(wrapper.emitted("scroll-position-change")?.at(-1)).toEqual([finalPosition, identity]);
  });

  it("clears jump feedback after 1.4 seconds and restarts the timer for consecutive jumps", async () => {
    vi.useFakeTimers();
    const wrapper = mount(ResultVirtualGrid, { props: { rows, columns, headerHeight: 32,
      bufferScreens: 1, selectionMode: "cells", selectedRowSources: [] } });
    try {
      const viewport = wrapper.get(".result-virtual-grid__viewport").element;
      Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 200 } });
      wrapper.vm.scrollToColumn(20);
      await vi.advanceTimersByTimeAsync(1000);
      wrapper.vm.scrollToColumn(21);
      await vi.advanceTimersByTimeAsync(1399);
      expect(wrapper.get(".result-column-jump-highlight").text()).toBe("column 21");
      await vi.advanceTimersByTimeAsync(1);
      expect(wrapper.find(".result-column-jump-highlight").exists()).toBe(false);
    } finally { wrapper.unmount(); vi.useRealTimers(); }
  });

  it("centers reordered and resized columns, preserves vertical position and can locate empty-result headers", async () => {
    const reordered = [columns[3], columns[1], ...columns.slice(4), columns[0], columns[2]]
      .map((column, visibleIndex) => ({ ...column, visibleIndex, width: visibleIndex === 1 ? 260 : 120 }));
    const wrapper = mount(ResultVirtualGrid, { props: { rows, columns: reordered, headerHeight: 32,
      bufferScreens: 1, selectionMode: "cells", selectedRowSources: [], selectedCellKeys: ["0:3"] } });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element;
    Object.defineProperties(viewport, { clientWidth: { configurable: true, value: 514 }, clientHeight: { configurable: true, value: 200 } });
    wrapper.vm.setScrollPosition({ left: 1000, top: 800 });
    wrapper.vm.scrollToColumn(3);
    await nextTick();
    expect(wrapper.vm.getScrollPosition()).toEqual({ left: 320, top: 800 });
    expect(wrapper.get(".result-column-jump-highlight").text()).toBe(reordered[3].label);
    expect(wrapper.props("selectedCellKeys")).toEqual(["0:3"]);
    await wrapper.setProps({ rows: [] });
    wrapper.vm.scrollToColumn(29);
    await nextTick();
    expect(wrapper.vm.getScrollPosition()).toEqual({ left: 3260, top: 0 });
    expect(wrapper.get(".result-column-jump-highlight").text()).toBe(reordered[29].label);
    wrapper.vm.scrollToColumn(-1);
    expect(wrapper.vm.getScrollPosition().left).toBe(3260);
    wrapper.unmount();
  });

  beforeEach(() => {
    vi.stubGlobal("ResizeObserver", class {
      observe(): void {}
      disconnect(): void {}
    });
  });

  it("bounds rendered rows and columns and keeps delegated interactions", async () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows, columns, headerHeight: 32, selectionMode: "cells",
        selectedRowSources: [], cellRange: undefined, bufferScreens: 1
      }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 514 },
      clientHeight: { configurable: true, value: 288 }
    });
    wrapper.vm.setScrollPosition({ left: 1200, top: 1600 });
    await nextTick();

    expect(wrapper.get(".result-virtual-grid__header").element.parentElement).toBe(wrapper.element);
    expect(wrapper.get(".result-virtual-grid__viewport").element.parentElement).toBe(wrapper.element);
    expect(wrapper.get(".result-virtual-grid__header-canvas").attributes("style"))
      .toContain("translate3d(-1200px, 0, 0)");
    expect(wrapper.findAll(".result-virtual-grid__row").length).toBeLessThanOrEqual(28);
    expect(wrapper.findAll(".result-virtual-grid__header-cell").length).toBeLessThanOrEqual(13);
    expect(wrapper.findAll(".result-virtual-grid__cell").length).toBeLessThan(370);

    await wrapper.get(".result-row-number-header").trigger("dblclick");
    expect(wrapper.emitted("select-all")).toHaveLength(1);

    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();
    await wrapper.setProps({ selectionMode: "columns", selectedColumnSources: [0] });
    await nextTick();
    expect(wrapper.get('[data-grid-row="0"][data-grid-column="0"]')
      .classes()).toContain("column-selected");

    const cell = wrapper.get(".result-virtual-grid__cell");
    await cell.trigger("pointerdown", { button: 0 });
    await cell.trigger("dblclick");
    await cell.trigger("contextmenu");
    expect(wrapper.emitted("cell-pointerdown")).toHaveLength(1);
    expect(wrapper.emitted("cell-dblclick")).toHaveLength(1);
    expect(wrapper.emitted("cell-contextmenu")).toHaveLength(1);
    wrapper.unmount();
  });

  it("starts body rows at zero below the detached header and reserves the row gutter", async () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows: rows.slice(0, 3), columns: columns.slice(0, 3), headerHeight: 32,
        bufferScreens: 1, selectionMode: "cells", selectedRowSources: []
      }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 320 },
      clientHeight: { configurable: true, value: 96 }
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();

    const firstRow = wrapper.get('[data-grid-source="0"]').element.parentElement as HTMLElement;
    expect(firstRow.style.top).toBe("0px");
    expect(wrapper.get(".result-virtual-grid__canvas").attributes("style"))
      .toContain("height: 96px");
    expect(wrapper.get('[data-grid-row="0"][data-grid-column="0"]').attributes("style"))
      .toContain("left: 34px");
    wrapper.unmount();
  });

  it("marks logical striped rows and comparison cells independently of virtual slots", async () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows: rows.slice(0, 8), columns: columns.slice(0, 3), headerHeight: 32,
        bufferScreens: 1, selectionMode: "cells", selectedRowSources: [], zebraStripesEnabled: true,
        comparisonCellKeys: ["1:1"]
      }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 400 },
      clientHeight: { configurable: true, value: 128 }
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();
    expect(wrapper.get('[data-grid-source="1"]').element.parentElement?.classList).toContain("result-row-striped");
    expect(wrapper.get('[data-grid-source="2"]').element.parentElement?.classList).not.toContain("result-row-striped");
    expect(wrapper.get('[data-grid-row="1"][data-grid-column="1"]').classes()).toContain("result-cell-compared");
    wrapper.unmount();
  });

  it("ignores cell and row interactions while a native scrollbar drag crosses the grid", async () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows: rows.slice(0, 20), columns: columns.slice(0, 5), headerHeight: 32,
        bufferScreens: 1, selectionMode: "cells", selectedRowSources: []
      }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 320 },
      clientHeight: { configurable: true, value: 128 },
      offsetWidth: { configurable: true, value: 328 },
      offsetHeight: { configurable: true, value: 136 },
      scrollWidth: { configurable: true, value: 634 },
      scrollHeight: { configurable: true, value: 640 }
    });
    vi.spyOn(viewport, "getBoundingClientRect").mockReturnValue({
      x: 0, y: 32, left: 0, top: 32, right: 328, bottom: 168, width: 328, height: 136,
      toJSON: () => ({})
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();

    const cells = wrapper.findAll(".result-virtual-grid__cell");
    const rowNumber = wrapper.get('[data-grid-source="0"]');
    await cells[0].trigger("pointerdown", { button: 0, clientX: 326, clientY: 64 });
    await cells[1].trigger("pointerover", { clientX: 100, clientY: 64 });
    await rowNumber.trigger("pointerover", { clientX: 10, clientY: 64 });
    expect(wrapper.classes()).toContain("is-scrollbar-dragging");
    expect(wrapper.emitted("cell-pointerdown")).toBeUndefined();
    expect(wrapper.emitted("cell-pointerenter")).toBeUndefined();
    expect(wrapper.emitted("row-pointerenter")).toBeUndefined();
    window.dispatchEvent(new PointerEvent("pointerup"));
    await nextTick();

    await cells[0].trigger("pointerdown", { button: 0, clientX: 100, clientY: 64 });
    expect(wrapper.classes()).not.toContain("is-scrollbar-dragging");
    expect(wrapper.emitted("cell-pointerdown")).toHaveLength(1);

    await cells[0].trigger("pointerdown", { button: 0, clientX: 100, clientY: 166 });
    await cells[1].trigger("pointerover", { clientX: 100, clientY: 64 });
    expect(wrapper.emitted("cell-pointerdown")).toHaveLength(1);
    expect(wrapper.emitted("cell-pointerenter")).toBeUndefined();
    window.dispatchEvent(new PointerEvent("pointercancel"));
    wrapper.unmount();
  });

  it("highlights complete selected rows and identity-based sparse cells", async () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows: rows.slice(0, 3), columns: columns.slice(0, 3), headerHeight: 32,
        bufferScreens: 1, selectionMode: "rows", selectedRowSources: [1],
        selectedCellKeys: [], hasFooter: true
      },
      slots: { footer: "<div class=\"test-footer\">sum</div>" }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 514 },
      clientHeight: { configurable: true, value: 160 }
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();
    expect(wrapper.get('[data-grid-source="1"]').element.parentElement?.classList)
      .toContain("result-row-selected");
    expect(wrapper.find(".test-footer").exists()).toBe(true);

    await wrapper.setProps({
      selectionMode: "cells", selectedRowSources: [], selectedCellKeys: ["0:0", "2:2"]
    });
    await nextTick();
    expect(wrapper.get('[data-grid-row="0"][data-grid-column="0"]').classes()).toContain("selected");
    expect(wrapper.get('[data-grid-row="2"][data-grid-column="2"]').classes()).toContain("selected");
    expect(wrapper.get('[data-grid-row="1"][data-grid-column="1"]').classes()).not.toContain("selected");
    wrapper.unmount();
  });

  it("marks the focused cell and scrolls it fully into view outside the sticky gutter", async () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows, columns, headerHeight: 32, bufferScreens: 1, selectionMode: "cells",
        selectedRowSources: [], selectedCellKeys: ["10:4"], focusedCellKey: "10:4"
      }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 274 },
      clientHeight: { configurable: true, value: 64 }
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    wrapper.vm.scrollCellIntoView(10, 4);
    await nextTick();

    expect(wrapper.vm.getScrollPosition()).toEqual({ left: 360, top: 288 });
    const focused = wrapper.get('[data-grid-row="10"][data-grid-column="4"]');
    expect(focused.classes()).toContain("selected");
    expect(focused.classes()).toContain("focused");

    wrapper.vm.scrollCellIntoView(10, 3);
    expect(wrapper.vm.getScrollPosition()).toEqual({ left: 360, top: 288 });
    wrapper.vm.scrollCellIntoView(0, 0);
    await nextTick();
    expect(wrapper.vm.getScrollPosition()).toEqual({ left: 0, top: 0 });
    wrapper.unmount();
  });

  it("edits a virtualized cell and distinguishes pending from posted values", async () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows: rows.slice(0, 2), columns: columns.slice(0, 2), headerHeight: 32,
        bufferScreens: 1, selectionMode: "cells", selectedRowSources: [],
        editingCell: { rowIndex: 0, columnIndex: 0 }, editingValue: "changed",
        cellStates: { "0:1": "pending", "1:1": "posted" }
      }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 320 },
      clientHeight: { configurable: true, value: 160 }
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();

    const input = wrapper.get('[aria-label="编辑结果值"]');
    expect((input.element as HTMLInputElement).value).toBe("changed");
    await input.setValue("next");
    await input.trigger("keydown", { key: "Enter" });
    expect(wrapper.emitted("update:editing-value")?.at(-1)).toEqual(["next"]);
    expect(wrapper.emitted("commit-edit")).toHaveLength(1);
    expect(wrapper.emitted("commit-edit")?.[0]).toEqual(["enter"]);
    expect(wrapper.get('[data-grid-row="0"][data-grid-column="1"]').classes()).toContain("result-cell-pending");
    expect(wrapper.get('[data-grid-row="1"][data-grid-column="1"]').classes()).toContain("result-cell-posted");
    wrapper.unmount();
  });

  it("keeps NULL and binary semantic classes alongside selected and focused states", async () => {
    const specialRows = [{ sourceIndex: 0, cells: [null, "0xA1B2", "normal"] }];
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows: specialRows, columns: columns.slice(0, 3), headerHeight: 32,
        bufferScreens: 1, selectionMode: "cells", selectedRowSources: [],
        selectedCellKeys: ["0:0"], focusedCellKey: "0:0"
      }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 420 },
      clientHeight: { configurable: true, value: 160 }
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();

    expect(wrapper.get('[data-grid-row="0"][data-grid-column="0"]').classes()).toEqual(
      expect.arrayContaining(["null-value", "selected", "focused"]),
    );
    expect(wrapper.get('[data-grid-row="0"][data-grid-column="1"]').classes()).toContain("binary-value");
    expect(wrapper.findAll(".result-row-number")).not.toHaveLength(0);
    wrapper.unmount();
  });

  it("keeps mixed database values compact, classed and safely truncated", async () => {
    const longJson = '{"订单序号":1,"商品名称":"适合验证长文本省略与完整内容提示的测试商品"}';
    const mixedRows = [{
      sourceIndex: 0,
      cells: ["中文内容", "12345.67", "2026-07-27 09:30:00", longJson, null, "0xA1B2C3"]
    }];
    const wrapper = mount(ResultVirtualGrid, {
      props: {
        rows: mixedRows,
        columns: columns.slice(0, 6),
        headerHeight: 32,
        bufferScreens: 1,
        selectionMode: "cells",
        selectedRowSources: []
      }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 900 },
      clientHeight: { configurable: true, value: 96 }
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();

    const cells = wrapper.findAll(".result-virtual-grid__cell");
    expect(cells.map((cell) => cell.text())).toEqual([
      "中文内容", "12345.67", "2026-07-27 09:30:00", longJson, "NULL", "0xA1B2C3"
    ]);
    expect(cells[3].attributes("title")).toBe(longJson);
    expect(cells[4].classes()).toContain("null-value");
    expect(cells[5].classes()).toContain("binary-value");
    wrapper.unmount();
  });

  it("leaves wheel input to the browser's native scrolling", () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: { rows, columns, headerHeight: 32, bufferScreens: 1,
        selectionMode: "cells", selectedRowSources: [] }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    const wheel = new WheelEvent("wheel", { deltaY: 96, deltaMode: 0, cancelable: true });
    viewport.dispatchEvent(wheel);
    expect(wheel.defaultPrevented).toBe(false);
    expect(wrapper.find(".result-virtual-grid__canvas").exists()).toBe(true);
    wrapper.unmount();
  });

  it("clamps stale scroll offsets when filtering reduces rows and columns", async () => {
    const wrapper = mount(ResultVirtualGrid, {
      props: { rows, columns, headerHeight: 32, bufferScreens: 1,
        selectionMode: "cells", selectedRowSources: [] }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 514 },
      clientHeight: { configurable: true, value: 288 }
    });
    wrapper.vm.setScrollPosition({ left: 2400, top: 4800 });
    await nextTick();

    await wrapper.setProps({ rows: rows.slice(0, 1), columns: columns.slice(0, 2) });
    await nextTick();
    await nextTick();

    expect(wrapper.vm.getScrollPosition()).toEqual({ left: 0, top: 0 });
    expect(wrapper.find(".result-virtual-grid__header").exists()).toBe(true);
    expect(wrapper.findAll(".result-virtual-grid__header-cell")).toHaveLength(2);
    expect(wrapper.findAll(".result-virtual-grid__row")).toHaveLength(1);
    wrapper.unmount();
  });

  it("immediately covers scrollbar jumps, cancels stale frames and reuses body slots", async () => {
    let frameSequence = 0;
    const frames = new Map<number, FrameRequestCallback>();
    const requestAnimationFrame = vi.fn((callback: FrameRequestCallback) => {
      const frame = ++frameSequence;
      frames.set(frame, callback);
      return frame;
    });
    const cancelAnimationFrame = vi.fn((frame: number) => frames.delete(frame));
    vi.stubGlobal("requestAnimationFrame", requestAnimationFrame);
    vi.stubGlobal("cancelAnimationFrame", cancelAnimationFrame);

    const wrapper = mount(ResultVirtualGrid, {
      props: { rows, columns, headerHeight: 32, bufferScreens: 1,
        selectionMode: "cells", selectedRowSources: [] }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 514 },
      clientHeight: { configurable: true, value: 288 }
    });
    wrapper.vm.setScrollPosition({ left: 1200, top: 1600 });
    await nextTick();
    const firstRows = wrapper.findAll(".result-virtual-grid__row").map((row) => row.element);
    const firstCells = wrapper.findAll(".result-virtual-grid__cell").map((cell) => cell.element);
    const firstHeaders = wrapper.findAll(".result-virtual-grid__header-cell").map((header) => header.element);

    viewport.scrollTop = 1760;
    viewport.dispatchEvent(new Event("scroll"));
    expect(requestAnimationFrame).toHaveBeenCalledTimes(1);

    viewport.scrollTop = 3200;
    viewport.scrollLeft = 2400;
    viewport.dispatchEvent(new Event("scroll"));
    expect(cancelAnimationFrame).toHaveBeenCalledTimes(1);
    await nextTick();

    expect(wrapper.find('[data-grid-row="100"]').exists()).toBe(true);
    expect(wrapper.find('[data-grid-column="20"]').exists()).toBe(true);
    expect(wrapper.findAll(".result-virtual-grid__row").every((row) => firstRows.includes(row.element))).toBe(true);
    expect(wrapper.findAll(".result-virtual-grid__cell").every((cell) => firstCells.includes(cell.element))).toBe(true);
    expect(wrapper.findAll(".result-virtual-grid__header-cell")
      .every((header) => firstHeaders.includes(header.element))).toBe(true);

    for (const callback of frames.values()) callback(performance.now());
    await nextTick();
    expect(wrapper.find('[data-grid-row="100"]').exists()).toBe(true);
    expect(wrapper.find('[data-grid-column="20"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it("keeps a 50 by 300 long-text grid within the adaptive cell budget", async () => {
    const mediumColumns = Array.from({ length: 300 }, (_, index): ResultVirtualColumn => ({
      key: `medium-${index}`, label: `字段 ${index}`, sourceIndex: index, visibleIndex: index,
      width: 100, headerRenderer: () => h("span", `字段 ${index}`)
    }));
    const longValue = "用于验证宽表滚动预算与长文本提示不会导致所有行列同时挂载，并保持快速拖动后的完整内容提示";
    const mediumRows = Array.from({ length: 50 }, (_, row) => ({
      sourceIndex: row,
      cells: Array.from({ length: 300 }, (_, column) => `${row}:${column}:${longValue}`)
    }));
    const wrapper = mount(ResultVirtualGrid, {
      props: { rows: mediumRows, columns: mediumColumns, headerHeight: 32, bufferScreens: 1,
        selectionMode: "cells", selectedRowSources: [] }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 1500 },
      clientHeight: { configurable: true, value: 640 }
    });
    wrapper.vm.setScrollPosition({ left: 10_000, top: 480 });
    await nextTick();

    const renderedCells = wrapper.findAll(".result-virtual-grid__cell");
    expect(renderedCells.length).toBeGreaterThan(0);
    expect(renderedCells.length).toBeLessThanOrEqual(800);
    expect(renderedCells.some((cell) => cell.attributes("title")?.includes(longValue))).toBe(true);
    wrapper.unmount();
  });

  it("renders real values immediately for repeated 1000-column jumps", async () => {
    vi.useFakeTimers();
    let frameSequence = 0;
    const frames = new Map<number, FrameRequestCallback>();
    vi.stubGlobal("requestAnimationFrame", vi.fn((callback: FrameRequestCallback) => {
      const frame = ++frameSequence;
      frames.set(frame, callback);
      return frame;
    }));
    vi.stubGlobal("cancelAnimationFrame", vi.fn((frame: number) => frames.delete(frame)));
    const wideColumns = Array.from({ length: 1000 }, (_, index): ResultVirtualColumn => ({
      key: `wide-${index}`, label: `字段 ${index}`, sourceIndex: index, visibleIndex: index,
      width: 120, headerRenderer: () => h("span", `字段 ${index}`)
    }));
    const wideRows = Array.from({ length: 50 }, (_, row) => ({
      sourceIndex: row,
      cells: Array.from({ length: 1000 }, (_, column) => `R${row}C${column}`)
    }));
    const wrapper = mount(ResultVirtualGrid, {
      props: { rows: wideRows, columns: wideColumns, headerHeight: 32, bufferScreens: 1,
        selectionMode: "cells", selectedRowSources: [],
        editingCell: { rowIndex: 0, columnIndex: 0 }, editingValue: "editing" }
    });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, {
      clientWidth: { configurable: true, value: 1200 },
      clientHeight: { configurable: true, value: 320 }
    });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();
    expect(wrapper.findAll(".result-virtual-grid__cell").length).toBeLessThanOrEqual(800);

    viewport.scrollLeft = 118_800;
    viewport.dispatchEvent(new Event("scroll"));
    await nextTick();

    expect(wrapper.classes()).not.toContain("is-seeking");
    expect(wrapper.find(".result-virtual-grid__seek-status").exists()).toBe(false);
    expect(wrapper.findAll(".result-virtual-grid__cell").length).toBeLessThanOrEqual(800);
    expect(wrapper.findAll(".result-virtual-grid__cell").every((cell) => cell.text().startsWith("R"))).toBe(true);
    expect(wrapper.findAll(".result-virtual-grid__header-cell").some((header) => header.text().includes("字段 99")))
      .toBe(true);
    expect(wrapper.emitted("commit-edit")).toHaveLength(1);
    expect(wrapper.emitted("commit-edit")?.[0]).toEqual(["viewport"]);

    viewport.scrollLeft = 60_000;
    viewport.dispatchEvent(new Event("scroll"));
    viewport.scrollLeft = 118_800;
    viewport.dispatchEvent(new Event("scroll"));
    expect(frames.size).toBe(0);
    for (const callback of frames.values()) callback(performance.now());
    frames.clear();
    await nextTick();
    expect(wrapper.findAll('[data-grid-column="999"]').length).toBeGreaterThan(0);

    vi.advanceTimersByTime(80);
    await nextTick();
    expect(wrapper.classes()).not.toContain("is-seeking");
    expect(wrapper.find(".result-virtual-grid__seek-status").exists()).toBe(false);
    expect(wrapper.findAll(".result-virtual-grid__cell").some((cell) => cell.text().includes("C999"))).toBe(true);
    expect(wrapper.emitted("commit-edit")).toHaveLength(1);
    wrapper.unmount();
    vi.useRealTimers();
  });

  it("bounds long text DOM without changing values delivered to editing and detail actions", async () => {
    const value = 'x'.repeat(100_000) + 'TAIL';
    const source = [{ sourceIndex: 0, cells: [value] }];
    const wrapper = mount(ResultVirtualGrid, { props: { rows: source, columns: columns.slice(0, 1),
      headerHeight: 32, bufferScreens: 1, selectionMode: 'cells', selectedRowSources: [] } });
    const viewport = wrapper.get('.result-virtual-grid__viewport').element;
    Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 288 } });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 }); await nextTick();
    const cell = wrapper.get('[role="cell"]');
    expect(cell.text()).toHaveLength(513);
    expect(cell.attributes('title')).toHaveLength(2049);
    await cell.trigger('dblclick');
    expect((wrapper.emitted('cell-dblclick')![0][2] as typeof source[0]).cells[0]).toBe(value);
    await wrapper.setProps({ editingCell: { rowIndex: 0, columnIndex: 0 }, editingValue: value });
    expect(wrapper.get('input').element.value).toBe(value);
    wrapper.unmount();
  });

  it("uses bounded work for editing and vertical jumps over a large lazy result", async () => {
    vi.useFakeTimers();
    let reads = 0;
    const source = new Proxy([] as typeof rows, { get(target, key, receiver) {
      if (key === 'length') return 120000;
      if (typeof key === 'string' && /^\d+$/.test(key)) { reads++; return { sourceIndex: Number(key), cells: ['row ' + key] }; }
      return Reflect.get(target, key, receiver);
    } });
    const wrapper = mount(ResultVirtualGrid, { props: { rows: source, columns: columns.slice(0, 1),
      headerHeight: 32, bufferScreens: 1, selectionMode: 'cells', selectedRowSources: [],
      editingCell: { rowIndex: 119999, columnIndex: 0 }, editingValue: 'draft' } });
    const viewport = wrapper.get('.result-virtual-grid__viewport').element as HTMLElement;
    Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 288 } });
    wrapper.vm.setScrollPosition({ left: 0, top: 119990 * 32 }); await nextTick();
    expect(wrapper.emitted('commit-edit')).toBeUndefined();
    reads = 0;
    viewport.scrollTop = 50000 * 32;
    viewport.dispatchEvent(new Event('scroll')); await nextTick();
    expect(wrapper.classes()).not.toContain('is-seeking');
    expect(wrapper.find('[data-grid-row="50000"]').exists()).toBe(true);
    expect(wrapper.emitted('commit-edit')).toEqual([['viewport']]);
    expect(reads).toBeLessThan(200);
    vi.advanceTimersByTime(80); await nextTick();
    expect(wrapper.classes()).not.toContain('is-seeking');
    expect(wrapper.text()).toContain('row 50000');
    expect(reads).toBeLessThan(400);
    wrapper.unmount();
  });

  it("does not reread cell values or rerender the body while scrolling inside the buffered window", async () => {
    let reads = 0;
    const trackedRows = rows.map(row => ({ ...row, cells: new Proxy(row.cells, {
      get(target, key, receiver) { if (typeof key === 'string' && /^\d+$/.test(key)) reads++; return Reflect.get(target, key, receiver); }
    }) }));
    const rowClass = vi.fn(() => '');
    const wrapper = mount(ResultVirtualGrid, { props: { rows: trackedRows, columns, headerHeight: 32,
      bufferScreens: 1, selectionMode: 'cells', selectedRowSources: [], rowClass } });
    const viewport = wrapper.get('.result-virtual-grid__viewport').element as HTMLElement;
    Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 288 } });
    wrapper.vm.setScrollPosition({ left: 1200, top: 1600 }); await nextTick();
    reads = 0; rowClass.mockClear();
    for (let i = 1; i <= 10; i++) {
      viewport.scrollLeft = 1200 + i;
      viewport.dispatchEvent(new Event('scroll')); await nextTick();
    }
    expect(reads).toBe(0);
    expect(rowClass).not.toHaveBeenCalled();
    expect(wrapper.get('.result-virtual-grid__header-canvas').attributes('style')).toContain('-1210px');
    await wrapper.setProps({ focusedCellKey: '50:10' });
    expect(reads).toBe(0);
    expect(wrapper.find('.result-cell.focused').exists()).toBe(true);
    wrapper.unmount();
  });

  it("suspends hover during wheel scrolling without letting passive pointerover cancel it, and resumes on click", async () => {
    vi.useFakeTimers();
    const wrapper = mount(ResultVirtualGrid, { props: { rows, columns, headerHeight: 32,
      bufferScreens: 1, selectionMode: "cells", selectedRowSources: [] } });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 288 } });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();

    const cell = wrapper.get('[data-grid-row="1"][data-grid-column="1"]').element as HTMLElement;
    const originalElementFromPoint = Object.getOwnPropertyDescriptor(document, "elementFromPoint");
    const elementFromPoint = vi.fn(() => cell);
    Object.defineProperty(document, "elementFromPoint", { configurable: true, value: elementFromPoint });
    try {
      viewport.dispatchEvent(new WheelEvent("wheel", { deltaY: 120, buttons: 0 }));
      expect(wrapper.element.classList.contains("is-wheel-scrolling")).toBe(true);

      // Passive pointerover/pointermove during wheel scrolling must not cancel wheel mode or force hit-testing.
      await wrapper.get(".result-virtual-grid__viewport").trigger("pointerover", { buttons: 0, clientX: 80, clientY: 60 });
      await wrapper.get(".result-virtual-grid__viewport").trigger("pointermove", { buttons: 0, clientX: 81, clientY: 60 });
      expect(wrapper.element.classList.contains("is-wheel-scrolling")).toBe(true);
      expect(elementFromPoint).not.toHaveBeenCalled();
      expect(wrapper.emitted("cell-pointerenter")).toBeUndefined();

      // Clicking during cooldown immediately ends wheel mode and resolves the real cell under the pointer.
      await wrapper.get(".result-virtual-grid__viewport").trigger("pointerdown", { button: 0, buttons: 1, clientX: 80, clientY: 60 });
      expect(wrapper.element.classList.contains("is-wheel-scrolling")).toBe(false);
      expect(elementFromPoint).toHaveBeenCalledWith(80, 60);
      expect(wrapper.emitted("cell-pointerdown")?.[0]?.slice(1)).toEqual([1, 1]);

      // Idle wheel scrolling clears automatically after the 160ms cooldown.
      viewport.dispatchEvent(new WheelEvent("wheel", { deltaY: 120, buttons: 0 }));
      expect(wrapper.element.classList.contains("is-wheel-scrolling")).toBe(true);
      vi.advanceTimersByTime(159);
      expect(wrapper.element.classList.contains("is-wheel-scrolling")).toBe(true);
      vi.advanceTimersByTime(1);
      expect(wrapper.element.classList.contains("is-wheel-scrolling")).toBe(false);
    } finally {
      if (originalElementFromPoint) Object.defineProperty(document, "elementFromPoint", originalElementFromPoint);
      else Reflect.deleteProperty(document, "elementFromPoint");
      wrapper.unmount();
    }
  });

  it("uses a thin buffer during jumps, restores the full buffer after settling and keeps DOM slot order stable", async () => {
    vi.useFakeTimers();
    const wrapper = mount(ResultVirtualGrid, { props: { rows, columns, headerHeight: 32,
      bufferScreens: 1, selectionMode: "cells", selectedRowSources: [] } });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 288 } });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();
    const settledRowCount = wrapper.findAll(".result-virtual-grid__row").length;

    // Jump past the rendered window: active scroll shrinks to a thin 0.25-screen margin.
    viewport.scrollTop = 3200;
    viewport.dispatchEvent(new Event("scroll"));
    await nextTick();
    const activeJumpRowCount = wrapper.findAll(".result-virtual-grid__row").length;
    expect(activeJumpRowCount).toBeLessThan(settledRowCount);
    expect(wrapper.find('[data-grid-row="100"]').exists()).toBe(true);

    // After 140ms of idle, the full buffer window restores.
    vi.advanceTimersByTime(140);
    await nextTick();
    const restoredRows = wrapper.findAll(".result-virtual-grid__row").map(node => node.element);
    expect(restoredRows.length).toBeGreaterThan(activeJumpRowCount);

    // Incremental scroll recycles slots in place without moving existing DOM nodes.
    viewport.scrollTop = 3200 + 32 * 5;
    viewport.dispatchEvent(new Event("scroll"));
    vi.advanceTimersByTime(20);
    await nextTick();
    const nextRows = wrapper.findAll(".result-virtual-grid__row").map(node => node.element);
    expect(nextRows.slice(0, restoredRows.length)).toEqual(restoredRows.slice(0, nextRows.length));
    wrapper.unmount();
  });

  it("refreshes memoized rows when states, classes, inline editing or column widths change", async () => {
    const resizedColumns = columns.slice(0, 4).map(column => ({ ...column }));
    let highlightSource = -1;
    const wrapper = mount(ResultVirtualGrid, { props: { rows: rows.slice(0, 6), columns: resizedColumns,
      headerHeight: 32, bufferScreens: 1, selectionMode: "cells", selectedRowSources: [],
      rowClass: (source: number) => source === highlightSource ? "result-row-inserted" : undefined } });
    const viewport = wrapper.get(".result-virtual-grid__viewport").element as HTMLElement;
    Object.defineProperties(viewport, { clientWidth: { value: 514 }, clientHeight: { value: 288 } });
    wrapper.vm.setScrollPosition({ left: 0, top: 0 });
    await nextTick();

    await wrapper.setProps({ cellStates: { "1:2": "error" }, selectedCellKeys: ["1:2"], focusedCellKey: "1:2" });
    const targetCell = wrapper.get('[data-grid-row="1"][data-grid-column="2"]');
    expect(targetCell.classes()).toEqual(expect.arrayContaining(["result-cell-error", "selected", "focused"]));

    highlightSource = 2;
    await wrapper.setProps({ rowClasses: { 2: "result-row-inserted" } });
    expect(wrapper.get('[data-grid-source="2"]').element.parentElement?.classList).toContain("result-row-inserted");

    await wrapper.setProps({ editingCell: { rowIndex: 1, columnIndex: 1 }, editingValue: "abc" });
    expect(wrapper.get('input[aria-label="编辑结果值"]').element.getAttribute("value") ?? (wrapper.get('input[aria-label="编辑结果值"]').element as HTMLInputElement).value).toBe("abc");

    const widerColumns = resizedColumns.map((column, index) => index === 0 ? { ...column, width: 200 } : column);
    await wrapper.setProps({ columns: widerColumns });
    expect(wrapper.get('[data-grid-row="0"][data-grid-column="0"]').attributes("style")).toContain("width: 194px");
    wrapper.unmount();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });
});
