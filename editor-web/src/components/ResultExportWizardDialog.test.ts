import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { enableAutoUnmount, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import { nextTick } from "vue";
import ResultExportWizardDialog, { type ExportWizardCandidate } from "./ResultExportWizardDialog.vue";

enableAutoUnmount(afterEach);

function makeCandidates(): ExportWizardCandidate[] {
  return [
    {
      key: "exec:0",
      label: "结果 1",
      executionId: "exec",
      resultIndex: 0,
      sql: "select * from SALES_ORDERS",
      rowCount: 50,
      truncated: true,
      sqlSupported: true,
      tableName: "SALES_ORDERS",
      columns: [
        { label: "ID", remarks: "" },
        { label: "STATUS", remarks: "状态 (A-草稿, C-已确认, E-已生效)" }
      ],
      rowIndices: [0, 1],
      columnIndices: [0, 1],
      columnRemarks: ["", "状态 (A-草稿, C-已确认, E-已生效)"]
    },
    {
      key: "exec:1",
      label: "结果 2",
      executionId: "exec",
      resultIndex: 1,
      sql: "select count(*) as cnt from SALES_ORDER_ITEMS",
      rowCount: 12,
      truncated: false,
      sqlSupported: false,
      columns: [{ label: "CNT", remarks: "总数" }],
      rowIndices: [0],
      columnIndices: [0],
      columnRemarks: ["总数"]
    }
  ];
}

describe("ResultExportWizardDialog", () => {
  beforeEach(() => {
    const store = new Map<string, string>();
    const storage = {
      getItem: (key: string) => store.get(key) ?? null,
      setItem: (key: string, value: string) => { store.set(key, value); },
      removeItem: (key: string) => { store.delete(key); },
      clear: () => { store.clear(); }
    };
    vi.stubGlobal("localStorage", storage);
    Object.defineProperty(window, "localStorage", { value: storage, configurable: true });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("walks through all 4 steps for multi-result Excel export and emits headerOptions", async () => {
    const wrapper = mount(ResultExportWizardDialog, {
      attachTo: document.body,
      props: {
        modelValue: true,
        entryMode: "toolbar",
        candidates: makeCandidates(),
        activeCandidateKey: "exec:0"
      },
      global: { plugins: [ElementPlus] }
    });
    await nextTick();

    expect(document.body.querySelector(".wizard-context-badge")).toBeNull();
    expect(document.body.querySelector(".stage-pill")).toBeNull();
    expect(document.body.querySelector(".wizard-output-chip")).toBeNull();

    const stepLabels = () => Array.from(document.body.querySelectorAll(".wizard-step-pill"))
      .map((el) => el.textContent?.trim() ?? "");
    expect(stepLabels()).toHaveLength(4);

    // Step 1: toggle data scope to full via the switch
    const reloadSwitch = document.body.querySelector(".wizard-inline-bar .el-switch") as HTMLElement;
    expect(reloadSwitch).not.toBeNull();
    reloadSwitch.click();
    await nextTick();

    // Advance to Step 2 (Format)
    const nextBtn = () => Array.from(document.body.querySelectorAll(".wizard-footer-right button"))
      .at(-1) as HTMLButtonElement;
    nextBtn().click();
    await nextTick();

    // Advance to Step 3 (Header) and pick two_rows
    nextBtn().click();
    await nextTick();
    const twoRowsTile = Array.from(document.body.querySelectorAll(".wizard-tile"))
      .find((el) => el.textContent?.includes("两行表头")) as HTMLButtonElement;
    twoRowsTile.click();
    await nextTick();
    expect(document.body.querySelector(".row-2")).not.toBeNull();

    // Advance to Step 4 (Long comment) and confirm export
    nextBtn().click();
    await nextTick();
    const truncateTile = Array.from(document.body.querySelectorAll(".wizard-tile"))
      .find((el) => el.textContent?.includes("定长截断")) as HTMLButtonElement;
    truncateTile.click();
    await nextTick();

    nextBtn().click();
    await nextTick();

    const confirmed = wrapper.emitted("confirm");
    expect(confirmed).toHaveLength(1);
    expect(confirmed?.[0][0]).toMatchObject({
      format: "excel",
      dataScope: "full",
      headerOptions: {
        mode: "two_rows",
        longCommentPolicy: "truncate",
        maxCommentLength: 20,
        attachExcelNote: true
      }
    });
    expect((confirmed?.[0][0] as { targets: unknown[] }).targets).toHaveLength(2);
  });

  it("always shows scope step in selection mode, toggles source SQL fly-in, and skips header/comment steps for SQL", async () => {
    const wrapper = mount(ResultExportWizardDialog, {
      attachTo: document.body,
      props: {
        modelValue: true,
        entryMode: "selection",
        candidates: [{ ...makeCandidates()[0], truncated: false }],
        activeCandidateKey: "exec:0"
      },
      global: { plugins: [ElementPlus] }
    });
    await nextTick();

    const stepPills = () => document.body.querySelectorAll(".wizard-step-pill");
    expect(stepPills()).toHaveLength(4); // scope, format, header, comment

    expect(document.body.querySelectorAll(".stage-result-stack .stage-deck-card")).toHaveLength(1);
    const sqlSlot = document.body.querySelector(".stage-sql-slot") as HTMLElement;
    expect(sqlSlot.classList.contains("is-open")).toBe(false);

    const sourceSqlSwitch = document.body.querySelector("[aria-label='附带导出原始 SQL']") as HTMLElement;
    sourceSqlSwitch.click();
    await nextTick();
    expect(document.body.querySelectorAll(".stage-result-stack .stage-deck-card")).toHaveLength(1);
    expect(sqlSlot.classList.contains("is-open")).toBe(true);
    expect(sqlSlot.querySelector(".stage-sql-snippet")?.textContent?.trim()).toBe("select * from ...");

    const nextBtn = () => Array.from(document.body.querySelectorAll(".wizard-footer-right button"))
      .at(-1) as HTMLButtonElement;
    nextBtn().click();
    await nextTick();

    const sqlTile = Array.from(document.body.querySelectorAll(".wizard-tile"))
      .find((el) => el.textContent?.includes("SQL")) as HTMLButtonElement;
    sqlTile.click();
    await nextTick();

    // When SQL is chosen, header & comment steps disappear and primary CTA becomes 立即导出
    expect(stepPills()).toHaveLength(2); // scope, format
    const submitBtn = nextBtn();
    expect(submitBtn.textContent).toContain("立即导出");
    submitBtn.click();
    await nextTick();

    const confirmed = wrapper.emitted("confirm");
    expect(confirmed?.[0][0]).toMatchObject({
      format: "sql",
      dataScope: "visible",
      includeSourceSql: true,
      headerOptions: { mode: "name" }
    });
  });

  it("supports floating Excel sheet rename panel, batch parsing, live preview sync, and validation blocking", async () => {
    const wrapper = mount(ResultExportWizardDialog, {
      attachTo: document.body,
      props: {
        modelValue: true,
        entryMode: "toolbar",
        candidates: [
          ...makeCandidates(),
          { ...makeCandidates()[1], key: "exec:2", resultIndex: 2, label: "结果 3" },
          { ...makeCandidates()[1], key: "exec:3", resultIndex: 3, label: "结果 4" }
        ],
        activeCandidateKey: "exec:0"
      },
      global: { plugins: [ElementPlus] }
    });
    await nextTick();

    // At most 3 data cards are shown, and non-primary cards omit row count
    const dataCards = Array.from(document.body.querySelectorAll(".stage-result-stack .stage-deck-card"));
    expect(dataCards).toHaveLength(3);
    expect(dataCards[1].textContent).not.toContain("12行");
    expect(dataCards[2].textContent).not.toContain("12行");

    // Enable source SQL in Step 1, then advance to Step 2 (Format)
    const sourceSqlSwitch = document.body.querySelector("[aria-label='附带导出原始 SQL']") as HTMLElement;
    sourceSqlSwitch.click();
    await nextTick();

    const nextBtn = () => Array.from(document.body.querySelectorAll(".wizard-footer-right button"))
      .at(-1) as HTMLButtonElement;
    nextBtn().click();
    await nextTick();

    // Open floating rename panel
    const renameBtn = document.body.querySelector(".stage-rename-btn") as HTMLButtonElement;
    expect(renameBtn).not.toBeNull();
    renameBtn.click();
    await nextTick();

    const textarea = document.body.querySelector(".rename-textarea textarea") as HTMLTextAreaElement;
    expect(textarea).not.toBeNull();
    textarea.value = "1. 订单主表\n2. 订单明细";
    textarea.dispatchEvent(new Event("input"));
    await nextTick();

    const parseBtn = document.body.querySelector(".rename-parse-btn") as HTMLButtonElement;
    parseBtn.click();
    await nextTick();

    // Workbook preview tabs show only data sheets (no +N, no SQL tab)
    const wbTabs = Array.from(document.body.querySelectorAll(".wb-tab")).map((el) => el.textContent?.trim());
    expect(wbTabs).toEqual(["订单主表", "订单明细", "结果 3"]);
    expect(document.body.querySelector(".wb-tab-more")).toBeNull();

    // Entering an invalid sheet name blocks advancing
    const inputs = Array.from(document.body.querySelectorAll(".rename-input input")) as HTMLInputElement[];
    inputs[0].value = "非法/名称";
    inputs[0].dispatchEvent(new Event("input"));
    await nextTick();
    expect(document.body.querySelector(".rename-item-error")?.textContent).toContain("不能包含");
    expect(nextBtn().disabled).toBe(true);

    // Fix the invalid sheet name and complete export
    inputs[0].value = "订单主表";
    inputs[0].dispatchEvent(new Event("input"));
    await nextTick();
    expect(document.body.querySelector(".rename-item-error")).toBeNull();
    expect(nextBtn().disabled).toBe(false);

    // Step 1 card title also reflects renamed sheet when going back
    const prevBtn = document.body.querySelector(".wizard-footer > button") as HTMLButtonElement;
    prevBtn.click();
    await nextTick();
    expect(document.body.querySelector(".stage-mini-card.is-primary .stage-mini-title")?.textContent?.trim())
      .toBe("订单主表");

    // Advance through steps and confirm
    nextBtn().click();
    await nextTick();
    nextBtn().click();
    await nextTick();
    nextBtn().click();
    await nextTick();
    nextBtn().click();
    await nextTick();

    const confirmed = wrapper.emitted("confirm");
    expect(confirmed).toHaveLength(1);
    expect(confirmed?.[0][0]).toMatchObject({
      format: "excel",
      includeSourceSql: true,
      targets: [
        { key: "exec:0", sheetName: "订单主表" },
        { key: "exec:1", sheetName: "订单明细" },
        { key: "exec:2" },
        { key: "exec:3" }
      ]
    });
  });
});
