import { afterEach, describe, expect, it } from "vitest";
import { enableAutoUnmount, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultPastePopover from "./ResultPastePopover.vue";
import type { PasteCell } from "../resultPaste";
enableAutoUnmount(afterEach);
const cells = (rows: number, columns: number): PasteCell[] => Array.from({ length: rows }, (_, row) =>
  Array.from({ length: columns }, (_, column) => ({ rowIndex: row, rowId: `r${row}`, columnIndex: column,
    displayRow: row, displayColumn: column, label: `字段_${column}`, typeName: "CLOB", previous: "old-value",
    value: `result_${row}_${column}`, inserted: row > 3 }))).flat();
describe("paste result preview", () => {
  it("shows only final results in the first five rows without dropping any of twelve columns", () => {
    const wrapper = mount(ResultPastePopover, { props: { position: { x: 0, y: 0 }, preview: cells(8, 12),
      sourceRows: 8, sourceColumns: 12, newRowCount: 4 }, global: { plugins: [ElementPlus], stubs: { teleport: true } } });
    expect(wrapper.findAll("tbody tr")).toHaveLength(5);
    expect(wrapper.findAll("thead th")).toHaveLength(13);
    expect(wrapper.text()).toContain("字段_11"); expect(wrapper.text()).toContain("result_4_11");
    expect(wrapper.text()).not.toContain("result_5_"); expect(wrapper.text()).not.toContain("old-value");
    expect(wrapper.text()).not.toContain("→"); expect(wrapper.text()).not.toContain("实际变化");
    expect(wrapper.text()).toContain("仅预览前 5 行，共 8 行"); expect(wrapper.text()).toContain("将新增 4 行");
  });
  it("virtualizes wide tables horizontally and exposes the last column with matching row values", async () => {
    const wrapper = mount(ResultPastePopover, { props: { position: { x: 0, y: 0 }, preview: cells(6, 100),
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
    const wrapper = mount(ResultPastePopover, { props: { position: { x: 0, y: 0 }, preview },
      global: { plugins: [ElementPlus], stubs: { teleport: true } } });
    expect(wrapper.text()).toContain("预览已省略"); expect(wrapper.text()).not.toContain("tail");
    expect(preview[0].value).toHaveLength(2004);
  });
});
