import { afterEach, describe, expect, it, vi } from "vitest";
import { nextTick } from "vue";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultPastePopover from "./ResultPastePopover.vue";
import type { PasteCell } from "../resultPaste";
enableAutoUnmount(afterEach);
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); });
const cells = (rows: number, columns: number): PasteCell[] => Array.from({ length: rows }, (_, row) =>
  Array.from({ length: columns }, (_, column) => ({ rowIndex: row, rowId: `r${row}`, columnIndex: column,
    displayRow: row, displayColumn: column, label: `字段_${column}`, typeName: "CLOB", previous: "old-value",
    value: `result_${row}_${column}`, inserted: row > 3 }))).flat();
describe("paste result preview", () => {
  it("remeasures dynamic content and visual viewport changes, then cleans up positioning", async () => {
    const viewport = Object.assign(new EventTarget(), { offsetLeft: 0, offsetTop: 0, width: 546, height: 664 });
    vi.stubGlobal("visualViewport", viewport);
    let resize: ResizeObserverCallback = () => {};
    const disconnect = vi.fn();
    vi.stubGlobal("ResizeObserver", class {
      constructor(callback: ResizeObserverCallback) { resize = callback; }
      observe = vi.fn(); disconnect = disconnect;
    });
    const frames: FrameRequestCallback[] = [];
    const request = vi.fn((callback: FrameRequestCallback) => { frames.push(callback); return 42; });
    const cancel = vi.fn();
    vi.stubGlobal("requestAnimationFrame", request); vi.stubGlobal("cancelAnimationFrame", cancel);
    const wrapper = mount(ResultPastePopover, { props: { anchor: { left: 100, top: 400, right: 200, bottom: 430 } },
      global: { plugins: [ElementPlus], stubs: { teleport: true } } });
    const host = () => wrapper.get(".result-paste-popover").element as HTMLElement;
    let height = 180;
    const bounds = HTMLElement.prototype.getBoundingClientRect;
    vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockImplementation(function (this: HTMLElement) {
      return this.classList.contains("result-paste-popover") ? { width: 522, height } as DOMRect : bounds.call(this);
    });
    async function measure() { for (const callback of frames.splice(0)) callback(0); await flushPromises(); await nextTick(); }
    await measure();
    expect(host().style.top).toBe("436px"); expect(host().style.visibility).toBe("visible");
    height = 549;
    await wrapper.setProps({ preview: cells(50, 7) }); await measure();
    expect(host().style.top).toBe("103px");
    height = 376; viewport.height = 400; viewport.dispatchEvent(new Event("resize")); await measure();
    expect(host().style.maxHeight).toBe("376px"); expect(host().style.top).toBe("12px");
    resize([], {} as ResizeObserver); wrapper.unmount();
    expect(disconnect).toHaveBeenCalled(); expect(cancel).toHaveBeenCalledWith(42);
    const count = request.mock.calls.length;
    viewport.dispatchEvent(new Event("resize")); window.dispatchEvent(new Event("resize"));
    expect(request).toHaveBeenCalledTimes(count);
  });
  it("shows only final results in the first five rows without dropping any of twelve columns", () => {
    const wrapper = mount(ResultPastePopover, { props: { anchor: { left: 0, top: 0, right: 100, bottom: 30 }, preview: cells(8, 12),
      sourceRows: 8, sourceColumns: 12, newRowCount: 4 }, global: { plugins: [ElementPlus], stubs: { teleport: true } } });
    expect(wrapper.findAll("tbody tr")).toHaveLength(5);
    expect(wrapper.findAll("thead th")).toHaveLength(13);
    expect(wrapper.text()).toContain("字段_11"); expect(wrapper.text()).toContain("result_4_11");
    expect(wrapper.text()).not.toContain("result_5_"); expect(wrapper.text()).not.toContain("old-value");
    expect(wrapper.text()).not.toContain("→"); expect(wrapper.text()).not.toContain("实际变化");
    expect(wrapper.text()).toContain("仅预览前 5 行，共 8 行"); expect(wrapper.text()).toContain("将新增 4 行");
  });
  it("virtualizes wide tables horizontally and exposes the last column with matching row values", async () => {
    const wrapper = mount(ResultPastePopover, { props: { anchor: { left: 0, top: 0, right: 100, bottom: 30 }, preview: cells(6, 100),
      sourceRows: 6, sourceColumns: 100 }, global: { plugins: [ElementPlus], stubs: { teleport: true } } });
    expect(wrapper.findAll("thead th").length).toBeLessThan(20);
    expect(wrapper.text()).not.toContain("字段_99");
    const viewport = wrapper.get(".paste-preview-scroll");
    viewport.element.scrollLeft = 56 + 98 * 180; await viewport.trigger("scroll");
    expect(wrapper.text()).toContain("字段_99"); expect(wrapper.text()).toContain("result_4_99");
    expect(wrapper.get('th[aria-colindex="101"]').text()).toContain("字段_99");
    expect(wrapper.findAll('td[aria-colindex="101"]')).toHaveLength(5);
  });
  it("summarizes long text without changing the paste data", () => {
    const preview = cells(1, 1); preview[0].value = "x".repeat(2000) + "tail";
    const wrapper = mount(ResultPastePopover, { props: { anchor: { left: 0, top: 0, right: 100, bottom: 30 }, preview },
      global: { plugins: [ElementPlus], stubs: { teleport: true } } });
    expect(wrapper.text()).toContain("预览已省略"); expect(wrapper.text()).not.toContain("tail");
    expect(preview[0].value).toHaveLength(2004);
  });
});
