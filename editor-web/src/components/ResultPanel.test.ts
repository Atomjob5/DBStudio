import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { computed, defineComponent, nextTick } from "vue";
import { createPinia, setActivePinia } from "pinia";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus, { ElOption, ElSelect } from "element-plus";
import ResultPanel from "./ResultPanel.vue";
import ExecutionSummaryToolbar from "./ExecutionSummaryToolbar.vue";
import { useAppStore } from "../stores/app";
import { useQueryStore } from "../stores/query";
import { useResultEditStore } from "../stores/resultEdits";
import { useSettingsStore } from "../stores/settings";
import { cloneColorSchemes } from "../appearance";
import { rpc } from "../bridge/rpc";
import type { Column } from "element-plus";
import type { VNode } from "vue";

const clipboardWrite = vi.hoisted(() => vi.fn((_text: string) => Promise.resolve()));
enableAutoUnmount(afterEach);
vi.mock("../clipboard", () => ({ writeClipboardText: clipboardWrite,
  writeGridClipboard: async (text: string) => { await clipboardWrite(text); return true; },
  readClipboardContent: vi.fn() }));

describe("ResultPanel streaming rendering", () => {
  beforeEach(() => { setActivePinia(createPinia()); clipboardWrite.mockClear(); });

  it("recognizes five consecutive clicks on the same result arrow within 500 ms of each other", async () => {
    const queries = useQueryStore();
    queries.start("editor", "query");
    for (let i = 0; i < 2; i++) {
      queries.addResult("editor", { resultIndex: i, sql: "select " + i, type: "QUERY", columns: ["id"],
        rows: [[String(i)]], updateCount: -1, truncated: false, durationMs: 1, complete: true });
    }
    const wrapper = mount(ResultPanel, { attachTo: document.body,
      props: { executions: queries.executionList("editor"), activeResultIndex: "query" },
      global: { plugins: [ElementPlus] } });
    const arrow = document.createElement("span");
    arrow.className = "el-tabs__nav-next is-disabled";
    const prev = document.createElement("span");
    prev.className = "el-tabs__nav-prev is-disabled";
    const animate = vi.fn(() => ({ cancel: vi.fn() }));
    for (const button of [prev, arrow]) {
      const icon = document.createElement("i");
      icon.className = "el-icon";
      Object.defineProperty(icon, "animate", { value: animate });
      button.append(icon);
      wrapper.get(".result-tabs").element.append(button);
    }
    let now = 0;
    const clock = vi.spyOn(performance, "now").mockImplementation(() => now);
    const click = (count: number, gap = 500, button = arrow) => {
      for (let i = 0; i < count; i++) { now += gap; button.click(); }
    };
    const jumps = () => wrapper.emitted("result-tab-click") ?? [];
    try {
      click(4);
      click(1, 501);
      click(3);
      expect(jumps()).toHaveLength(0);
      click(1);
      expect(jumps()).toEqual([["query:1"]]);
      await wrapper.setProps({ activeResultIndex: "query:1" });
      click(4);
      document.body.click();
      click(4);
      expect(jumps()).toHaveLength(1);
      const settings = useSettingsStore();
      settings.initialize({ "result.jumpToLastOnFiveClicks": "false" }, []);
      click(5);
      click(5, 500, prev);
      settings.initialize({}, []);
      click(4);
      expect(jumps()).toHaveLength(1);
      click(1);
      expect(jumps()).toHaveLength(2);
      click(4);
      await wrapper.setProps({ executions: queries.executionList("editor").map(item => ({ ...item, editorId: "other" })) });
      click(1);
      expect(jumps()).toHaveLength(2);
      click(4, 500, prev);
      expect(animate).toHaveBeenCalledTimes(2);
      click(1, 500, prev);
      expect(jumps().at(-1)).toEqual(["query"]);
      expect(animate).toHaveBeenCalledTimes(3);
    } finally {
      clock.mockRestore();
      wrapper.unmount();
    }
  });

  it("derives sparse row styles from edits and preserves them across append, deletion and undo", async () => {
    const queries = useQueryStore(); const edits = useResultEditStore();
    queries.start("e", "x");
    queries.addResult("e", { resultIndex: 0, sql: "select id from t", type: "QUERY", columns: ["id"],
      rows: Array.from({ length: 120000 }, (_, i) => [String(i)]),
      rowIds: Array.from({ length: 120000 }, (_, i) => `r${i}`),
      complete: true, updateCount: -1, truncated: true, durationMs: 1 });
    edits.addInsert("e", "x", 0, "r0", 0, [0]);
    edits.session("e", "x", 0)!.inserts[0].status = "applied";
    edits.markDelete("e", "x", 0, "r1", 1, ["1"]);
    const deletionLookups = vi.spyOn(edits, "isDeleted");
    const Harness = defineComponent({ components: { ResultPanel },
      setup: () => ({ execution: computed(() => queries.executions.e) }),
      template: '<ResultPanel :execution="execution" :active-result-index="0" />' });
    const wrapper = mount(Harness, { global: { plugins: [ElementPlus] } });
    const styles = () => wrapper.getComponent({ name: "ResultVirtualGrid" }).props("rowClass") as (index: number) => string | undefined;
    expect(styles()(0)).toBe("result-row-inserted-applied");
    expect(styles()(1)).toBe("result-row-deleted");
    expect(styles()(2)).toBeUndefined();
    expect(deletionLookups.mock.calls.length).toBeLessThan(100);
    edits.markDelete("e", "x", 0, "r0", 0, ["0"]); await nextTick();
    expect(styles()(0)).toBe("result-row-deleted");
    edits.undo("e", "x", 0); await nextTick();
    expect(styles()(0)).toBe("result-row-inserted-applied");
    deletionLookups.mockClear();
    queries.appendRows("e", 0, [["120000"]], "x", ["r120000"]); await nextTick();
    expect(styles()(0)).toBe("result-row-inserted-applied");
    expect(deletionLookups.mock.calls.length).toBeLessThan(100);
    wrapper.unmount(); deletionLookups.mockRestore();
  });

  it("appends a distinct plan tab, hides data actions, and switches back to retained data", async () => {
    const queries = useQueryStore();
    queries.start("e", "data");
    queries.addResult("e", { resultIndex: 0, sql: "select 1", type: "QUERY", columns: ["id"], rows: [["1"]],
      updateCount: -1, truncated: false, durationMs: 1, complete: true });
    queries.complete("e", { busy: false });
    queries.start("e", "plan", "append", "execution-plan");
    const wrapper = mount(ResultPanel, { props: { executions: queries.executionList("e"), activeResultIndex: "plan" },
      global: { plugins: [ElementPlus] } });
    expect(wrapper.text()).toContain("执行计划 2");
    expect(wrapper.find('[aria-label="结果操作"]').exists()).toBe(false);
    queries.addResult("e", { resultIndex: 0, sql: "select 1", type: "QUERY", displayType: "execution-plan",
      columns: [], rows: [], updateCount: -1, truncated: false, durationMs: 1, complete: true,
      plan: { sql: "select 1", providerId: "mysql", rawText: "original", warning: "", nodes: [] } }, "plan");
    queries.complete("e", { busy: false });
    await wrapper.setProps({ executions: queries.executionList("e") });
    expect(wrapper.get("pre").text()).toBe("original");
    await wrapper.setProps({ activeResultIndex: "data" });
    expect(wrapper.find('[aria-label="结果操作"]').exists()).toBe(true);
    expect(wrapper.get(".plan-view").attributes("style")).toContain("display: none");
    queries.start("e", "replacement");
    expect(queries.executionList("e")).toHaveLength(1);
    wrapper.unmount();
  });

  it("keeps plan controls hidden while the plan result is still loading", async () => {
    const queries = useQueryStore();
    queries.start("e", "plan", "append", "execution-plan");
    queries.addResult("e", {
      resultIndex: 0, sql: "select 1", type: "QUERY", displayType: "execution-plan",
      columns: [], rows: [], updateCount: -1, truncated: false, durationMs: 0, complete: false,
      plan: { sql: "select 1", providerId: "mysql", rawText: "original", warning: "", nodes: [] }
    }, "plan");
    const wrapper = mount(ResultPanel, { props: { executions: queries.executionList("e"), activeResultIndex: "plan" },
      global: { plugins: [ElementPlus] } });
    expect(wrapper.find('[aria-label="执行计划操作"]').exists()).toBe(false);

    queries.complete("e", { busy: false }, "plan");
    await wrapper.setProps({ executions: queries.executionList("e") });
    expect(wrapper.find('[aria-label="执行计划操作"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it.each(["cancelled", "failed"] as const)("keeps an empty %s plan tab visible and closable", (status) => {
    const queries = useQueryStore();
    queries.start("e", "plan", "append", "execution-plan");
    queries.complete("e", { [status]: true }, "plan");
    const wrapper = mount(ResultPanel, { props: { executions: queries.executionList("e"), activeResultIndex: "plan" },
      global: { plugins: [ElementPlus] } });
    expect(wrapper.text()).toContain(`执行计划 1 · ${status === "cancelled" ? "已取消" : "失败"}`);
    const tab = wrapper.get('.result-tabs [role="tab"]');
    expect(tab.classes()).toContain("is-closable");
    expect(tab.find(".is-icon-close").exists()).toBe(true);
    expect(wrapper.find('[aria-label="结果操作"]').exists()).toBe(false);
  });

  it("renders metadata, batches and completion after immutable store updates", async () => {
    const queries = useQueryStore();
    const Harness = defineComponent({
      components: { ResultPanel },
      setup() { return { execution: computed(() => queries.executions["editor-1"]) }; },
      template: '<ResultPanel :execution="execution" :active-result-index="0" />'
    });
    const wrapper = mount(Harness, { global: { plugins: [ElementPlus] } });
    expect(wrapper.text()).toContain("执行查询后在这里查看结果");

    queries.start("editor-1", "execution-1");
    queries.addResult("editor-1", {
      resultIndex: 0, sql: "select 1", type: "QUERY", columns: ["value"], rows: [],
      updateCount: -1, truncated: false, durationMs: 0, complete: false
    });
    await nextTick();
    expect(wrapper.text()).toContain("结果 1");
    expect(wrapper.text()).toContain("正在执行");

    queries.appendRows("editor-1", 0, [["1"], ["2"]]);
    queries.completeResult("editor-1", 0, { durationMs: 7, truncated: false });
    queries.complete("editor-1", { durationMs: 8, failed: false, cancelled: false });
    await nextTick();
    expect(wrapper.text()).toContain("2 行 · 7 ms");
    expect(wrapper.text()).not.toContain("执行查询后在这里查看结果");
  });

  it("shows the SQL animation until the first result metadata arrives", async () => {
    const app = useAppStore();
    const previousExecution = {
      executionId: "execution-previous", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 8,
      results: [{ resultIndex: 0, sql: "select 1", type: "QUERY", columns: ["value"], rows: [["1"]],
        updateCount: -1, truncated: false, durationMs: 7, complete: true }]
    };
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: previousExecution, executing: true },
      global: { plugins: [ElementPlus] }
    });

    const loading = wrapper.get(".result-loading");
    expect(loading.attributes("role")).toBe("status");
    expect(loading.attributes("aria-live")).toBe("polite");
    expect(loading.text()).toContain("正在执行 SQL");
    expect(loading.get("img").attributes()).toMatchObject({
      src: "/assets/branding/dbstudio-sql-loading-v4.webp",
      alt: "",
      "aria-hidden": "true"
    });
    app.setThemePreference("dark");
    await nextTick();
    expect(loading.get("img").attributes("src"))
      .toBe("/assets/branding/dbstudio-sql-loading-v4-dark.webp");
    app.setThemePreference("light");
    await nextTick();
    expect(loading.get("img").attributes("src"))
      .toBe("/assets/branding/dbstudio-sql-loading-v4.webp");
    expect(wrapper.findComponent({ name: "ResultVirtualGrid" }).exists()).toBe(false);
    expect(wrapper.text()).not.toContain("执行查询后在这里查看结果");

    await wrapper.setProps({
      execution: {
        executionId: "execution-new", editorId: "editor-1", busy: true, cancelled: false,
        failed: false, durationMs: 0, results: []
      }
    });
    expect(wrapper.find(".result-loading").exists()).toBe(true);

    await wrapper.setProps({
      execution: {
        executionId: "execution-new", editorId: "editor-1", busy: true, cancelled: false,
        failed: false, durationMs: 0,
        results: [{ resultIndex: 0, sql: "select 2", type: "QUERY", columns: ["value"], rows: [],
          updateCount: -1, truncated: false, durationMs: 0, complete: false }]
      }
    });
    expect(wrapper.find(".result-loading").exists()).toBe(false);
    expect(wrapper.text()).toContain("结果 1");
    expect(wrapper.text()).toContain("正在执行");
    expect(wrapper.findComponent({ name: "ResultVirtualGrid" }).exists()).toBe(true);

    await wrapper.setProps({
      executing: false,
      execution: {
        executionId: "execution-new", editorId: "editor-1", busy: false, cancelled: true,
        failed: false, durationMs: 1, results: []
      }
    });
    expect(wrapper.find(".result-loading").exists()).toBe(false);
    expect(wrapper.text()).toContain("执行查询后在这里查看结果");
  });

  it("renders the configured Wave Physics result loader", async () => {
    const settings = useSettingsStore();
    const schemes = cloneColorSchemes(settings.colorSchemes);
    schemes.light.result.loadingAnimation = "wave-physics";
    settings.setColorSchemes(schemes);
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, executing: true },
      global: { plugins: [ElementPlus] },
    });
    expect(wrapper.findComponent({ name: "WavePhysicsLoader" }).exists()).toBe(true);
    expect(wrapper.find(".result-loading__image").exists()).toBe(false);
    wrapper.unmount();
  });

  it("renders SQL Timeline stages and shows the result without a success overlay", async () => {
    const settings = useSettingsStore();
    const schemes = cloneColorSchemes(settings.colorSchemes);
    schemes.light.result.loadingAnimation = "sql-timeline";
    settings.setColorSchemes(schemes);
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, executing: true, executionTimelineStage: "thinking", executionStartedAt: 1_000 },
      global: { plugins: [ElementPlus] },
    });

    expect(wrapper.findComponent({ name: "SqlExecutionTimelineLoader" }).exists()).toBe(true);
    expect(wrapper.findAll(".sql-execution-timeline__step")).toHaveLength(1);
    expect(wrapper.text()).toContain("Thinking");

    await wrapper.setProps({ executionTimelineStage: "planning" });
    expect(wrapper.findAll(".sql-execution-timeline__step")).toHaveLength(2);
    await wrapper.setProps({ executionTimelineStage: "preparing-result" });
    expect(wrapper.text()).toContain("Preparing Result");

    await wrapper.setProps({
      executionTimelineStage: "success",
      execution: {
        executionId: "execution-timeline", editorId: "editor-timeline", busy: true,
        cancelled: false, failed: false, durationMs: 12,
        results: [{ resultIndex: 0, sql: "select 1", type: "QUERY", columns: ["value"], rows: [["1"]],
          updateCount: -1, truncated: false, durationMs: 11, complete: false }]
      }
    });
    expect(wrapper.findComponent({ name: "ResultVirtualGrid" }).exists()).toBe(true);
    expect(wrapper.find(".sql-timeline-success").exists()).toBe(false);
    expect(wrapper.find(".sql-timeline-success-announcement").exists()).toBe(true);
    expect(wrapper.find(".sql-timeline-success-announcement").text()).toContain("Success: result set received");
    expect(wrapper.find(".result-loading").exists()).toBe(false);
    wrapper.unmount();
  });

  it("emits an explicit intent when a result tab is clicked", async () => {
    const execution = {
      executionId: "execution-tab-click", editorId: "editor-tab-click", busy: false,
      cancelled: false, failed: false, durationMs: 2,
      results: [
        { resultIndex: 0, sql: "select 1", type: "QUERY", columns: ["value"], rows: [["1"]],
          updateCount: -1, truncated: false, durationMs: 1, complete: true },
        { resultIndex: 1, sql: "select 2", type: "QUERY", columns: ["value"], rows: [["2"]],
          updateCount: -1, truncated: false, durationMs: 1, complete: true },
      ]
    };
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: "execution-tab-click", execution },
      global: { plugins: [ElementPlus] }
    });

    await wrapper.findAll(".result-tabs .el-tabs__item")[1].trigger("click");
    expect(wrapper.emitted("result-tab-click")).toEqual([["execution-tab-click:1"]]);
  });

  it("uses the unified virtual grid by default without losing data", async () => {
    const settings = useSettingsStore();
    const execution = {
      executionId: "execution-scroll", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 8,
      results: [{ resultIndex: 0, sql: "select id, name", type: "QUERY", columns: ["id", "name"],
        rows: [["1", "Apple"], ["2", "Banana"]], updateCount: -1, truncated: false, durationMs: 7, complete: true }]
    };
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution }, global: { plugins: [ElementPlus] }
    });
    expect(wrapper.findComponent({ name: "ResultVirtualGrid" }).exists()).toBe(true);

    const grid = wrapper.findComponent({ name: "ResultVirtualGrid" });
    expect(grid.exists()).toBe(true);
    expect(grid.props("rows")).toHaveLength(2);
    expect(grid.props("bufferScreens")).toBe(1);

    settings.scrollOptimizationBufferScreens = 1.5;
    await nextTick();
    expect(grid.props("bufferScreens")).toBe(1.5);

    expect(wrapper.text()).toContain("2 行 · 7 ms");
    wrapper.unmount();
  });

  it("edits a source cell in the unified virtual grid and records a pending change", async () => {
    const execution = {
      executionId: "execution-edit", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 8,
      results: [{
        resultIndex: 0, sql: "select id, name from sample for update", type: "QUERY",
        columns: ["id", "name"], rows: [["1", "before"]], rowIds: ["row-1"],
        columnDetails: [
          { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample",
            typeName: "BIGINT", jdbcType: -5 },
          { label: "name", name: "name", remarks: "", catalog: "db", schema: "", table: "sample",
            typeName: "VARCHAR", jdbcType: 12 }
        ],
        mutationTarget: {
          qualifiedName: "`db`.`sample`", editableForUpdate: true, mode: "editable" as const,
          updateSupported: true, insertSupported: true, deleteSupported: true, lockMode: "WAIT",
          columns: [
            { resultIndex: 0, name: "id", quotedName: "`id`", jdbcType: -5 },
            { resultIndex: 1, name: "name", quotedName: "`name`", jdbcType: 12 }
          ],
          uniqueKeys: [{ name: "PRIMARY", primary: true, resultColumnIndices: [0] }]
        },
        updateCount: -1, truncated: false, durationMs: 7, complete: true
      }]
    };
    const edits = useResultEditStore();
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution, showResultEditActions: true,
        canToggleResultEdit: true, canApplyResultChanges: true },
      global: { plugins: [ElementPlus] }
    });
    const editTooltip = wrapper.findAllComponents({ name: "IconTooltip" })
      .find((tooltip) => tooltip.props("content") === "当前结果不可编辑");
    expect(editTooltip).toBeDefined();
    expect(editTooltip!.props()).toMatchObject({ showAfter: 1000, hideAfter: 0, enterable: false });
    expect(wrapper.get('[aria-label="切换结果编辑模式"]').attributes("aria-pressed")).toBe("false");
    expect(wrapper.find('[aria-label="结果编辑操作"]').exists()).toBe(false);
    expect(wrapper.find('[aria-label="应用更改"]').exists()).toBe(false);
    expect(wrapper.findComponent({ name: "ResultDataContextMenu" }).props("showClone")).toBe(false);

    edits.setUnlocked("editor-1", "execution-edit", 0, true);
    await nextTick();
    expect(wrapper.get('[aria-label="切换结果编辑模式"]').attributes("aria-pressed")).toBe("true");
    expect(wrapper.findAll(".result-edit-operation button").map((button) => button.attributes("aria-label")))
      .toEqual(["应用更改", "撤销结果草稿", "新增行", "删除行", "变更清单"]);
    expect(wrapper.findComponent({ name: "ResultDataContextMenu" }).props("showClone")).toBe(true);
    expect(wrapper.find('[aria-label="结果变更数量"]').exists()).toBe(false);
    expect(wrapper.text()).not.toContain("空字符串按 NULL");

    const table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = table.props("columns") as Column[];
    const row = (table.props("rows") as Array<{ sourceIndex: number; cells: string[] }>)[0];
    const valueCell = columns[1].cellRenderer?.({ rowData: row, rowIndex: 0 } as never) as VNode;

    valueCell.props?.onDblclick();
    await nextTick();
    const editor = (wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Column[])[1]
      .cellRenderer?.({ rowData: row, rowIndex: 0 } as never) as VNode;
    expect(editor.type).toBe("input");
    editor.props?.onInput({ target: { value: "after" } });
    editor.props?.onBlur();
    await nextTick();

    expect(edits.session("editor-1", "execution-edit", 0)?.cells[0]).toMatchObject({
      rowIndex: 0, columnIndex: 1, originalValue: "before", draftValue: "after"
    });
    const pending = (wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Column[])[1]
      .cellRenderer?.({ rowData: row, rowIndex: 0 } as never) as VNode;
    expect(pending.props?.class).toContain("result-cell-pending");
    expect(wrapper.get('[aria-label="应用更改"]').classes()).toContain("el-button--success");
    expect(wrapper.find('[aria-label="确认结果修改"]').exists()).toBe(false);
  });

  it("returns focus after Enter so arrows can move and Enter can edit the next cell", async () => {
    const execution = {
      executionId: "execution-edit-keyboard", editorId: "editor-keyboard", busy: false,
      cancelled: false, failed: false, durationMs: 8,
      results: [{
        resultIndex: 0, sql: "select id, name from sample for update", type: "QUERY",
        columns: ["id", "name"], rows: [["1", "before"], ["2", "second"]],
        rowIds: ["row-1", "row-2"],
        columnDetails: [
          { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample",
            typeName: "BIGINT", jdbcType: -5 },
          { label: "name", name: "name", remarks: "", catalog: "db", schema: "", table: "sample",
            typeName: "VARCHAR", jdbcType: 12 }
        ],
        mutationTarget: {
          qualifiedName: "`db`.`sample`", editableForUpdate: true, mode: "editable" as const,
          updateSupported: true, insertSupported: true, deleteSupported: true, lockMode: "WAIT",
          columns: [
            { resultIndex: 0, name: "id", quotedName: "`id`", jdbcType: -5 },
            { resultIndex: 1, name: "name", quotedName: "`name`", jdbcType: 12 }
          ],
          uniqueKeys: [{ name: "PRIMARY", primary: true, resultColumnIndices: [0] }]
        },
        updateCount: -1, truncated: false, durationMs: 7, complete: true
      }]
    };
    const edits = useResultEditStore();
    const wrapper = mount(ResultPanel, {
      attachTo: document.body,
      props: { activeResultIndex: 0, execution }, global: { plugins: [ElementPlus] }
    });
    edits.setUnlocked("editor-keyboard", "execution-edit-keyboard", 0, true);
    await nextTick();

    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const cell = (rowIndex: number, columnIndex: number) => {
      const columns = table().props("columns") as Column[];
      const rows = table().props("rows") as Array<{ sourceIndex: number; cells: string[] }>;
      return columns[columnIndex]
        .cellRenderer?.({ rowData: rows[rowIndex], rowIndex } as never) as VNode;
    };
    const host = wrapper.get(".table-host");
    cell(0, 0).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    });
    window.dispatchEvent(new Event("pointerup"));
    cell(0, 0).props?.onDblclick();
    await nextTick();

    const editor = cell(0, 0);
    expect(editor.type).toBe("input");
    editor.props?.onInput({ target: { value: "10" } });
    editor.props?.onKeydown({ key: "Enter", preventDefault: vi.fn() });
    await nextTick();
    expect(document.activeElement).toBe(host.element);

    await host.trigger("keydown", { key: "ArrowRight" });
    await nextTick();
    expect(String(cell(0, 1).props?.class)).toContain("focused");
    expect(String(cell(0, 1).props?.class)).toContain("selected");

    await host.trigger("keydown", { key: "Enter" });
    await nextTick();
    expect(cell(0, 1).type).toBe("input");
    const outside = document.createElement("button");
    document.body.appendChild(outside);
    outside.focus();
    await nextTick();
    expect(document.activeElement).toBe(outside);
    outside.remove();
    wrapper.unmount();
  });

  it("keeps the Enter, arrow and Enter editing flow in the optimized grid", async () => {
    const execution = {
      executionId: "execution-edit-virtual-keyboard", editorId: "editor-virtual-keyboard",
      busy: false, cancelled: false, failed: false, durationMs: 8,
      results: [{
        resultIndex: 0, sql: "select id, name from sample for update", type: "QUERY",
        columns: ["id", "name"], rows: [["1", "before"], ["2", "second"]],
        rowIds: ["row-1", "row-2"],
        columnDetails: [
          { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample",
            typeName: "BIGINT", jdbcType: -5 },
          { label: "name", name: "name", remarks: "", catalog: "db", schema: "", table: "sample",
            typeName: "VARCHAR", jdbcType: 12 }
        ],
        mutationTarget: {
          qualifiedName: "`db`.`sample`", editableForUpdate: true, mode: "editable" as const,
          updateSupported: true, insertSupported: true, deleteSupported: true, lockMode: "WAIT",
          columns: [
            { resultIndex: 0, name: "id", quotedName: "`id`", jdbcType: -5 },
            { resultIndex: 1, name: "name", quotedName: "`name`", jdbcType: 12 }
          ],
          uniqueKeys: [{ name: "PRIMARY", primary: true, resultColumnIndices: [0] }]
        },
        updateCount: -1, truncated: false, durationMs: 7, complete: true
      }]
    };
    const edits = useResultEditStore();
    const wrapper = mount(ResultPanel, {
      attachTo: document.body,
      props: { activeResultIndex: 0, execution }, global: { plugins: [ElementPlus] }
    });
    edits.setUnlocked("editor-virtual-keyboard", "execution-edit-virtual-keyboard", 0, true);
    await nextTick();

    const grid = wrapper.findComponent({ name: "ResultVirtualGrid" });
    const row = { sourceIndex: 0, cells: ["1", "before"] };
    grid.vm.$emit("cell-pointerdown", {
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    }, 0, 0);
    window.dispatchEvent(new Event("pointerup"));
    grid.vm.$emit("cell-dblclick", 0, 0, row);
    await nextTick();
    expect(grid.props("editingCell")).toEqual(expect.objectContaining({ rowIndex: 0, columnIndex: 0 }));

    grid.vm.$emit("update:editing-value", "10");
    grid.vm.$emit("commit-edit", "enter");
    await nextTick();
    const host = wrapper.get(".table-host");
    expect(document.activeElement).toBe(host.element);

    await host.trigger("keydown", { key: "ArrowRight" });
    await nextTick();
    expect(grid.props("focusedCellKey")).toBe("0:1");
    await host.trigger("keydown", { key: "Enter" });
    await nextTick();
    expect(grid.props("editingCell")).toEqual(expect.objectContaining({ rowIndex: 0, columnIndex: 1 }));
    wrapper.unmount();
  });

  it("clones every selected row as an insert draft and prepares large values without copying previews", async () => {
    const queries = useQueryStore();
    const edits = useResultEditStore();
    queries.start("editor-clone", "execution-clone");
    queries.addResult("editor-clone", {
      resultIndex: 0, sql: "select id, name, payload, generated_value from sample for update", type: "QUERY",
      columns: ["id", "name", "payload", "generated_value"],
      rows: [["1", "before", "0x0102", "computed-1"], ["2", "second", "0x0304", "computed-2"]],
      rowIds: ["row-1", "row-2"],
      columnDetails: [
        { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample",
          typeName: "BIGINT", jdbcType: -5 },
        { label: "name", name: "name", remarks: "", catalog: "db", schema: "", table: "sample",
          typeName: "VARCHAR", jdbcType: 12 },
        { label: "payload", name: "payload", remarks: "", catalog: "db", schema: "", table: "sample",
          typeName: "BLOB", jdbcType: 2004 },
        { label: "generated_value", name: "generated_value", remarks: "", catalog: "db", schema: "",
          table: "sample", typeName: "VARCHAR", jdbcType: 12 }
      ],
      mutationTarget: {
        qualifiedName: "`db`.`sample`", editableForUpdate: true, mode: "editable",
        updateSupported: true, insertSupported: true, deleteSupported: true,
        columns: [
          { resultIndex: 0, name: "id", quotedName: "`id`", jdbcType: -5,
            typeFamily: "number", editable: true },
          { resultIndex: 1, name: "name", quotedName: "`name`", jdbcType: 12,
            typeFamily: "text", editable: true },
          { resultIndex: 2, name: "payload", quotedName: "`payload`", jdbcType: 2004,
            typeFamily: "blob", editable: true },
          { resultIndex: 3, name: "generated_value", quotedName: "`generated_value`", jdbcType: 12,
            typeFamily: "text", editable: false, generated: true }
        ],
        uniqueKeys: [{ name: "PRIMARY", primary: true, resultColumnIndices: [0] }]
      },
      updateCount: -1, truncated: false, durationMs: 3, complete: true
    });
    queries.complete("editor-clone", { durationMs: 4, failed: false, cancelled: false });
    edits.setUnlocked("editor-clone", "execution-clone", 0, true);
    edits.stage("editor-clone", "execution-clone", 0, 0, 1, "before", "draft-name", "row-1");
    queries.updateCells("editor-clone", 0, [{ rowIndex: 0, columnIndex: 1, value: "draft-name" }]);
    edits.stageMutation("editor-clone", "execution-clone", 0, 1, 2, "0x0304",
      { kind: "largeValueToken", value: "source-draft-token" }, "row-2");
    const cloneSpy = vi.spyOn(rpc, "cloneResultLargeValues").mockImplementation(async (_editorId, _executionId,
      _resultIndex, sources) => ({ values: sources.map((source, index) => ({
        cloneId: source.cloneId, columnIndex: source.columnIndex, token: `cloned-token-${index}`,
        size: 4, typeFamily: "blob"
      })) }));
    const Harness = defineComponent({
      components: { ResultPanel },
      setup() { return { execution: computed(() => queries.executions["editor-clone"]) }; },
      template: '<ResultPanel :execution="execution" :active-result-index="0" show-result-edit-actions />'
    });
    const wrapper = mount(Harness, { global: { plugins: [ElementPlus] } });
    await nextTick();
    const panel = wrapper.findComponent(ResultPanel);
    const table = panel.findComponent({ name: "ResultVirtualGrid" });
    const columns = table.props("columns") as Column[];
    const rows = table.props("rows") as Array<{ sourceIndex: number; cells: string[] }>;
    table.vm.$emit("row-pointerdown", { button: 0, preventDefault: vi.fn(), stopPropagation: vi.fn(),
      ctrlKey: false, metaKey: false, shiftKey: false }, rows[0].sourceIndex);
    table.vm.$emit("row-pointerenter", rows[1].sourceIndex);
    window.dispatchEvent(new Event("pointerup"));
    table.vm.$emit("row-contextmenu", { preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 }, rows[1].sourceIndex);
    await nextTick();
    const menu = panel.findComponent({ name: "ResultDataContextMenu" });
    expect(menu.props()).toMatchObject({ mode: "rows", showClone: true, canClone: true, cloneBusy: false });

    menu.vm.$emit("command", "clone");
    await flushPromises();
    await nextTick();

    expect(cloneSpy).toHaveBeenCalledOnce();
    expect(cloneSpy.mock.calls[0][3].map((item) => item.source)).toEqual([
      { kind: "row", rowId: "row-1" },
      { kind: "draft", token: "source-draft-token" }
    ]);
    const result = queries.executions["editor-clone"].results[0];
    expect(result.rows.slice(2)).toEqual([
      ["1", "draft-name", "0x0102", null],
      ["2", "second", "0x0304", null]
    ]);
    const inserts = edits.session("editor-clone", "execution-clone", 0)?.inserts ?? [];
    expect(inserts).toHaveLength(2);
    expect(inserts.map((insert) => insert.origin)).toEqual(["clone", "clone"]);
    expect(inserts[0].values).toEqual([
      { columnIndex: 0, value: { kind: "text", value: "1" } },
      { columnIndex: 1, value: { kind: "text", value: "draft-name" } },
      { columnIndex: 2, value: { kind: "largeValueToken", value: "cloned-token-0" } }
    ]);
    expect(inserts[1].values[2]).toEqual(
      { columnIndex: 2, value: { kind: "largeValueToken", value: "cloned-token-1" } });
    expect((panel.findComponent({ name: "ResultVirtualGrid" }).props("rows") as Array<unknown>)).toHaveLength(4);
    cloneSpy.mockRestore();
    wrapper.unmount();
  });

  it("removes the local data toolbar and synchronizes the active result", async () => {
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-1", editorId: "editor-1", busy: false, cancelled: false, failed: false, durationMs: 8,
        results: [
          { resultIndex: 0, sql: "select 1", type: "QUERY", columns: ["id"], rows: [["1"]],
            updateCount: -1, truncated: true, durationMs: 7, complete: true },
          { resultIndex: 1, sql: "select 2", type: "QUERY", columns: ["id"], rows: [["2"]],
            updateCount: -1, truncated: false, durationMs: 8, complete: true }
        ]
      } },
      global: { plugins: [ElementPlus] }
    });
    expect(wrapper.find(".result-data-toolbar").exists()).toBe(false);
    await wrapper.findAll(".el-tabs__item")[1].trigger("click");
    expect(wrapper.emitted("update:active-result-index")?.[0]).toEqual([1]);
  });

  it("labels historical results and disables server export", async () => {
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "historical", editorId: "editor-1", busy: false, cancelled: false, failed: false,
        durationMs: 8, historical: true,
        results: [{ resultIndex: 0, sql: "select 1", type: "QUERY", columns: ["id"], rows: [["1"]],
          updateCount: -1, truncated: true, durationMs: 7, complete: true }]
      } }, global: { plugins: [ElementPlus] }
    });
    expect(wrapper.text()).toContain("断线前快照");
    expect(wrapper.findAllComponents({ name: "ElDropdown" }).at(-1)?.props("disabled")).toBe(true);
  });

  it("filters options by metadata and only renders selected columns in source order", async () => {
    const longRemarks = "订单金额字段的超长中文注释 Long field remark that must stay inside the selector dropdown";
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-filter", editorId: "editor-1", busy: false, cancelled: false, failed: false, durationMs: 8,
        results: [{ resultIndex: 0, sql: "select * from sample", type: "QUERY",
          columns: ["id", "customer_name", "amount"],
          columnDetails: [
            { label: "id", name: "id", remarks: "订单编号", catalog: "db", schema: "", table: "sample", typeName: "BIGINT" },
            { label: "customer_name", name: "customer_name", remarks: "客户名称", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR" },
            { label: "amount", name: "amount", remarks: longRemarks, catalog: "db", schema: "", table: "sample", typeName: "DECIMAL" }
          ],
          rows: [["1", "Apple", "12.30"]], updateCount: -1, truncated: false, durationMs: 7, complete: true }]
      } },
      global: { plugins: [ElementPlus] }
    });
    const select = wrapper.findComponent({ name: "ElSelect" });
    const table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    expect(select.props("fitInputWidth")).toBe(true);
    expect((table.props("columns") as Array<{ label: string }>).map((column) => column.label))
      .toEqual(["id", "customer_name", "amount"]);

    (select.props("filterMethod") as (query: string) => void)("订单 金额");
    await nextTick();
    const option = wrapper.findComponent({ name: "ElOption" });
    expect(wrapper.findAllComponents({ name: "ElOption" }).map((item) => item.props("label"))).toEqual(["amount"]);
    const optionContent = option.vm.$slots.default?.()[0] as VNode;
    const optionLabels = optionContent.children as VNode[];
    expect(optionLabels[0].props?.title).toBe("amount");
    expect(optionLabels[1].props?.title).toBe(longRemarks);

    select.vm.$emit("update:modelValue", [2, 0]);
    await nextTick();
    expect((table.props("columns") as Array<{ label: string }>).map((column) => column.label)).toEqual(["id", "amount"]);
    select.vm.$emit("update:modelValue", []);
    await nextTick();
    expect((table.props("columns") as Array<{ label: string }>).map((column) => column.label))
      .toEqual(["id", "customer_name", "amount"]);
  });

  it("views one selected record vertically with every source column and disables for cross-row selections", async () => {
    const result = {
      resultIndex: 0, sql: "select id, name, note from sample", type: "QUERY",
      columns: ["id", "name", "note"],
      columnDetails: [
        { label: "id", name: "id", remarks: "编号", catalog: "db", schema: "", table: "sample", typeName: "NUMBER" },
        { label: "name", name: "name", remarks: "名称", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR2" },
        { label: "note", name: "note", remarks: "备注", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR2" }
      ],
      rows: [["1", "Apple", null], ["2", "Banana", "yellow"]],
      updateCount: -1, truncated: false, durationMs: 7, complete: true
    };
    const execution = {
      executionId: "execution-single-record", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 8, results: [result]
    };
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution }, global: { plugins: [ElementPlus] }
    });
    const button = () => wrapper.get("button.single-record-button");
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table().props("columns") as Column[];
    const rows = () => table().props("rows") as Array<{ sourceIndex: number; cells: Array<string | null> }>;
    const cell = (row: number, column: number) =>
      columns()[column].cellRenderer?.({ rowData: rows()[row], rowIndex: row } as never) as VNode;

    expect(button().attributes("disabled")).toBeDefined();
    expect(button().attributes("aria-label")).toBe("单个记录查看");
    expect(button().text()).toBe("");
    expect(button().find("svg").exists()).toBe(true);
    expect(button().get("svg").attributes("data-icon")).toBe("single-record");
    const select = wrapper.findComponent({ name: "ElSelect" });
    select.vm.$emit("update:modelValue", [1]);
    await nextTick();
    cell(0, 0).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    });
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    expect(button().attributes("disabled")).toBeUndefined();

    await button().trigger("click");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).exists()).toBe(true);
    expect(button().get("svg").attributes("data-icon")).toBe("result-table");
    const singleRecord = wrapper.findComponent({ name: "ResultSingleRecordView" });
    expect(singleRecord.exists()).toBe(true);
    expect(singleRecord.props("columns").map((column: { label: string }) => column.label))
      .toEqual(["name"]);
    expect(singleRecord.props("row")).toEqual({ sourceIndex: 0, cells: ["1", "Apple", null] });
    expect(button().attributes("aria-pressed")).toBe("true");
    expect(button().attributes("aria-label")).toBe("返回结果表格");
    await wrapper.get('button[aria-label="复制单记录选区"]').trigger("click");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith("Apple");
    await singleRecord.find(".result-single-record-view").trigger("keydown", { ctrlKey: true, key: "c" });
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith("Apple");
    await singleRecord.find(".result-single-record-view").trigger("keydown", { metaKey: true, key: "c" });
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith("Apple");
    await wrapper.get(".table-host").trigger("keydown", { metaKey: true, key: "c" });
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith("Apple");
    const previousRecord = () => wrapper.get('button[aria-label="上一条记录"]');
    const nextRecord = () => wrapper.get('button[aria-label="下一条记录"]');
    expect(previousRecord().attributes("disabled")).toBeDefined();
    expect(nextRecord().attributes("disabled")).toBeUndefined();
    await nextRecord().trigger("click");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).props("row"))
      .toEqual({ sourceIndex: 1, cells: ["2", "Banana", "yellow"] });
    expect(previousRecord().attributes("disabled")).toBeUndefined();
    expect(nextRecord().attributes("disabled")).toBeDefined();
    await previousRecord().trigger("click");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).props("row"))
      .toEqual({ sourceIndex: 0, cells: ["1", "Apple", null] });

    await wrapper.setProps({ execution: {
      ...execution,
      results: [{ ...result, columnDetails: [
        result.columnDetails[0],
        { ...result.columnDetails[1], remarks: "商品名称" },
        result.columnDetails[2]
      ] }]
    } });
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).props("columns")[0])
      .toMatchObject({ remarks: "商品名称" });

    await button().trigger("click");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).exists()).toBe(false);
    expect(button().attributes("disabled")).toBeUndefined();

    cell(1, 0).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: true, metaKey: false, shiftKey: false
    });
    await nextTick();
    expect(button().attributes("disabled")).toBeDefined();

    table().vm.$emit("row-pointerdown", {
      button: 0, preventDefault: vi.fn(), stopPropagation: vi.fn(),
      ctrlKey: false, metaKey: false, shiftKey: false
    }, rows()[1].sourceIndex);
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    expect(button().attributes("disabled")).toBeUndefined();
    await button().trigger("click");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).props("row"))
      .toEqual({ sourceIndex: 1, cells: ["2", "Banana", "yellow"] });

    await wrapper.setProps({ execution: {
      ...execution, executionId: "execution-single-record-next"
    } });
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).exists()).toBe(false);
    expect(button().attributes("disabled")).toBeDefined();
  });

  it("enables single-record view for an optimized-grid cell selection", async () => {
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-single-record-virtual", editorId: "editor-1", busy: false,
        cancelled: false, failed: false, durationMs: 8,
        results: [{ resultIndex: 0, sql: "select id", type: "QUERY", columns: ["id"],
          rows: [["1"]], updateCount: -1, truncated: false, durationMs: 7, complete: true }]
      } },
      global: { plugins: [ElementPlus] }
    });
    const button = () => wrapper.get("button.single-record-button");
    expect(button().attributes("disabled")).toBeDefined();

    wrapper.findComponent({ name: "ResultVirtualGrid" }).vm.$emit("cell-pointerdown",
      { button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false }, 0, 0);
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    expect(button().attributes("disabled")).toBeUndefined();

    await button().trigger("click");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultVirtualGrid" }).exists()).toBe(true);
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).props("row"))
      .toEqual({ sourceIndex: 0, cells: ["1"] });
  });

  it("compares visible records from the focused cell and exposes persistent option updates", async () => {
    const settings = useSettingsStore();
    settings.setShortcut("result.toggleRecordComparison", "F11");
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-record-compare", editorId: "editor-1", busy: false,
        cancelled: false, failed: false, durationMs: 8,
        results: [{ resultIndex: 0, sql: "select name, state", type: "QUERY", columns: ["name", "state"],
          rows: [["Alpha", null], ["alpha", null], ["Beta", "ready"]],
          updateCount: -1, truncated: false, durationMs: 7, complete: true }]
      } }, global: { plugins: [ElementPlus] }
    });
    const grid = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const compareButton = () => wrapper.get('button[aria-label="比较记录"]');
    const optionsButton = wrapper.get('button[aria-label="比较记录选项"]');
    expect(compareButton().attributes("disabled")).toBeDefined();
    expect(optionsButton.find(".el-icon > svg").exists()).toBe(true);
    expect(wrapper.findAllComponents({ name: "ElTooltip" })
      .some((tooltip) => String(tooltip.props("content")).includes("比较记录")
        && String(tooltip.props("content")).includes("F11"))).toBe(true);
    expect(compareButton().element.compareDocumentPosition(wrapper.get("button.single-record-button").element)
      & Node.DOCUMENT_POSITION_PRECEDING).toBeTruthy();

    grid().vm.$emit("cell-pointerdown",
      { button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false }, 0, 0);
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    expect(compareButton().attributes("disabled")).toBeUndefined();
    await compareButton().trigger("click");
    await nextTick();
    expect(grid().props("comparisonCellKeys")).toEqual(["1:0", "1:1"]);

    settings.compareHighlightMode = "different";
    settings.compareScope = "column";
    settings.compareCaseSensitive = false;
    await nextTick();
    expect(grid().props("comparisonCellKeys")).toEqual(["2:0"]);

    const options = wrapper.findAllComponents({ name: "ElDropdown" })[0];
    options.vm.$emit("command", "toggle-case-sensitive");
    options.vm.$emit("command", "scope-record");
    options.vm.$emit("command", "highlight-identical");
    expect(wrapper.emitted("update-compare-case-sensitive")?.[0]).toEqual([true]);
    expect(wrapper.emitted("update-compare-scope")?.[0]).toEqual(["record"]);
    expect(wrapper.emitted("update-compare-highlight-mode")?.[0]).toEqual(["identical"]);

    await wrapper.get("button.single-record-button").trigger("click");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSingleRecordView" }).exists()).toBe(true);
    expect(compareButton().attributes("disabled")).toBeDefined();
  });

  it("shows a bounded second header line and emits the physical column selected by a cell", async () => {
    const settings = useSettingsStore();
    const remarks = "这是一段非常长的字段备注，用于验证表头不会因为备注内容持续变宽或换行导致结果集布局变形";
    const wrapper = mount(ResultPanel, { props: { activeResultIndex: 0, execution: {
      executionId: "execution-remarks", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 4,
      results: [{ resultIndex: 0, sql: "select id from orders", type: "QUERY", columns: ["id"],
        columnDetails: [{ label: "id", name: "id", remarks, catalog: "sales", schema: "", table: "orders", typeName: "BIGINT" }],
        rows: [["1"]], updateCount: -1, truncated: false, durationMs: 3, complete: true }]
    } }, global: { plugins: [ElementPlus] } });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    expect(table().props("headerHeight")).toBe(32);
    const width = (table().props("columns") as Column[])[0].width;

    settings.showColumnRemarksInHeader = true;
    await nextTick();
    expect(table().props("headerHeight")).toBe(48);
    const column = (table().props("columns") as Column[])[0];
    expect(column.width).toBe(width);
    const header = column.headerCellRenderer?.({} as never) as VNode;
    const labels = (header.children as VNode[])[0];
    const remark = (labels.children as VNode[])[1];
    expect(remark.children).toBe(remarks);
    expect(remark.props?.title).toBe(remarks);

    const row = (table().props("rows") as Array<{ sourceIndex: number; cells: string[] }>)[0];
    const cell = column.cellRenderer?.({ rowData: row, rowIndex: 0 } as never) as VNode;
    cell.props?.onPointerdown({ button: 0, preventDefault: vi.fn() });
    expect(wrapper.emitted("selected-column")?.at(-1)?.[0]).toEqual({
      label: "id", name: "id", remarks, typeName: "BIGINT", catalog: "sales", schema: "", table: "orders"
    });
  });

  it("refreshes the header and selected column when remarks arrive asynchronously", async () => {
    const settings = useSettingsStore();
    settings.showColumnRemarksInHeader = true;
    const result = {
      resultIndex: 0, sql: "select * from CBSAC.CUSTOMERS", type: "QUERY", columns: ["ID"],
      columnDetails: [{
        label: "ID", name: "ID", remarks: "", catalog: "", schema: "", table: "", typeName: "NUMBER"
      }],
      rows: [["1"]], updateCount: -1, truncated: false, durationMs: 3, complete: true
    };
    const execution = {
      executionId: "execution-async-remarks", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 4, results: [result]
    };
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution }, global: { plugins: [ElementPlus] }
    });
    let table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    let column = (table.props("columns") as Column[])[0];
    const row = (table.props("rows") as Array<{ sourceIndex: number; cells: string[] }>)[0];
    const cell = column.cellRenderer?.({ rowData: row, rowIndex: 0 } as never) as VNode;
    cell.props?.onPointerdown({ button: 0, preventDefault: vi.fn() });
    expect(wrapper.emitted("selected-column")?.at(-1)?.[0]).toMatchObject({ remarks: "" });

    await wrapper.setProps({ execution: {
      ...execution,
      results: [{ ...result, columnDetails: [{ ...result.columnDetails[0], remarks: "客户编号" }] }]
    } });
    await nextTick();

    table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    column = (table.props("columns") as Column[])[0];
    const header = column.headerCellRenderer?.({} as never) as VNode;
    const labels = (header.children as VNode[])[0];
    expect((labels.children as VNode[])[1].children).toBe("客户编号");
    expect(wrapper.emitted("selected-column")?.at(-1)?.[0]).toMatchObject({ remarks: "客户编号" });
    header.props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    wrapper.findComponent({ name: "ResultHeaderContextMenu" }).vm
      .$emit("command", "copy-headers-with-remarks");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('ID as "客户编号"');
  });

  it("keeps selections per result, supports duplicate labels and resets for a new execution", async () => {
    const result = (resultIndex: number, rows: string[][]) => ({
      resultIndex, sql: "select a.id, b.id", type: "QUERY", columns: ["id", "id"],
      columnDetails: [
        { label: "id", name: "id", remarks: "主表编号", catalog: "db", schema: "", table: "a", typeName: "BIGINT" },
        { label: "id", name: "id", remarks: "明细编号", catalog: "db", schema: "", table: "b", typeName: "NUMBER", precision: 10 + resultIndex, scale: 2 }
      ],
      rows, updateCount: -1, truncated: true, durationMs: 7, complete: true
    });
    const execution = {
      executionId: "execution-a", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 8, results: [result(0, [["1", "11"]]), result(1, [["2", "22"]])]
    };
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution }, global: { plugins: [ElementPlus] }
    });

    let select = wrapper.findComponent({ name: "ElSelect" });
    select.vm.$emit("update:modelValue", [1]);
    await nextTick();
    let table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    expect((table.props("columns") as Array<{ label: string }>).map((column) => column.label)).toEqual(["id"]);

    const selectCell = (visibleIndex: number) => {
      const grid = wrapper.findComponent({ name: "ResultVirtualGrid" });
      const column = (grid.props("columns") as Column[])[visibleIndex];
      const cell = column.cellRenderer?.({ rowData: grid.props("rows")[0], rowIndex: 0 } as never) as VNode;
      cell.props?.onPointerdown({ button: 0, preventDefault: vi.fn() });
      window.dispatchEvent(new Event("pointerup"));
    };
    selectCell(0);
    expect(wrapper.emitted("selected-column")?.at(-1)?.[0]).toMatchObject({ remarks: "明细编号", precision: 10 });

    await wrapper.setProps({ activeResultIndex: 1 });
    select = wrapper.findComponent({ name: "ElSelect" });
    expect(select.props("modelValue")).toEqual([]);
    selectCell(1);
    expect(wrapper.emitted("selected-column")?.at(-1)?.[0]).toMatchObject({ remarks: "明细编号", precision: 11 });
    select.vm.$emit("update:modelValue", [0]);
    await wrapper.setProps({ activeResultIndex: 0 });
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([1]);

    execution.results[0] = result(0, [["1", "11"], ["3", "33"]]);
    await wrapper.setProps({ execution: { ...execution, results: [...execution.results] } });
    table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    expect(table.props("rows")).toHaveLength(2);
    expect((table.props("columns") as Array<{ label: string }>).map((column) => column.label)).toEqual(["id"]);

    await wrapper.setProps({ execution: { ...execution, executionId: "execution-b" } });
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([]);
  });

  it("persists visible fields with the editor layout scope and resets them with the layout button", async () => {
    const settings = useSettingsStore();
    settings.columnLayoutScope = "editor";
    const execution = (executionId: string) => ({
      executionId, editorId: "editor-filter-scope", busy: false, cancelled: false, failed: false,
      durationMs: 4,
      results: [{ resultIndex: 0, sql: "select id, name, status", type: "QUERY",
        sourceStartOffset: 0, sourceEndOffset: 22,
        columns: ["id", "name", "status"], rows: [["1", "A", "ok"]], updateCount: -1,
        truncated: false, durationMs: 3, complete: true }]
    });
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: execution("execution-filter-a") },
      global: { plugins: [ElementPlus] }
    });
    const select = wrapper.findComponent({ name: "ElSelect" });
    select.vm.$emit("update:modelValue", [0, 2]);
    await nextTick();
    expect(select.props("modelValue")).toEqual([0, 2]);
    expect(wrapper.find('button[aria-label="复原列布局"]').exists()).toBe(true);

    await wrapper.setProps({ execution: execution("execution-filter-b") });
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([0, 2]);
    expect((wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Array<{ label: string }>)
      .map((column) => column.label)).toEqual(["id", "status"]);

    await wrapper.find('button[aria-label="复原列布局"]').trigger("click");
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([]);
    expect(wrapper.find('button[aria-label="复原列布局"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it("keeps visible fields isolated across new result executions with different columns", async () => {
    const settings = useSettingsStore();
    settings.columnLayoutScope = "editor";
    const first = {
      executionId: "execution-visible-first", editorId: "editor-visible-isolation", busy: false,
      cancelled: false, failed: false, durationMs: 1, temporary: false,
      results: [{ resultIndex: 0, sql: "select '1' as id, 'alice' as name from dual", type: "QUERY",
        sourceStartOffset: 0, sourceEndOffset: 43, columns: ["id", "name"], rows: [["1", "alice"]],
        updateCount: -1, truncated: false, durationMs: 1, complete: true }]
    };
    const appended = {
      executionId: "execution-visible-appended", editorId: "editor-visible-isolation", busy: false,
      cancelled: false, failed: false, durationMs: 1, temporary: true,
      results: [{ resultIndex: 0, sql: "select 'beijing' as city, 'china' as county from dual", type: "QUERY",
        sourceStartOffset: 0, sourceEndOffset: 53, columns: ["city", "county"], rows: [["beijing", "china"]],
        updateCount: -1, truncated: false, durationMs: 1, complete: true }]
    };
    const sameFields = {
      executionId: "execution-visible-same-fields", editorId: "editor-visible-isolation", busy: false,
      cancelled: false, failed: false, durationMs: 1, temporary: true,
      results: [{ resultIndex: 0, sql: "select '2' as id, 'bob' as name from dual", type: "QUERY",
        sourceStartOffset: 0, sourceEndOffset: 41, columns: ["id", "name"], rows: [["2", "bob"]],
        updateCount: -1, truncated: false, durationMs: 1, complete: true }]
    };
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: first.executionId, executions: [first, appended, sameFields] },
      global: { plugins: [ElementPlus] }
    });

    let select = wrapper.findComponent({ name: "ElSelect" });
    select.vm.$emit("update:modelValue", [0]);
    await nextTick();
    expect((wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Array<{ label: string }>)
      .map((column) => column.label)).toEqual(["id"]);

    await wrapper.setProps({ activeResultIndex: appended.executionId });
    await nextTick();
    select = wrapper.findComponent({ name: "ElSelect" });
    expect(select.props("modelValue")).toEqual([]);
    select.vm.$emit("update:modelValue", [1]);
    await nextTick();
    expect((wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Array<{ label: string }>)
      .map((column) => column.label)).toEqual(["county"]);

    await wrapper.setProps({ activeResultIndex: sameFields.executionId });
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([]);
    select = wrapper.findComponent({ name: "ElSelect" });
    select.vm.$emit("update:modelValue", [1]);
    await nextTick();
    expect((wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Array<{ label: string }>)
      .map((column) => column.label)).toEqual(["name"]);

    await wrapper.setProps({ activeResultIndex: first.executionId });
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([0]);
    expect((wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Array<{ label: string }>)
      .map((column) => column.label)).toEqual(["id"]);
    wrapper.unmount();
  });

  it("inherits fields only for ordinary execution of the same statement position", async () => {
    const settings = useSettingsStore();
    settings.columnLayoutScope = "editor";
    const execution = (executionId: string, sourceStartOffset: number | undefined,
                       sql = "select id, name from sample where id = 1", temporary = false, historical = false) => ({
      executionId, editorId: "editor-visible-inheritance", busy: false, cancelled: false,
      failed: false, durationMs: 1, temporary, historical,
      results: [{ resultIndex: 0, sql, type: "QUERY",
        ...(sourceStartOffset === undefined ? {} : { sourceStartOffset, sourceEndOffset: sourceStartOffset + sql.length }),
        columns: ["id", "name"], rows: [["1", "alice"]],
        updateCount: -1, truncated: false, durationMs: 1, complete: true }]
    });
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: "execution-inherit-a", executions: [
        execution("execution-inherit-a", 0),
        execution("execution-inherit-b", 0, "select id, name from sample where id = 2"),
        execution("execution-inherit-c", 100), execution("execution-inherit-d", 0, undefined, true),
        execution("execution-inherit-e", undefined, undefined, false, true)
      ] },
      global: { plugins: [ElementPlus] }
    });

    wrapper.findComponent({ name: "ElSelect" }).vm.$emit("update:modelValue", [0]);
    await nextTick();
    await wrapper.setProps({ activeResultIndex: "execution-inherit-b" });
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([0]);

    await wrapper.setProps({ activeResultIndex: "execution-inherit-c" });
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([]);

    await wrapper.setProps({ activeResultIndex: "execution-inherit-d" });
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([]);

    await wrapper.setProps({ activeResultIndex: "execution-inherit-e" });
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([]);
    wrapper.unmount();
  });

  it("selects multiple headers, drags them as a group, resizes and restores editor layout", async () => {
    useSettingsStore().columnLayoutScope = "editor";
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-layout", editorId: "editor-1", busy: false, cancelled: false, failed: false, durationMs: 8,
        results: [{ resultIndex: 0, sql: "select id, name, amount", type: "QUERY",
          columns: ["id", "name", "amount"], rows: [["1", "Apple", "12.30"]],
          updateCount: -1, truncated: false, durationMs: 7, complete: true }]
      } }, global: { plugins: [ElementPlus] }
    });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table().props("columns") as Column[];
    const dataColumns = () => columns();
    const header = (index: number) => dataColumns()[index].headerCellRenderer?.({} as never) as VNode;

    header(0).props?.onClick({ ctrlKey: false, metaKey: false, shiftKey: false });
    header(2).props?.onClick({ ctrlKey: true, metaKey: false, shiftKey: false });
    await nextTick();
    expect(String(header(0).props?.class)).toContain("selected");
    expect(String(header(2).props?.class)).toContain("selected");

    const dataTransfer = { effectAllowed: "", dropEffect: "", setData: vi.fn(), setDragImage: vi.fn() };
    header(0).props?.onDragstart({ dataTransfer, preventDefault: vi.fn() });
    const target = header(1);
    const dragEvent = { dataTransfer, clientX: 90, preventDefault: vi.fn(),
      currentTarget: { getBoundingClientRect: () => ({ left: 0, width: 100 }) } };
    target.props?.onDragover(dragEvent);
    target.props?.onDrop(dragEvent);
    await nextTick();
    expect(dataColumns().map((column) => column.label)).toEqual(["name", "id", "amount"]);
    expect(wrapper.find('button[aria-label="复原列布局"]').exists()).toBe(true);

    const resizedHeader = header(0);
    const headerChildren = resizedHeader.children as VNode[];
    const resizeHandle = headerChildren[headerChildren.length - 1];
    resizeHandle.props?.onPointerdown({ clientX: 0, preventDefault: vi.fn(), stopPropagation: vi.fn() });
    const move = new Event("pointermove") as Event & { clientX: number };
    Object.defineProperty(move, "clientX", { value: 100 });
    window.dispatchEvent(move);
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    expect(dataColumns()[0].width).toBe(220);

    await wrapper.find('button[aria-label="复原列布局"]').trigger("click");
    await nextTick();
    expect(dataColumns().map((column) => column.label)).toEqual(["id", "name", "amount"]);
    expect(dataColumns()[1].width).toBe(120);
  });

  it("copies headers and loaded data from the context menu and moves selected columns to an edge", async () => {
    const settings = useSettingsStore();
    settings.copySeparator = "comma";
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-copy", editorId: "editor-1", busy: false, cancelled: false, failed: false, durationMs: 8,
        results: [{ resultIndex: 0, sql: "select", type: "QUERY", columns: ["id", "name", "amount"],
          columnDetails: [
            { label: "id", name: "id", remarks: "订单编号（主键）", catalog: "db", schema: "", table: "sample", typeName: "BIGINT" },
            { label: "name", name: "name", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR" },
            { label: "amount", name: "amount", remarks: '金额"含税(enum)', catalog: "db", schema: "", table: "sample", typeName: "DECIMAL" },
          ],
          rows: [["1", "Apple, Inc.", "12.30"]], updateCount: -1, truncated: false, durationMs: 7, complete: true }]
      } }, global: { plugins: [ElementPlus] }
    });
    const columns = () => wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Column[];
    const dataColumns = () => columns();
    const header = (index: number) => dataColumns()[index].headerCellRenderer?.({} as never) as VNode;

    header(0).props?.onClick({ ctrlKey: false, metaKey: false, shiftKey: false });
    header(2).props?.onClick({ ctrlKey: true, metaKey: false, shiftKey: false });
    await nextTick();
    header(0).props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    const menu = wrapper.findComponent({ name: "ResultHeaderContextMenu" });
    expect(menu.props("visible")).toBe(true);
    menu.vm.$emit("command", "copy-all");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith("id,amount\n1,12.30");

    menu.vm.$emit("command", "copy-headers-with-remarks");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('id as "订单编号",amount as "金额""含税"');

    menu.vm.$emit("command", "move-right");
    await nextTick();
    expect(dataColumns().map((column) => column.label)).toEqual(["name", "id", "amount"]);

    header(0).props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    menu.vm.$emit("command", "copy-headers");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith("name");
  });

  it("filters fields from the header menu for single and multiple selections", async () => {
    const result = {
      resultIndex: 0, sql: "select", type: "QUERY", columns: ["id", "name", "amount", "status"],
      rows: [["1", "Apple", "12.30", "open"]], updateCount: -1, truncated: false, durationMs: 7, complete: true
    };
    const wrapper = mount(ResultPanel, {
      props: {
        activeResultIndex: 0,
        execution: { executionId: "execution-field-filter", editorId: "editor-1", busy: false,
          cancelled: false, failed: false, durationMs: 8, results: [result] }
      },
      global: { plugins: [ElementPlus] }
    });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table().props("columns") as Column[];
    const header = (index: number) => columns()[index].headerCellRenderer?.({} as never) as VNode;
    const menu = () => wrapper.findComponent({ name: "ResultHeaderContextMenu" });
    const selectHeaders = (indices: number[]) => {
      indices.forEach((index, position) => header(index).props?.onClick({
        ctrlKey: position > 0, metaKey: false, shiftKey: false
      }));
    };

    selectHeaders([0, 2]);
    header(0).props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    menu().vm.$emit("command", "filter-only");
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([0, 2]);
    expect(columns().map((column) => column.label)).toEqual(["id", "amount"]);

    // Previously hidden fields stay hidden when excluding a visible field.
    header(0).props?.onClick({ ctrlKey: false, metaKey: false, shiftKey: false });
    header(0).props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    menu().vm.$emit("command", "filter-exclude");
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([2]);
    expect(columns().map((column) => column.label)).toEqual(["amount"]);

    header(0).props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    expect(menu().props("canFilterExclude")).toBe(false);
    menu().vm.$emit("command", "filter-exclude");
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([2]);
    expect(columns().map((column) => column.label)).toEqual(["amount"]);

    // With every result field selected, excluding the selection is unavailable.
    // The hidden id field is made visible again for this assertion.
    wrapper.findComponent({ name: "ElSelect" }).vm.$emit("update:modelValue", []);
    await nextTick();
    expect(columns().map((column) => column.label)).toEqual(["id", "name", "amount", "status"]);
    selectHeaders([0, 1, 2, 3]);
    header(0).props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    expect(menu().props("canFilterExclude")).toBe(false);

    // Repeated exclusions narrow the current field set, including multi-selection.
    selectHeaders([3]);
    menu().vm.$emit("command", "filter-exclude");
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([0, 1, 2]);
    expect(columns().map((column) => column.label)).toEqual(["id", "name", "amount"]);
    selectHeaders([0, 1, 2]);
    await nextTick();
    expect(menu().props("canFilterExclude")).toBe(false);
    selectHeaders([0, 1]);
    menu().vm.$emit("command", "filter-exclude");
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([2]);
    expect(columns().map((column) => column.label)).toEqual(["amount"]);

    // Keeping a subset of an existing filter does not restore other fields.
    wrapper.findComponent({ name: "ElSelect" }).vm.$emit("update:modelValue", [0, 1, 2]);
    await nextTick();
    selectHeaders([1, 2]);
    menu().vm.$emit("command", "filter-only");
    await nextTick();
    expect(wrapper.findComponent({ name: "ElSelect" }).props("modelValue")).toEqual([1, 2]);
    expect(columns().map((column) => column.label)).toEqual(["name", "amount"]);
  });

  it("copies selected virtual-grid headers with remarks and the configured separator", async () => {
    const settings = useSettingsStore();
    settings.copySeparator = "pipe";
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-virtual-copy", editorId: "editor-1", busy: false,
        cancelled: false, failed: false, durationMs: 8,
        results: [{ resultIndex: 0, sql: "select", type: "QUERY", columns: ["ID", "NAME"],
          columnDetails: [
            { label: "ID", name: "ID", remarks: "编号（主键）", catalog: "", schema: "", table: "", typeName: "NUMBER" },
            { label: "NAME", name: "NAME", remarks: "   ", catalog: "", schema: "", table: "", typeName: "VARCHAR" },
          ],
          rows: [["1", "Apple"]], updateCount: -1, truncated: false, durationMs: 7, complete: true }]
      } }, global: { plugins: [ElementPlus] }
    });
    const grid = wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = grid.props("columns") as Array<{ headerRenderer: () => VNode }>;
    const first = columns[0].headerRenderer();
    const second = columns[1].headerRenderer();
    first.props?.onClick({ ctrlKey: false, metaKey: false, shiftKey: false });
    second.props?.onClick({ ctrlKey: true, metaKey: false, shiftKey: false });
    first.props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    wrapper.findComponent({ name: "ResultHeaderContextMenu" }).vm
      .$emit("command", "copy-headers-with-remarks");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('ID as "编号"|NAME');
  });

  it("框选表头并复制当前可见整列，已选列再次拖动才重排", async () => {
    const wrapper = mount(ResultPanel, { props: { activeResultIndex: 0, execution: {
      executionId: "execution-column-select", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 4,
      results: [{ resultIndex: 0, sql: "select", type: "QUERY", columns: ["id", "name", "status"],
        rows: [["1", "A", "ok"], ["2", "B", "blocked"]], updateCount: -1, truncated: false,
        durationMs: 3, complete: true }]
    } }, global: { plugins: [ElementPlus] } });
    const table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table.props("columns") as Column[];
    const headers = () => columns().map((column) =>
      column.headerCellRenderer?.({} as never) as VNode);
    const rows = () => table.props("rows") as Array<{ sourceIndex: number; cells: string[] }>;

    headers()[0].props?.onPointerdown({ button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false,
      shiftKey: false });
    headers()[1].props?.onPointerenter();
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    expect(String(headers()[0].props?.class)).toContain("selected");
    expect(String(headers()[1].props?.class)).toContain("selected");
    expect(String(columns()[0].cellRenderer?.({ rowData: rows()[0], rowIndex: 0 } as never)?.props?.class))
      .toContain("column-selected");
    expect(String(columns()[2].cellRenderer?.({ rowData: rows()[0], rowIndex: 0 } as never)?.props?.class))
      .not.toContain("column-selected");

    const setData = vi.fn();
    await wrapper.get(".table-host").trigger("copy", { clipboardData: { setData } });
    await flushPromises();
    expect(setData).toHaveBeenCalledWith("text/plain", "1,A\n2,B");

    const dataTransfer = { effectAllowed: "", dropEffect: "", setData: vi.fn(), setDragImage: vi.fn() };
    headers()[1].props?.onClick({ ctrlKey: false, metaKey: false, shiftKey: false });
    headers()[1].props?.onPointerdown({ button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false,
      shiftKey: false });
    headers()[1].props?.onDragstart({ dataTransfer, preventDefault: vi.fn() });
    const target = headers()[2];
    const dragEvent = { dataTransfer, clientX: 90, preventDefault: vi.fn(),
      currentTarget: { getBoundingClientRect: () => ({ left: 0, width: 100 }) } };
    target.props?.onDragover(dragEvent);
    target.props?.onDrop(dragEvent);
    await nextTick();
    expect((table.props("columns") as Column[]).map((column) => column.label))
      .toEqual(["id", "status", "name"]);
    wrapper.unmount();
  });

  it("copies only a double-clicked title when enabled and keeps resize double click independent", async () => {
    const settings = useSettingsStore();
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-double", editorId: "editor-1", busy: false, cancelled: false, failed: false, durationMs: 8,
        results: [{ resultIndex: 0, sql: "select id as alias_id", type: "QUERY", columns: ["alias_id"],
          rows: [["1"]], updateCount: -1, truncated: false, durationMs: 7, complete: true }]
      } }, global: { plugins: [ElementPlus] }
    });
    const column = (wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Column[])[0];
    const header = column.headerCellRenderer?.({} as never) as VNode;
    const children = header.children as VNode[];
    children[0].props?.onDblclick({ preventDefault: vi.fn(), stopPropagation: vi.fn() });
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith("alias_id");

    const resizeHandle = children[children.length - 1];
    resizeHandle.props?.onDblclick({ preventDefault: vi.fn(), stopPropagation: vi.fn() });
    await nextTick();
    expect(clipboardWrite).toHaveBeenCalledTimes(1);

    settings.copyHeaderOnDoubleClick = false;
    const updatedHeader = (wrapper.findComponent({ name: "ResultVirtualGrid" }).props("columns") as Column[])[0]
      .headerCellRenderer?.({} as never) as VNode;
    (updatedHeader.children as VNode[])[0].props?.onDblclick({ preventDefault: vi.fn(), stopPropagation: vi.fn() });
    await flushPromises();
    expect(clipboardWrite).toHaveBeenCalledTimes(1);
  });

  it("sorts and filters loaded rows and clears state when each setting is disabled", async () => {
    const settings = useSettingsStore();
    const wrapper = mount(ResultPanel, { props: { activeResultIndex: 0, execution: {
      executionId: "execution-sort", editorId: "editor-1", busy: false, cancelled: false, failed: false, durationMs: 4,
      results: [{ resultIndex: 0, sql: "select id, name", type: "QUERY", columns: ["id", "name"],
        columnDetails: [
          { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "BIGINT", jdbcType: -5, quotedLabel: "`id`" },
          { label: "name", name: "name", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR", jdbcType: 12, quotedLabel: "`name`" }
        ], rows: [["10", "ten"], ["2", "two"], [null, "none"]], updateCount: -1, truncated: false, durationMs: 3, complete: true }]
    } }, global: { plugins: [ElementPlus] } });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const header = (table().props("columns") as Column[])[0].headerCellRenderer?.({} as never) as VNode;
    const tools = (header.children as VNode[]).find((child) => child?.props?.columnIndex === 0) as VNode;
    tools.props?.onSort(); await nextTick();
    expect((table().props("rows") as Array<{ cells: Array<string | null> }>).map((row) => row.cells[0]))
      .toEqual(["2", "10", null]);
    tools.props?.onApply({ columnIndex: 0, operator: "gt", value: "2" }); await nextTick();
    expect((table().props("rows") as Array<{ cells: Array<string | null> }>).map((row) => row.cells[0])).toEqual(["10"]);

    settings.headerSortingEnabled = false; await nextTick();
    expect((table().props("rows") as Array<{ cells: Array<string | null> }>).map((row) => row.cells[0])).toEqual(["10"]);
    settings.headerFilteringEnabled = false; await nextTick();
    expect((table().props("rows") as Array<{ cells: Array<string | null> }>).map((row) => row.cells[0]))
      .toEqual(["10", "2", null]);
  });

  it("moves an active cell with arrows and extends a keyboard range from its anchor", async () => {
    const wrapper = mount(ResultPanel, { props: { activeResultIndex: 0, execution: {
      executionId: "execution-keyboard", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 4,
      results: [{ resultIndex: 0, sql: "select id, name, amount", type: "QUERY",
        columns: ["id", "name", "amount"],
        rows: [["1", "A", "10"], ["2", "B", "20"], ["3", "C", "30"]],
        updateCount: -1, truncated: false, durationMs: 3, complete: true }]
    } }, global: { plugins: [ElementPlus] } });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table().props("columns") as Column[];
    const rows = () => table().props("rows") as Array<{ sourceIndex: number; cells: string[] }>;
    const cell = (row: number, column: number) =>
      columns()[column].cellRenderer?.({ rowData: rows()[row], rowIndex: row } as never) as VNode;
    const classes = (row: number, column: number) => String(cell(row, column).props?.class);
    const host = wrapper.get(".table-host");
    cell(1, 1).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    });
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    expect(classes(1, 1)).toContain("focused");

    await host.trigger("keydown", { key: "ArrowRight" });
    await nextTick();
    expect(classes(1, 2)).toContain("focused");
    expect(classes(1, 2)).toContain("selected");
    expect(classes(1, 1)).not.toContain("selected");

    await host.trigger("keydown", { key: "ArrowDown" });
    await host.trigger("keydown", { key: "ArrowDown" });
    await nextTick();
    expect(classes(2, 2)).toContain("focused");

    await host.trigger("keydown", { key: "ArrowLeft", shiftKey: true });
    await nextTick();
    expect(classes(2, 1)).toContain("focused");
    expect(classes(2, 1)).toContain("selected");
    expect(classes(2, 2)).toContain("selected");
    await host.trigger("keydown", { key: "ArrowRight", shiftKey: true });
    await nextTick();
    expect(classes(2, 2)).toContain("focused");
    expect(classes(2, 1)).not.toContain("selected");

    await host.trigger("keydown", { key: "ArrowLeft", shiftKey: true });
    await host.trigger("keydown", { key: "ArrowLeft", shiftKey: true });
    await nextTick();
    expect(classes(2, 0)).toContain("focused");
    expect([0, 1, 2].every((column) => classes(2, column).includes("selected"))).toBe(true);

    await host.trigger("keydown", { key: "ArrowRight", ctrlKey: true });
    await nextTick();
    expect(classes(2, 0)).toContain("focused");

    const input = document.createElement("input");
    host.element.appendChild(input);
    const inputArrow = new KeyboardEvent("keydown", { key: "ArrowLeft", bubbles: true, cancelable: true });
    input.dispatchEvent(inputArrow);
    expect(inputArrow.defaultPrevented).toBe(false);
    expect(classes(2, 0)).toContain("focused");
    input.remove();

    await host.trigger("keydown", { key: "Escape" });
    await nextTick();
    expect(classes(2, 0)).not.toContain("focused");
    expect(classes(2, 0)).not.toContain("selected");

    cell(0, 0).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    });
    window.dispatchEvent(new Event("pointerup"));
    cell(2, 2).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: true, metaKey: false, shiftKey: false
    });
    await host.trigger("keydown", { key: "ArrowLeft" });
    await nextTick();
    expect(classes(2, 1)).toContain("focused");
    expect(classes(2, 1)).toContain("selected");
    expect(classes(0, 0)).not.toContain("selected");
    expect(classes(2, 2)).not.toContain("selected");
    await host.trigger("keydown", { key: "Escape" });

    table().vm.$emit("row-pointerdown", {
      button: 0, preventDefault: vi.fn(), stopPropagation: vi.fn(),
      ctrlKey: false, metaKey: false, shiftKey: false
    }, rows()[0].sourceIndex);
    await host.trigger("keydown", { key: "ArrowDown" });
    await nextTick();
    expect(classes(1, 0)).not.toContain("focused");
    wrapper.unmount();
  });

  it("navigates in sorted, hidden and reordered visual column order while keeping source identity", async () => {
    const settings = useSettingsStore();
    settings.columnLayoutScope = "editor";
    const wrapper = mount(ResultPanel, { props: { activeResultIndex: 0, execution: {
      executionId: "execution-keyboard-order", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 4,
      results: [{ resultIndex: 0, sql: "select id, name, amount", type: "QUERY",
        columns: ["id", "name", "amount"],
        columnDetails: [
          { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "BIGINT", jdbcType: -5 },
          { label: "name", name: "name", remarks: "名称", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR", precision: 32, jdbcType: 12 },
          { label: "amount", name: "amount", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "DECIMAL", jdbcType: 3 }
        ],
        rows: [["2", "B", "20"], ["1", "A", "10"], ["3", "C", "30"]],
        updateCount: -1, truncated: false, durationMs: 3, complete: true }]
    } }, global: { plugins: [ElementPlus] } });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table().props("columns") as Column[];
    const rows = () => table().props("rows") as Array<{ sourceIndex: number; cells: string[] }>;
    const cell = (row: number, column: number) =>
      columns()[column].cellRenderer?.({ rowData: rows()[row], rowIndex: row } as never) as VNode;

    const firstHeader = columns()[0].headerCellRenderer?.({} as never) as VNode;
    const tools = (firstHeader.children as VNode[]).find((child) => child?.props?.columnIndex === 0) as VNode;
    tools.props?.onSort();
    await nextTick();
    expect(rows().map((row) => row.cells[0])).toEqual(["1", "2", "3"]);
    cell(0, 0).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    });
    window.dispatchEvent(new Event("pointerup"));
    await wrapper.get(".table-host").trigger("keydown", { key: "ArrowDown" });
    await nextTick();
    expect(String(cell(1, 0).props?.class)).toContain("focused");

    settings.headerSortingEnabled = false;
    await nextTick();
    expect(rows().map((row) => row.cells[0])).toEqual(["2", "1", "3"]);
    expect(String(cell(0, 0).props?.class)).toContain("focused");

    const select = wrapper.findComponent({ name: "ElSelect" });
    select.vm.$emit("update:modelValue", [0, 2]);
    await nextTick();
    cell(0, 0).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    });
    window.dispatchEvent(new Event("pointerup"));
    await wrapper.get(".table-host").trigger("keydown", { key: "ArrowRight" });
    await nextTick();
    expect((columns() as unknown as Array<{ label: string }>).map((column) => column.label))
      .toEqual(["id", "amount"]);
    expect(String(cell(0, 1).props?.class)).toContain("focused");

    select.vm.$emit("update:modelValue", []);
    await nextTick();
    const sourceHeader = columns()[0].headerCellRenderer?.({} as never) as VNode;
    const targetHeader = columns()[1].headerCellRenderer?.({} as never) as VNode;
    const dataTransfer = { effectAllowed: "", dropEffect: "", setData: vi.fn(), setDragImage: vi.fn() };
    sourceHeader.props?.onDragstart({ dataTransfer, preventDefault: vi.fn() });
    const dragEvent = { dataTransfer, clientX: 90, preventDefault: vi.fn(),
      currentTarget: { getBoundingClientRect: () => ({ left: 0, width: 100 }) } };
    targetHeader.props?.onDragover(dragEvent);
    targetHeader.props?.onDrop(dragEvent);
    await nextTick();
    expect((columns() as unknown as Array<{ label: string }>).map((column) => column.label))
      .toEqual(["name", "id", "amount"]);
    cell(0, 0).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    });
    expect(wrapper.emitted("selected-column")?.at(-1)?.[0]).toMatchObject({
      name: "name", remarks: "名称", typeName: "VARCHAR", precision: 32
    });
    window.dispatchEvent(new Event("pointerup"));
    await wrapper.get(".table-host").trigger("keydown", { key: "ArrowRight" });
    await nextTick();
    expect(String(cell(0, 1).props?.class)).toContain("focused");
    wrapper.unmount();
  });

  it("copies a rectangular cell selection and generates safe SQL for selected rows", async () => {
    const wrapper = mount(ResultPanel, { props: { activeResultIndex: 0, execution: {
      executionId: "execution-select", editorId: "editor-1", busy: false, cancelled: false, failed: false, durationMs: 4,
      results: [{ resultIndex: 0, sql: "select id, name from sample", type: "QUERY", columns: ["id", "name"],
        columnDetails: [
          { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "BIGINT", jdbcType: -5, quotedLabel: "`id`" },
          { label: "name", name: "name", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR", jdbcType: 12, quotedLabel: "`name`" }
        ], mutationTarget: { qualifiedName: "`db`.`sample`", columns: [
          { resultIndex: 0, name: "id", quotedName: "`id`", jdbcType: -5 },
          { resultIndex: 1, name: "name", quotedName: "`name`", jdbcType: 12 }
        ], uniqueKeys: [{ name: "PRIMARY", primary: true, resultColumnIndices: [0] }] },
        rows: [["1", "Apple"], ["2", "Banana"], ["3", "Cherry"]], updateCount: -1, truncated: false, durationMs: 3, complete: true }]
    } }, global: { plugins: [ElementPlus] } });
    const table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = table.props("columns") as Column[];
    const rows = table.props("rows") as Array<{ sourceIndex: number; cells: string[] }>;
    const first = columns[0].cellRenderer?.({ rowData: rows[0], rowIndex: 0 } as never) as VNode;
    const last = columns[1].cellRenderer?.({ rowData: rows[1], rowIndex: 1 } as never) as VNode;
    first.props?.onPointerdown({ button: 0, preventDefault: vi.fn() });
    last.props?.onPointerenter(); window.dispatchEvent(new Event("pointerup"));
    const setData = vi.fn();
    await wrapper.get(".table-host").trigger("copy", { clipboardData: { setData } });
    await flushPromises();
    expect(setData).toHaveBeenCalledWith("text/plain", "1,Apple\n2,Banana");
    expect(wrapper.emitted("selected-row-count")?.at(-1)).toEqual([2]);

    last.props?.onContextmenu({ preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    const cellMenu = wrapper.findComponent({ name: "ResultDataContextMenu" });
    expect(cellMenu.props("mode")).toBe("cells");
    expect(cellMenu.props("canUpdate")).toBe(true);
    expect(cellMenu.props("canDelete")).toBe(true);
    expect(cellMenu.props("canEquals")).toBe(true);
    expect(cellMenu.props("canSelect")).toBe(true);
    cellMenu.vm.$emit("command", "copy-equals"); await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith(
      "id IN (1, 2) AND name IN ('Apple', 'Banana')");
    cellMenu.vm.$emit("command", "copy-select"); await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith(
      "SELECT * FROM db.sample WHERE id IN (1, 2) AND name IN ('Apple', 'Banana');");
    cellMenu.vm.$emit("command", "copy-update"); await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith(
      "UPDATE db.sample SET id = 1, name = 'Apple' WHERE id = 1;\nUPDATE db.sample SET id = 2, name = 'Banana' WHERE id = 2;");
    cellMenu.vm.$emit("command", "copy-delete"); await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith(
      "DELETE FROM db.sample WHERE id = 1;\nDELETE FROM db.sample WHERE id = 2;");

    table.vm.$emit("row-pointerdown", { button: 0, preventDefault: vi.fn(), stopPropagation: vi.fn(),
      ctrlKey: false, metaKey: false, shiftKey: false }, rows[0].sourceIndex);
    table.vm.$emit("row-pointerenter", rows[2].sourceIndex);
    window.dispatchEvent(new Event("pointerup"));
    await wrapper.get(".table-host").trigger("copy", { clipboardData: { setData } });
    await flushPromises();
    expect(setData).toHaveBeenLastCalledWith("text/html", expect.any(String));
    expect(setData).toHaveBeenCalledWith("text/plain", "1,Apple\n2,Banana\n3,Cherry");
    expect(wrapper.emitted("selected-row-count")?.at(-1)).toEqual([3]);

    table.vm.$emit("row-contextmenu", { preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 }, rows[2].sourceIndex);
    await nextTick();
    const menu = wrapper.findComponent({ name: "ResultDataContextMenu" });
    expect(menu.props("mode")).toBe("rows");
    expect(menu.props("canUpdate")).toBe(true);
    menu.vm.$emit("command", "copy-update"); await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith(
      "UPDATE db.sample SET name = 'Apple' WHERE id = 1;\nUPDATE db.sample SET name = 'Banana' WHERE id = 2;\nUPDATE db.sample SET name = 'Cherry' WHERE id = 3;");

    await table.get(".result-row-number-header").trigger("dblclick");
    await nextTick();
    expect(table.props("selectedRowSources")).toEqual([0, 1, 2]);
    expect(wrapper.emitted("selected-row-count")?.at(-1)).toEqual([3]);
    await wrapper.get(".table-host").trigger("copy", { clipboardData: { setData } });
    await flushPromises();
    expect(setData).toHaveBeenLastCalledWith("text/html", expect.any(String));
    expect(setData).toHaveBeenCalledWith("text/plain", "1,Apple\n2,Banana\n3,Cherry");
  });

  it("supports sparse cell comparison, exact sums, value viewing and complete row highlighting", async () => {
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution: {
        executionId: "execution-tools", editorId: "editor-1", busy: false, cancelled: false,
        failed: false, durationMs: 4,
        results: [{ resultIndex: 0, sql: "select id, amount, payload", type: "QUERY",
          columns: ["id", "amount", "payload"],
          columnDetails: [
            { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "DECIMAL", jdbcType: 3 },
            { label: "amount", name: "amount", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "DECIMAL", jdbcType: 3 },
            { label: "payload", name: "payload", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "JSON", jdbcType: 12 }
          ],
          rows: [["1.20", "10", "{\"a\":1}"], ["20", "2.30", "{\"a\":2}"]],
          updateCount: -1, truncated: false, durationMs: 3, complete: true }]
      } },
      global: {
        plugins: [ElementPlus],
        stubs: { ResultValueCompareDialog: true }
      }
    });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table().props("columns") as Column[];
    const rows = () => table().props("rows") as Array<{ sourceIndex: number; cells: string[] }>;
    const cell = (row: number, column: number) =>
      columns()[column].cellRenderer?.({ rowData: rows()[row], rowIndex: row } as never) as VNode;

    cell(0, 0).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false
    });
    window.dispatchEvent(new Event("pointerup"));
    cell(1, 1).props?.onPointerdown({
      button: 0, preventDefault: vi.fn(), ctrlKey: true, metaKey: false, shiftKey: false
    });
    await nextTick();
    const setData = vi.fn();
    await wrapper.get(".table-host").trigger("copy", { clipboardData: { setData } });
    await flushPromises();
    expect(setData).toHaveBeenCalledWith("text/plain", "1.20,\n,2.30");

    cell(1, 1).props?.onContextmenu({
      preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30
    });
    await nextTick();
    const menu = wrapper.findComponent({ name: "ResultDataContextMenu" });
    expect(menu.props("canCompare")).toBe(true);
    expect(menu.props("canSum")).toBe(true);
    menu.vm.$emit("command", "sum");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSummaryFooter" }).props()).toMatchObject({
      total: "3.50", count: 2
    });
    expect(table().props("hasFooter")).toBe(true);

    menu.vm.$emit("command", "compare");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultValueCompareDialog" }).props()).toMatchObject({
      modelValue: true, left: "1.20", right: "2.30"
    });

    cell(0, 2).props?.onDblclick();
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultValueDialog" }).props()).toMatchObject({
      modelValue: true, value: "{\"a\":1}"
    });

    table().vm.$emit("row-pointerdown", {
      button: 0, preventDefault: vi.fn(), stopPropagation: vi.fn(),
      ctrlKey: false, metaKey: false, shiftKey: false
    }, rows()[0].sourceIndex);
  }, 20_000);

  it("generates IN predicates for same-shape sparse cell selections", async () => {
    const wrapper = mount(ResultPanel, { props: { activeResultIndex: 0, execution: {
      executionId: "execution-sparse-in", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 4,
      results: [{ resultIndex: 0, sql: "select id, middle, name from sample", type: "QUERY",
        columns: ["id", "middle", "name"],
        columnDetails: [
          { label: "id", name: "id", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "BIGINT", jdbcType: -5 },
          { label: "middle", name: "middle", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR", jdbcType: 12 },
          { label: "name", name: "name", remarks: "", catalog: "db", schema: "", table: "sample", typeName: "VARCHAR", jdbcType: 12 }
        ],
        rows: [["1", "ignored", "Apple"], ["2", "ignored-2", "Banana"]],
        updateCount: -1, truncated: false, durationMs: 3, complete: true }]
    } }, global: { plugins: [ElementPlus] } });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const cell = (rowIndex: number, columnIndex: number) => {
      const columns = table().props("columns") as Column[];
      const rows = table().props("rows") as Array<{ sourceIndex: number; cells: string[] }>;
      return columns[columnIndex].cellRenderer?.({ rowData: rows[rowIndex], rowIndex } as never) as VNode;
    };
    const pointerdown = (rowIndex: number, columnIndex: number, modifiers: { ctrlKey?: boolean } = {}) => {
      cell(rowIndex, columnIndex).props?.onPointerdown({
        button: 0, preventDefault: vi.fn(), ctrlKey: modifiers.ctrlKey ?? false,
        metaKey: false, shiftKey: false
      });
    };
    const openMenu = (rowIndex: number, columnIndex: number) => {
      cell(rowIndex, columnIndex).props?.onContextmenu({
        preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30
      });
    };

    pointerdown(0, 0); window.dispatchEvent(new Event("pointerup"));
    pointerdown(0, 2, { ctrlKey: true });
    openMenu(0, 2);
    await nextTick();
    let menu = wrapper.findComponent({ name: "ResultDataContextMenu" });
    expect(menu.props("canIn")).toBe(true);
    menu.vm.$emit("command", "copy-in"); await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith("(id, name) IN ((1, 'Apple'))");
    menu.vm.$emit("close"); await nextTick();

    pointerdown(0, 0); window.dispatchEvent(new Event("pointerup"));
    pointerdown(0, 2, { ctrlKey: true });
    pointerdown(1, 0, { ctrlKey: true });
    pointerdown(1, 2, { ctrlKey: true });
    openMenu(1, 2);
    await nextTick();
    menu = wrapper.findComponent({ name: "ResultDataContextMenu" });
    expect(menu.props("canIn")).toBe(true);
    menu.vm.$emit("command", "copy-in"); await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith(
      "(id, name) IN ((1, 'Apple'), (2, 'Banana'))");
    menu.vm.$emit("close"); await nextTick();

    pointerdown(0, 0); window.dispatchEvent(new Event("pointerup"));
    pointerdown(1, 2, { ctrlKey: true });
    openMenu(1, 2);
    await nextTick();
    menu = wrapper.findComponent({ name: "ResultDataContextMenu" });
    expect(menu.props("canIn")).toBe(false);
    const clipboardBeforeInvalidSelection = clipboardWrite.mock.calls.at(-1);
    menu.vm.$emit("command", "copy-in"); await flushPromises();
    expect(clipboardWrite.mock.calls.at(-1)).toEqual(clipboardBeforeInvalidSelection);
    wrapper.unmount();
  }, 20_000);

  it("sums selected headers across the current filtered rows and clears stale totals", async () => {
    const result = {
      resultIndex: 0, sql: "select amount", type: "QUERY", columns: ["amount"],
      columnDetails: [{
        label: "amount", name: "amount", remarks: "", catalog: "db", schema: "", table: "sample",
        typeName: "DECIMAL", jdbcType: 3
      }],
      rows: [["1.20"], ["2.30"], [null]], updateCount: -1, truncated: false, durationMs: 3, complete: true
    };
    const execution = {
      executionId: "execution-header-sum", editorId: "editor-1", busy: false, cancelled: false,
      failed: false, durationMs: 4, results: [result]
    };
    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: 0, execution }, global: { plugins: [ElementPlus] }
    });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const header = () => (table().props("columns") as Column[])[0]
      .headerCellRenderer?.({} as never) as VNode;
    header().props?.onClick({ ctrlKey: false, metaKey: false, shiftKey: false });
    header().props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    const menu = wrapper.findComponent({ name: "ResultHeaderContextMenu" });
    expect(menu.props("canSum")).toBe(true);
    menu.vm.$emit("command", "sum");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSummaryFooter" }).props()).toMatchObject({
      total: "3.50", count: 2
    });

    const tools = (header().children as VNode[]).find((child) => child?.props?.columnIndex === 0) as VNode;
    tools.props?.onApply({ columnIndex: 0, operator: "gt", value: "1.20" });
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSummaryFooter" }).exists()).toBe(false);
    header().props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    menu.vm.$emit("command", "sum");
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSummaryFooter" }).props()).toMatchObject({
      total: "2.30", count: 1
    });

    await wrapper.setProps({ execution: {
      ...execution, results: [{ ...result, rows: [...result.rows, ["5.00"]] }]
    } });
    await nextTick();
    expect(wrapper.findComponent({ name: "ResultSummaryFooter" }).exists()).toBe(false);
  });

  it("renders compact execution summary header controls, duration-only meta, and resets filters on new execution", async () => {
    const execution = {
      executionId: "execution-summary-layout",
      editorId: "editor-1",
      busy: false,
      cancelled: false,
      failed: true,
      durationMs: 100,
      results: [
        {
          resultIndex: 0,
          sql: "delete from SALES_ORDER_ITEMS a where a.ID<=1000",
          type: "DELETE",
          columns: [],
          rows: [],
          updateCount: 0,
          truncated: false,
          durationMs: 67,
          complete: true
        },
        {
          resultIndex: 1,
          sql: 'INSERT INTO "CBSAC"."SALES_ORDER_ITEMS" VALUES (1)',
          type: "INSERT",
          columns: [],
          rows: [],
          updateCount: -1,
          truncated: false,
          durationMs: 31,
          errorMessage: "ORA-01722: 无效数字",
          complete: true
        }
      ]
    };

    const wrapper = mount(ResultPanel, {
      props: { activeResultIndex: "execution-summary-layout", execution },
      global: { plugins: [ElementPlus] }
    });

    const header = wrapper.get(".result-header");
    expect(header.get('.result-tabs [role="tab"]').text()).toBe("执行摘要");
    expect(header.get(".result-meta").text()).toBe("98 ms");
    expect(header.find('[aria-label="结果操作"]').exists()).toBe(false);

    expect(header.find(".execution-summary-toolbar").exists()).toBe(true);
    const toolbar = wrapper.getComponent(ExecutionSummaryToolbar);
    const statusSelect = toolbar.getComponent(ElSelect);
    expect(toolbar.find(".execution-summary__chip").exists()).toBe(false);
    expect(toolbar.get(".execution-summary-status-text").text()).toBe("全部");
    expect(toolbar.get(".execution-summary-status-count").text()).toBe("2");
    expect(toolbar.findAllComponents(ElOption).map((opt) => ({
      value: opt.props("value"),
      label: opt.props("label"),
      disabled: opt.props("disabled")
    }))).toEqual([
      { value: "all", label: "全部 2", disabled: false },
      { value: "success", label: "成功 1", disabled: false },
      { value: "failed", label: "失败 1", disabled: false }
    ]);
    expect(wrapper.find(".execution-summary__toolbar").exists()).toBe(false);
    expect(wrapper.text()).not.toContain("影响行数");
    expect(wrapper.text()).not.toContain("累计耗时");
    expect(wrapper.findAll(".execution-summary__row")).toHaveLength(2);

    // Filter by failed option in status dropdown
    statusSelect.vm.$emit("update:modelValue", "failed");
    await nextTick();
    expect(toolbar.get(".execution-summary-status-text").text()).toBe("失败");
    expect(toolbar.get(".execution-summary-status-count").text()).toBe("1");
    expect(wrapper.findAll(".execution-summary__row")).toHaveLength(1);
    expect(wrapper.text()).toContain("ORA-01722");

    // Search via header search box
    await toolbar.get(".execution-summary__search input").setValue("SALES_ORDER_ITEMS");
    expect(wrapper.findAll(".execution-summary__row")).toHaveLength(1);
    await toolbar.get(".execution-summary__search input").setValue("NO_MATCH");
    expect(wrapper.findAll(".execution-summary__row")).toHaveLength(0);

    // Starting a new execution resets status dropdown and search keyword
    await wrapper.setProps({
      activeResultIndex: "execution-summary-next",
      execution: {
        ...execution,
        executionId: "execution-summary-next",
        failed: false,
        results: [
          { ...execution.results[0], durationMs: 12 },
          { ...execution.results[0], resultIndex: 1, durationMs: 18 }
        ]
      }
    });
    await nextTick();
    expect(header.get(".result-meta").text()).toBe("30 ms");
    expect(statusSelect.props("modelValue")).toBe("all");
    expect(toolbar.get(".execution-summary-status-text").text()).toBe("全部");
    expect(toolbar.get(".execution-summary-status-count").text()).toBe("2");
    expect(toolbar.findAllComponents(ElOption)[2].props("disabled")).toBe(true);
    expect((header.get(".execution-summary__search input").element as HTMLInputElement).value).toBe("");
    expect(wrapper.findAll(".execution-summary__row")).toHaveLength(2);
  });

  it("copies raw values on shortcuts and escaped values via right-click context menus", async () => {
    const settings = useSettingsStore();
    settings.copySeparator = "comma";
    const wrapper = mount(ResultPanel, {
      attachTo: document.body,
      props: {
        activeResultIndex: 0,
        execution: {
          executionId: "execution-copy-escape", editorId: "editor-1", busy: false, cancelled: false, failed: false, durationMs: 5,
          results: [{
            resultIndex: 0, sql: "select id, name from sample", type: "QUERY",
            columns: ["id", "name"],
            rows: [["1", 'Alice, "A"\nline2'], ["2", "Bob"]],
            updateCount: -1, truncated: false, durationMs: 3, complete: true
          }]
        }
      },
      global: { plugins: [ElementPlus] }
    });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table().props("columns") as Column[];
    const rows = () => table().props("rows") as Array<{ sourceIndex: number; cells: string[] }>;
    const cell = (rowIndex: number, columnIndex: number) =>
      columns()[columnIndex].cellRenderer?.({ rowData: rows()[rowIndex], rowIndex } as never) as VNode;
    const header = (index: number) => columns()[index].headerCellRenderer?.({} as never) as VNode;

    // Select range (0,0)..(0,1) and verify native copy + copyCurrentSelection copy raw unescaped text
    cell(0, 0).props?.onPointerdown({ button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false });
    cell(0, 1).props?.onPointerenter();
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    const setData = vi.fn();
    await wrapper.get(".table-host").trigger("copy", { clipboardData: { setData } });
    expect(setData).toHaveBeenCalledWith("text/plain", '1,Alice, "A"\nline2');
    expect(setData).toHaveBeenCalledWith("text/html", expect.stringContaining("data-dbstudio-grid"));

    await (wrapper.vm as unknown as { copyCurrentSelection: () => Promise<void> }).copyCurrentSelection();
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('1,Alice, "A"\nline2');

    // Data context menu (cells mode): raw vs escaped
    cell(0, 1).props?.onContextmenu({ preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    const dataMenu = wrapper.findComponent({ name: "ResultDataContextMenu" });
    dataMenu.vm.$emit("command", "copy-data-escaped");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('1,"Alice, ""A""\nline2"');
    dataMenu.vm.$emit("command", "copy-all-escaped");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('id,name\n1,"Alice, ""A""\nline2"');

    // Data context menu (rows mode): raw vs escaped
    table().vm.$emit("row-pointerdown", { button: 0, preventDefault: vi.fn(), stopPropagation: vi.fn(),
      ctrlKey: false, metaKey: false, shiftKey: false }, rows()[0].sourceIndex);
    window.dispatchEvent(new Event("pointerup"));
    table().vm.$emit("row-contextmenu", { preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 },
      rows()[0].sourceIndex);
    await nextTick();
    expect(dataMenu.props("mode")).toBe("rows");
    dataMenu.vm.$emit("command", "copy-data");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('1,Alice, "A"\nline2');
    dataMenu.vm.$emit("command", "copy-data-escaped");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('1,"Alice, ""A""\nline2"');

    // Header context menu: raw vs escaped
    header(0).props?.onClick({ ctrlKey: false, metaKey: false, shiftKey: false });
    header(1).props?.onClick({ ctrlKey: true, metaKey: false, shiftKey: false });
    await nextTick();
    header(0).props?.onContextmenu({ preventDefault: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    const headerMenu = wrapper.findComponent({ name: "ResultHeaderContextMenu" });
    headerMenu.vm.$emit("command", "copy-data");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('1,Alice, "A"\nline2\n2,Bob');
    headerMenu.vm.$emit("command", "copy-data-escaped");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('1,"Alice, ""A""\nline2"\n2,Bob');
    headerMenu.vm.$emit("command", "copy-all-escaped");
    await flushPromises();
    expect(clipboardWrite).toHaveBeenLastCalledWith('id,name\n1,"Alice, ""A""\nline2"\n2,Bob');
  });

  it("syncs duplicate physical columns across inline edits, nulling, inserts and clones", async () => {
    const queries = useQueryStore();
    const edits = useResultEditStore();
    queries.start("editor-dup", "exec-dup");
    queries.addResult("editor-dup", {
      resultIndex: 0,
      sql: "select a.name, a.* from t a for update",
      type: "QUERY",
      columns: ["NAME", "ID", "NAME_1"],
      rowIds: ["r1"],
      rows: [["before", "1", "before"]],
      complete: true,
      durationMs: 2,
      updateCount: -1,
      truncated: false,
      mutationTarget: {
        qualifiedName: "\"T\"",
        mode: "editable",
        editableForUpdate: true,
        insertSupported: true,
        deleteSupported: true,
        uniqueKeys: [{ name: "PK", primary: true, resultColumnIndices: [1] }],
        columns: [
          { resultIndex: 0, name: "NAME", quotedName: "\"NAME\"", jdbcType: 12, typeFamily: "text", nullable: true, editable: true },
          { resultIndex: 1, name: "ID", quotedName: "\"ID\"", jdbcType: 2, typeFamily: "number", nullable: false, editable: true },
          { resultIndex: 2, name: "NAME", quotedName: "\"NAME\"", jdbcType: 12, typeFamily: "text", nullable: true, editable: true }
        ]
      }
    });
    queries.complete("editor-dup", { busy: false });
    edits.setUnlocked("editor-dup", "exec-dup", 0, true);

    const Harness = defineComponent({
      components: { ResultPanel },
      setup: () => ({ execution: computed(() => queries.executions["editor-dup"]) }),
      template: '<ResultPanel :execution="execution" :active-result-index="0" show-result-edit-actions result-edit-unlocked can-toggle-result-edit />'
    });
    const wrapper = mount(Harness, { attachTo: document.body, global: { plugins: [ElementPlus] } });
    const table = () => wrapper.findComponent({ name: "ResultVirtualGrid" });
    const columns = () => table().props("columns") as Column[];
    const rows = () => table().props("rows") as Array<{ sourceIndex: number; cells: Array<string | null> }>;
    const cell = (rowIndex: number, columnIndex: number) =>
      columns()[columnIndex].cellRenderer?.({ rowData: rows()[rowIndex], rowIndex } as never) as VNode;

    // Inline edit on the duplicate column (index 2) updates canonical column 0 and syncs both views
    cell(0, 2).props?.onDblclick();
    await nextTick();
    table().vm.$emit("update:editing-value", "after");
    table().vm.$emit("commit-edit", "enter");
    await nextTick();

    expect(queries.executions["editor-dup"].results[0].rows[0]).toEqual(["after", "1", "after"]);
    expect(table().props("cellStates")).toEqual({ "0:0": "pending", "0:2": "pending" });
    const session = edits.session("editor-dup", "exec-dup", 0)!;
    const opsAfterEdit = edits.operations(session);
    expect(opsAfterEdit).toHaveLength(1);
    expect(opsAfterEdit[0].values).toEqual([{ columnIndex: 0, value: { kind: "text", value: "after" } }]);

    // Set both col 0 and col 2 to NULL: deduplicated to canonical col 0 and synced to both
    cell(0, 0).props?.onPointerdown({ button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false });
    cell(0, 2).props?.onPointerdown({ button: 0, preventDefault: vi.fn(), ctrlKey: true, metaKey: false, shiftKey: false });
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    cell(0, 2).props?.onContextmenu({ preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    wrapper.findComponent({ name: "ResultDataContextMenu" }).vm.$emit("command", "set-null");
    await nextTick();
    expect(queries.executions["editor-dup"].results[0].rows[0]).toEqual([null, "1", null]);
    expect(edits.operations(session)[0].values).toEqual([{ columnIndex: 0, value: { kind: "null" } }]);

    // Add row uses unique editable columns (no duplicate col 2 in insert operation)
    await wrapper.get('[aria-label="新增行"]').trigger("click");
    await nextTick();
    const addedInsert = edits.session("editor-dup", "exec-dup", 0)!.inserts[0];
    expect(addedInsert.values.map((item) => item.columnIndex)).toEqual([0, 1]);

    // Clone row 0 populates both duplicate columns in display row while storing unique insert values
    table().vm.$emit("row-pointerdown", { button: 0, preventDefault: vi.fn(), stopPropagation: vi.fn(),
      ctrlKey: false, metaKey: false, shiftKey: false }, 0);
    window.dispatchEvent(new Event("pointerup"));
    table().vm.$emit("row-contextmenu", { preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 }, 0);
    await nextTick();
    wrapper.findComponent({ name: "ResultDataContextMenu" }).vm.$emit("command", "clone");
    await flushPromises();
    const clonedInsert = edits.session("editor-dup", "exec-dup", 0)!.inserts[1];
    expect(clonedInsert.values).toEqual([
      { columnIndex: 0, value: { kind: "null" } },
      { columnIndex: 1, value: { kind: "text", value: "1" } }
    ]);
    expect(queries.executions["editor-dup"].results[0].rows[2]).toEqual([null, "1", null]);
  });

  it("exports all exportable result sets from toolbar and opens advanced export wizard from toolbar and context menus", async () => {
    const queries = useQueryStore();
    queries.start("editor-exp", "exec-exp");
    queries.addResult("editor-exp", {
      resultIndex: 0,
      sql: "select id, status from orders",
      type: "QUERY",
      columns: ["ID", "STATUS"],
      columnDetails: [
        { label: "ID", name: "ID", remarks: "", catalog: "", schema: "", table: "ORDERS", typeName: "BIGINT" },
        { label: "STATUS", name: "STATUS", remarks: "状态 (A-草稿)", catalog: "", schema: "", table: "ORDERS", typeName: "VARCHAR" }
      ],
      rows: [["1", "A"]],
      updateCount: -1,
      truncated: false,
      durationMs: 2,
      complete: true
    });
    queries.addResult("editor-exp", {
      resultIndex: 1,
      sql: "update orders set status = 'B'",
      type: "DML",
      columns: [],
      rows: [],
      updateCount: 1,
      truncated: false,
      durationMs: 1,
      complete: true
    });
    queries.addResult("editor-exp", {
      resultIndex: 2,
      sql: "select cnt from stats",
      type: "QUERY",
      columns: ["CNT"],
      columnDetails: [
        { label: "CNT", name: "CNT", remarks: "总数", catalog: "", schema: "", table: "STATS", typeName: "BIGINT" }
      ],
      rows: [["42"]],
      updateCount: -1,
      truncated: false,
      durationMs: 1,
      complete: true
    });
    queries.complete("editor-exp", { busy: false });

    const wrapper = mount(ResultPanel, {
      attachTo: document.body,
      props: { executions: queries.executionList("editor-exp"), activeResultIndex: "exec-exp" },
      global: { plugins: [ElementPlus] }
    });
    await nextTick();

    expect(wrapper.find(".result-export-count").exists()).toBe(false);
    expect(wrapper.find(".result-export-menu-hint").exists()).toBe(false);

    const exportDropdown = wrapper.find(".result-export-control").findComponent({ name: "ElDropdown" });

    // Quick toolbar export sends both data result sets (skipping non-query DML resultIndex 1)
    exportDropdown.vm.$emit("command", "excel");
    await nextTick();
    const quickEmitted = wrapper.emitted("export-result") ?? [];
    expect(quickEmitted).toHaveLength(1);
    expect(quickEmitted[0][0]).toMatchObject({
      format: "excel",
      scope: "visible",
      editorId: "editor-exp",
      targets: [
        { executionId: "exec-exp", resultIndex: 0, columnRemarks: ["", "状态 (A-草稿)"] },
        { executionId: "exec-exp", resultIndex: 2, columnRemarks: ["总数"] }
      ]
    });

    // Toolbar advanced export opens wizard and emits headerOptions
    exportDropdown.vm.$emit("command", "advanced");
    await nextTick();
    const wizard = wrapper.findComponent({ name: "ResultExportWizardDialog" });
    expect(wizard.props("modelValue")).toBe(true);
    expect(wizard.props("entryMode")).toBe("toolbar");
    expect((wizard.props("candidates") as unknown[]).length).toBe(2);

    wizard.vm.$emit("confirm", {
      format: "csv",
      dataScope: "visible",
      targets: wizard.props("candidates"),
      headerOptions: { mode: "comment", longCommentPolicy: "smart", maxCommentLength: 20, attachExcelNote: true },
      includeSourceSql: true
    });
    await nextTick();
    expect(wrapper.emitted("export-result")?.[1][0]).toMatchObject({
      format: "csv",
      headerOptions: { mode: "comment", longCommentPolicy: "smart", maxCommentLength: 20, attachExcelNote: true }
    });
    expect((wrapper.emitted("export-result")?.[1][0] as { includeSourceSql?: boolean }).includeSourceSql)
      .toBeUndefined();

    // Excel confirm forwards sheetName and includeSourceSql
    wizard.vm.$emit("confirm", {
      format: "excel",
      dataScope: "visible",
      targets: [
        { ...(wizard.props("candidates") as Array<Record<string, unknown>>)[0], sheetName: "订单主表" },
        (wizard.props("candidates") as Array<Record<string, unknown>>)[1]
      ],
      headerOptions: { mode: "name", longCommentPolicy: "smart", maxCommentLength: 20, attachExcelNote: true },
      includeSourceSql: true
    });
    await nextTick();
    expect(wrapper.emitted("export-result")?.[2][0]).toMatchObject({
      format: "excel",
      includeSourceSql: true,
      targets: [
        { resultIndex: 0, sheetName: "订单主表" },
        { resultIndex: 2 }
      ]
    });

    // Header context menu advanced export opens wizard in selection mode
    const table = wrapper.findComponent({ name: "ResultVirtualGrid" });
    const cols = table.props("columns") as Column[];
    const headerVNode = cols[1].headerRenderer?.() as VNode;
    headerVNode.props?.onContextmenu({ preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 20 });
    await nextTick();
    wrapper.findComponent({ name: "ResultHeaderContextMenu" }).vm.$emit("command", "export-advanced");
    await nextTick();
    expect(wizard.props("modelValue")).toBe(true);
    expect(wizard.props("entryMode")).toBe("selection");

    // Data context menu advanced export also opens wizard in selection mode
    wizard.vm.$emit("update:modelValue", false);
    await nextTick();
    const rows = table.props("rows") as Array<{ sourceIndex: number; cells: Array<string | null> }>;
    const cellVNode = cols[1].cellRenderer?.({ rowData: rows[0], rowIndex: 0 } as never) as VNode;
    cellVNode.props?.onPointerdown({ button: 0, preventDefault: vi.fn(), ctrlKey: false, metaKey: false, shiftKey: false });
    window.dispatchEvent(new Event("pointerup"));
    await nextTick();
    cellVNode.props?.onContextmenu({ preventDefault: vi.fn(), stopPropagation: vi.fn(), clientX: 20, clientY: 30 });
    await nextTick();
    wrapper.findComponent({ name: "ResultDataContextMenu" }).vm.$emit("command", "export-advanced");
    await nextTick();
    expect(wizard.props("modelValue")).toBe(true);
    expect(wizard.props("entryMode")).toBe("selection");
  });
});
