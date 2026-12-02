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

  it("skips scope step in selection mode and skips header/comment steps when SQL is chosen", async () => {
    const wrapper = mount(ResultExportWizardDialog, {
      attachTo: document.body,
      props: {
        modelValue: true,
        entryMode: "selection",
        candidates: [makeCandidates()[0]],
        activeCandidateKey: "exec:0"
      },
      global: { plugins: [ElementPlus] }
    });
    await nextTick();

    const stepPills = () => document.body.querySelectorAll(".wizard-step-pill");
    expect(stepPills()).toHaveLength(3); // format, header, comment

    const sqlTile = Array.from(document.body.querySelectorAll(".wizard-tile"))
      .find((el) => el.textContent?.includes("SQL")) as HTMLButtonElement;
    sqlTile.click();
    await nextTick();

    // When SQL is chosen, header & comment steps disappear and primary CTA becomes 立即导出
    expect(stepPills()).toHaveLength(1);
    const submitBtn = Array.from(document.body.querySelectorAll(".wizard-footer-right button"))
      .at(-1) as HTMLButtonElement;
    expect(submitBtn.textContent).toContain("立即导出");
    submitBtn.click();
    await nextTick();

    const confirmed = wrapper.emitted("confirm");
    expect(confirmed?.[0][0]).toMatchObject({
      format: "sql",
      dataScope: "visible",
      headerOptions: { mode: "name" }
    });
  });
});
