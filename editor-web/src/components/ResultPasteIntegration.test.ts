import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { computed, defineComponent, nextTick } from "vue";
import { createPinia, setActivePinia } from "pinia";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultPanel from "./ResultPanel.vue";
import ResultVirtualGrid from "./ResultVirtualGrid.vue";
import { useQueryStore } from "../stores/query";
import { useResultEditStore } from "../stores/resultEdits";
import { rpc } from "../bridge/rpc";
import ResultHeaderTools from "./ResultHeaderTools.vue";
import { gridClipboardHtml } from "../resultPaste";
enableAutoUnmount(afterEach);
beforeEach(() => {
  setActivePinia(createPinia());
  vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(600);
  vi.spyOn(HTMLElement.prototype, "clientHeight", "get").mockReturnValue(400);
  vi.spyOn(Element.prototype, "getBoundingClientRect").mockReturnValue({ x: 20, y: 20, top: 20, left: 20,
    width: 600, height: 400, right: 620, bottom: 420, toJSON: () => ({}) });
});
afterEach(() => vi.restoreAllMocks());
function setup(options: { clob?: boolean; nullable?: boolean; insertSupported?: boolean } = {}) {
  const queries = useQueryStore(); const edits = useResultEditStore();
  queries.start("e", "x");
  queries.addResult("e", { resultIndex: 0, sql: "select * from t", type: "QUERY", columns: ["id", "name"],
    rowIds: ["r1", "r2", "r3"], rows: [["1", "one"], ["2", "two"], ["3", "three"]], complete: true,
    durationMs: 1, updateCount: -1, truncated: false,
    mutationTarget: { qualifiedName: "t", mode: "editable", editableForUpdate: true, insertSupported: options.insertSupported ?? true,
      uniqueKeys: [], columns: [0, 1].map(resultIndex => ({ resultIndex, name: ["id", "name"][resultIndex],
        quotedName: ["id", "name"][resultIndex], jdbcType: options.clob && resultIndex === 1 ? 2005 : 12, typeFamily: options.clob && resultIndex === 1 ? "clob" : "text", nullable: options.nullable ?? true })) } });
  queries.complete("e", { busy: false }); edits.setUnlocked("e", "x", 0, true);
  const Harness = defineComponent({ components: { ResultPanel }, setup: () => ({ execution: computed(() => queries.executions.e) }),
    template: '<ResultPanel :execution="execution" :active-result-index="0" show-result-edit-actions />' });
  const wrapper = mount(Harness, { attachTo: document.body, global: { plugins: [ElementPlus] } });
  const grid = wrapper.getComponent(ResultVirtualGrid);
  const select = async (r: number, c: number, endR = r, endC = c) => {
    grid.vm.$emit("cell-pointerdown", { button: 0, preventDefault() {} } as PointerEvent, r, c);
    grid.vm.$emit("cell-pointerenter", endR, endC); window.dispatchEvent(new Event("pointerup")); await nextTick();
  };
  const paste = async (text: string, html = "") => {
    await wrapper.get(".table-host").trigger("paste", { clipboardData: { getData: (type: string) => type === "text/html" ? html : text } });
    await flushPromises();
  };
  return { wrapper, queries, edits, grid, select, paste, rows: () => queries.executions.e.results[0].rows };
}
describe("result grid paste integration", () => {
  it("stages a 2x2 paste together, restores it in one undo and keeps the table focused", async () => {
    const app = setup(); await app.select(0, 0); await app.paste("10\tfirst\n20\tsecond");
    expect(app.rows().slice(0, 2)).toEqual([["10", "first"], ["20", "second"]]);
    expect(app.edits.histories["e:x:0"]).toHaveLength(1);
    expect(document.activeElement).toBe(app.wrapper.get(".table-host").element);
    await app.wrapper.get('[aria-label="撤销结果草稿"]').trigger("click");
    expect(app.rows().slice(0, 2)).toEqual([["1", "one"], ["2", "two"]]);
  });
  it("previews custom delimiters without touching drafts and confirms with exact dimensions", async () => {
    const app = setup(); await app.select(0, 0, 1, 1); await app.paste("10||first\n20||second");
    const popup = document.querySelector('[aria-label="粘贴选项"]')!;
    expect(popup).not.toBeNull();
    const input = popup.querySelector<HTMLInputElement>('[aria-label="粘贴分隔符"]')!;
    input.value = "||"; input.dispatchEvent(new Event("input", { bubbles: true })); await nextTick();
    (Array.from(popup.querySelectorAll("button")).find(button => button.textContent === "预览")!).click(); await nextTick();
    expect(popup.textContent).toContain("将新增 0 行");
    expect(popup.textContent).not.toContain("one");
    expect(popup.textContent).not.toContain("→"); expect(app.rows()[0]).toEqual(["1", "one"]);
    (Array.from(popup.querySelectorAll("button")).find(button => button.textContent === "确认")!).click(); await nextTick();
    expect(app.rows()[0]).toEqual(["10", "first"]);
    expect(document.querySelector('[aria-label="粘贴选项"]')).toBeNull();
  });
  it("cancels a popup with Escape and restores focus without changing data", async () => {
    const app = setup(); await app.select(0, 0, 0, 1); await app.paste("a,b");
    const popup = document.querySelector('[aria-label="粘贴选项"]')!;
    popup.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true })); await nextTick();
    expect(app.rows()[0]).toEqual(["1", "one"]); expect(app.edits.canUndo("e", "x", 0)).toBe(false);
    expect(document.activeElement).toBe(app.wrapper.get(".table-host").element);
  });
  it("keeps literal quotes for a plain scalar, fills a sparse selection and keeps undo enabled after reverting a draft", async () => {
    const app = setup(); await app.select(0, 1); await app.paste('"literal"'); expect(app.rows()[0][1]).toBe('"literal"');
    await app.paste("one"); expect(app.edits.pendingOperationCount("e")).toBe(0);
    expect(app.wrapper.get('[aria-label="撤销结果草稿"]').attributes("disabled")).toBeUndefined();
    await app.wrapper.get('[aria-label="撤销结果草稿"]').trigger("click"); expect(app.rows()[0][1]).toBe('"literal"');
  });
  it("rejects overflow atomically and preserves native input pasting", async () => {
    const app = setup(); await app.select(2, 1); await app.paste("a\tb");
    expect(app.rows()[2]).toEqual(["3", "three"]); expect(app.edits.canUndo("e", "x", 0)).toBe(false);
    app.grid.vm.$emit("cell-dblclick", 0, 1, { sourceIndex: 0, cells: ["1", "one"] }); await nextTick();
    const input = app.wrapper.get('input[aria-label="编辑结果值"]');
    const event = new Event("paste", { bubbles: true, cancelable: true });
    Object.defineProperty(event, "clipboardData", { value: { getData: () => "a\tb" } });
    input.element.dispatchEvent(event); expect(event.defaultPrevented).toBe(false);
  });
  it("prefers the structured source over plain text and preserves NULL and multiline cells", async () => {
    const app = setup(); await app.select(0, 0);
    await app.paste("NULL,a,b", gridClipboardHtml({ version: 1, rectangular: true, headers: ["id", "name"], rows: [[null, "a\nb"]] }));
    expect(app.rows()[0]).toEqual([null, "a\nb"]);
  });
  it("emits both text and structured HTML on native copy and clears a popup when selection changes", async () => {
    const app = setup(); await app.select(0, 0, 0, 1);
    const setData = vi.fn(); await app.wrapper.get(".table-host").trigger("copy", { clipboardData: { setData } });
    expect(setData).toHaveBeenCalledWith("text/plain", "1,one");
    expect(setData).toHaveBeenCalledWith("text/html", expect.stringContaining("data-dbstudio-grid"));
    await app.paste("a,b"); await app.select(1, 1);
    expect(document.querySelector('[aria-label="粘贴选项"]')).toBeNull();
  });
});

it("appends exactly missing draft rows and undoes the paste and inserts as one operation", async () => {
  const app = setup(); await app.select(2, 1); await app.paste("a\nb\nc");
  expect(app.rows()).toEqual([["1", "one"], ["2", "two"], ["3", "a"], [null, "b"], [null, "c"]]);
  expect(app.edits.histories["e:x:0"]).toHaveLength(1);
  expect(app.grid.props("selectedCellKeys")).toHaveLength(3);
  expect(app.edits.session("e", "x", 0)?.inserts).toHaveLength(2);
  const inserted = app.edits.session("e", "x", 0)!.inserts;
  expect(inserted[0].values).toEqual([{ columnIndex: 1, value: { kind: "text", value: "b" } }]);
  await app.wrapper.get('[aria-label="撤销结果草稿"]').trigger("click");
  expect(app.rows()).toEqual([["1", "one"], ["2", "two"], ["3", "three"]]);
  expect(app.edits.session("e", "x", 0)?.inserts).toHaveLength(0);
});
it("uses the selection only as a matrix anchor and allows not-null drafts", async () => {
  const app = setup({ nullable: false }); await app.select(0, 0, 0, 1); await app.paste("a\nb", gridClipboardHtml({ version: 1, rectangular: true, rows: [["a"], ["b"]] }));
  expect(app.rows().slice(0, 2)).toEqual([["a", "one"], ["b", "two"]]);
  await app.select(0, 0); await app.paste("NULL", gridClipboardHtml({ version: 1, rectangular: true, rows: [[null]] }));
  expect(app.rows()[0][0]).toBeNull();
});
it("keeps automatically added rows visible despite a filter, until applied", async () => {
  const app = setup(); await flushPromises();
  app.wrapper.findAllComponents(ResultHeaderTools).find(tool => tool.props("columnIndex") === 1)!.vm.$emit("apply", {
    columnIndex: 1, operator: "eq", value: "one"
  }); await nextTick();
  expect(app.grid.props("rows")).toHaveLength(1);
  await app.select(0, 1); await app.paste("one\nnot-matching\nnot-matching-either");
  expect(app.rows()).toHaveLength(5); expect(app.grid.props("rows")).toHaveLength(3);
  app.edits.markPosted("e", "x", 0); await nextTick(); expect(app.grid.props("rows")).toHaveLength(1);
});
it("keeps CLOB text complete, copies it, reopens its draft and saves edits without fetching the database", async () => {
  const read = vi.spyOn(rpc, "readResultLargeValue").mockResolvedValue(new Blob(["database original"]));
  const app = setup({ clob: true }); await app.select(0, 1);
  const text = "完整文本".repeat(3000) + "\ntail";
  await app.paste('"' + text + '"'); expect(app.rows()[0][1]).toBe(text);
  const copied = vi.fn(); await app.wrapper.get(".table-host").trigger("copy", { clipboardData: { setData: copied } });
  expect(copied).toHaveBeenCalledWith("text/html", expect.stringContaining("tail"));
  app.grid.vm.$emit("cell-dblclick", 0, 1, { sourceIndex: 0, cells: ["1", text] }); await flushPromises();
  const dialog = document.querySelector('[role="dialog"][aria-label="CLOB · name"]')!;
  const textarea = dialog.querySelector<HTMLTextAreaElement>("textarea")!;
  expect(textarea.value).toBe(text); expect(read).not.toHaveBeenCalled();
  textarea.value = text + " changed"; textarea.dispatchEvent(new Event("input", { bubbles: true })); await nextTick();
  Array.from(dialog.querySelectorAll("button")).find(button => button.textContent?.trim() === "保存草稿")!.click(); await flushPromises();
  expect(app.rows()[0][1]).toBe(text + " changed");
  await app.wrapper.get('[aria-label="撤销结果草稿"]').trigger("click"); expect(app.rows()[0][1]).toBe(text);
});

it("syncs duplicate physical columns on paste, undoes both, and rejects conflicting values", async () => {
  const queries = useQueryStore();
  const edits = useResultEditStore();
  queries.start("e-dup", "x-dup");
  queries.addResult("e-dup", {
    resultIndex: 0, sql: "select a.name, a.* from t a for update", type: "QUERY",
    columns: ["name", "id", "name_1"], rowIds: ["r1"], rows: [["one", "1", "one"]],
    complete: true, durationMs: 1, updateCount: -1, truncated: false,
    mutationTarget: {
      qualifiedName: "t", mode: "editable", editableForUpdate: true, insertSupported: true,
      uniqueKeys: [{ name: "pk", primary: true, resultColumnIndices: [1] }],
      columns: [
        { resultIndex: 0, name: "name", quotedName: "name", jdbcType: 12, typeFamily: "text", nullable: true, editable: true },
        { resultIndex: 1, name: "id", quotedName: "id", jdbcType: 4, typeFamily: "number", nullable: false, editable: true },
        { resultIndex: 2, name: "name", quotedName: "name", jdbcType: 12, typeFamily: "text", nullable: true, editable: true }
      ]
    }
  });
  queries.complete("e-dup", { busy: false });
  edits.setUnlocked("e-dup", "x-dup", 0, true);
  const Harness = defineComponent({
    components: { ResultPanel },
    setup: () => ({ execution: computed(() => queries.executions["e-dup"]) }),
    template: '<ResultPanel :execution="execution" :active-result-index="0" show-result-edit-actions result-edit-unlocked can-toggle-result-edit />'
  });
  const wrapper = mount(Harness, { attachTo: document.body, global: { plugins: [ElementPlus] } });
  const grid = wrapper.getComponent(ResultVirtualGrid);

  // Paste into duplicate column 2 syncs both col 0 and col 2, stages canonical col 0, keeps selection on col 2
  grid.vm.$emit("cell-pointerdown", { button: 0, preventDefault() {} } as PointerEvent, 0, 2);
  window.dispatchEvent(new Event("pointerup"));
  await nextTick();
  await wrapper.get(".table-host").trigger("paste", {
    clipboardData: { getData: (type: string) => type === "text/html" ? "" : "synced" }
  });
  await flushPromises();
  expect(queries.executions["e-dup"].results[0].rows[0]).toEqual(["synced", "1", "synced"]);
  expect(edits.operations(edits.session("e-dup", "x-dup", 0)!)[0].values)
    .toEqual([{ columnIndex: 0, value: { kind: "text", value: "synced" } }]);
  expect(grid.props("selectedCellKeys")).toEqual(["0:2"]);

  // Undo restores both columns
  await wrapper.get('[aria-label="撤销结果草稿"]').trigger("click");
  await nextTick();
  expect(queries.executions["e-dup"].results[0].rows[0]).toEqual(["one", "1", "one"]);

  // Conflicting paste across col 0 and col 2 in the same row fails without modifying data
  grid.vm.$emit("cell-pointerdown", { button: 0, preventDefault() {} } as PointerEvent, 0, 0);
  window.dispatchEvent(new Event("pointerup"));
  await nextTick();
  await wrapper.get(".table-host").trigger("paste", {
    clipboardData: { getData: (type: string) => type === "text/html" ? "" : "left\t1\tright" }
  });
  await flushPromises();
  expect(queries.executions["e-dup"].results[0].rows[0]).toEqual(["one", "1", "one"]);
  expect(edits.operations(edits.session("e-dup", "x-dup", 0)!)).toHaveLength(0);
});
