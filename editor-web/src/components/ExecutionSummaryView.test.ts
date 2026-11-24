import { afterEach, describe, expect, it } from "vitest";
import { nextTick } from "vue";
import { enableAutoUnmount, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ExecutionSummaryView from "./ExecutionSummaryView.vue";
import type { QueryResult } from "../types";

enableAutoUnmount(afterEach);

function buildResults(count: number): QueryResult[] {
  return Array.from({ length: count }, (_, index) => ({
    resultIndex: index,
    sql: index % 250 === 0 ? `update orders set status = 'bad' where id = ${index}` : `insert into logs values (${index})`,
    sourceStartOffset: index * 40,
    sourceEndOffset: index * 40 + 30,
    type: index % 250 === 0 ? "UPDATE" : "INSERT",
    columns: [],
    rows: [],
    updateCount: index % 250 === 0 ? -1 : 1,
    truncated: false,
    durationMs: 2,
    errorMessage: index % 250 === 0 ? `ORA-00001 unique constraint at ${index}` : undefined,
    complete: true
  }));
}

describe("ExecutionSummaryView", () => {
  it("virtualizes rows, filters via props, locates SQL on click, and opens a detail dialog on double-click", async () => {
    const results = buildResults(2000);
    const wrapper = mount(ExecutionSummaryView, {
      attachTo: document.body,
      props: { executionId: "exec-bulk", results, statusFilter: "all", keyword: "" },
      global: { plugins: [ElementPlus] }
    });

    const renderedRows = wrapper.findAll(".execution-summary__row");
    expect(renderedRows.length).toBeGreaterThan(0);
    expect(renderedRows.length).toBeLessThan(60);
    expect(wrapper.find(".execution-summary__toolbar").exists()).toBe(false);
    expect(wrapper.find(".execution-summary__detail").exists()).toBe(false);

    // Filter to failed statements only
    await wrapper.setProps({ statusFilter: "failed" });
    expect(wrapper.findAll(".execution-summary__row")).toHaveLength(8);
    expect(wrapper.text()).toContain("ORA-00001 unique constraint at 0");

    // Filter by keyword
    await wrapper.setProps({ keyword: "at 500" });
    expect(wrapper.findAll(".execution-summary__row")).toHaveLength(1);
    expect(wrapper.text()).toContain("501");

    // Single click selects row and locates SQL without opening inline pane or dialog
    await wrapper.get(".execution-summary__row").trigger("click");
    await nextTick();
    expect(wrapper.emitted("select-result")).toEqual([[results[500]]]);
    expect(wrapper.find(".execution-summary__detail").exists()).toBe(false);
    expect(document.body.querySelector(".execution-summary-detail-dialog")).toBeNull();

    // Double click opens detail dialog with full metadata, error and SQL
    await wrapper.get(".execution-summary__row").trigger("dblclick");
    await nextTick();
    const dialog = document.body.querySelector(".execution-summary-detail-dialog") as HTMLElement | null;
    expect(dialog).not.toBeNull();
    expect(dialog!.textContent).toContain("第 501 条语句详情");
    expect(dialog!.textContent).toContain("ORA-00001 unique constraint at 500");
    expect(dialog!.textContent).toContain("update orders set status = 'bad' where id = 500");

    const footerButtons = Array.from(dialog!.querySelectorAll(".el-dialog__footer button")) as HTMLButtonElement[];
    expect(footerButtons.map((button) => button.textContent?.trim())).toEqual(["复制错误信息", "复制 SQL", "关闭"]);

    footerButtons[0].click();
    await nextTick();
    footerButtons[1].click();
    await nextTick();
    expect(wrapper.emitted("copy-text")).toEqual([
      [results[500].errorMessage, "已复制错误信息"],
      [results[500].sql, "已复制 SQL 语句"]
    ]);

    // Close dialog via footer button while preserving row selection
    footerButtons[2].click();
    await nextTick();
    expect(wrapper.get(".execution-summary__row").classes()).toContain("is-selected");
    expect(wrapper.findComponent({ name: "ExecutionSummaryDetailDialog" }).props("modelValue")).toBe(false);
  });
});
