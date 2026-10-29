import { beforeEach, describe, expect, it } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { useResultEditStore, MAX_EDIT_HISTORY, MAX_EDIT_HISTORY_BYTES } from "./resultEdits";
import { compactStringRow } from "../packedStringRow";
const id = ["e", "x", 0] as const;
const cell = (rowIndex: number, currentValue: string | null, value: string | null) =>
  ({ rowIndex, rowId: `r${rowIndex}`, columnIndex: 1, currentValue, value });
beforeEach(() => setActivePinia(createPinia()));
describe("result paste history", () => {
  it("preserves packed Unicode, lone surrogates and NULL when undoing sparse edits", () => {
    const store = useResultEditStore();
    ["中文🚀".repeat(16), "\ud800".repeat(64), null].forEach((value, i) => {
      const input = Array(50).fill(value) as Array<string | null>;
      const row = compactStringRow(input) ?? input;
      store.stage("e", `packed-${i}`, 0, 2, 4, row[4], "changed", "row2");
      expect(store.session("e", `packed-${i}`, 0)?.cells[0].originalValue).toBe(value);
      expect(store.undo("e", `packed-${i}`, 0)).toMatchObject({ kind: "batch", cells: [{ value }] });
    });
  });
  it("undoes a batch together and preserves earlier drafts after intervening cell edits", () => {
    const store = useResultEditStore();
    store.stage(...id, 0, 1, "original", "draft", "r0");
    store.stageBatch(...id, [cell(0, "draft", "paste"), cell(1, "old", "paste2")]);
    store.stage(...id, 0, 1, "paste", "typed", "r0");
    expect(store.undo(...id)).toMatchObject({ kind: "batch", cells: [{ value: "paste" }] });
    expect(store.undo(...id)).toMatchObject({ kind: "batch", cells: [{ value: "draft" }, { value: "old" }] });
    expect(store.session(...id)?.cells).toMatchObject([{ originalValue: "original", draftValue: "draft" }]);
  });
  it("can undo a paste which makes the pending operation count zero", () => {
    const store = useResultEditStore();
    store.stage(...id, 0, 1, "original", "draft", "r0");
    store.stageBatch(...id, [cell(0, "draft", "original")]);
    expect(store.pendingOperationCount("e")).toBe(0);
    expect(store.canUndo(...id)).toBe(true);
    store.undo(...id);
    expect(store.session(...id)?.cells[0].draftValue).toBe("draft");
  });
  it("does not record a no-op and clears history on apply, discard and unlock", () => {
    const store = useResultEditStore();
    store.stageBatch(...id, [cell(0, "same", "same")]); expect(store.canUndo(...id)).toBe(false);
    store.stageBatch(...id, [cell(0, "old", "new")]); store.markPosted(...id); expect(store.canUndo(...id)).toBe(false);
    store.stageBatch(...id, [cell(0, "new", "next")]); store.discardPending("e"); expect(store.canUndo(...id)).toBe(false);
    store.stageBatch(...id, [cell(0, "new", "third")]); store.setUnlocked(...id, false); expect(store.canUndo(...id)).toBe(false);
  });
  it("restores default mutations on inserted rows and then undoes the insertion", () => {
    const store = useResultEditStore();
    store.addInsert(...id, "r0", 0, [1]);
    store.stageBatch(...id, [cell(0, null, "paste")]); store.undo(...id);
    expect(store.session(...id)?.inserts[0].values).toEqual([{ columnIndex: 1, value: { kind: "default" } }]);
    expect(store.undo(...id)).toMatchObject({ kind: "insert", rowId: "r0" });
  });
  it("restores a deleted draft insert and its row values before undoing its edits", () => {
    const store = useResultEditStore(); store.addInsert(...id, "r0", 0, [1]);
    store.stageBatch(...id, [cell(0, null, "paste")]); store.markDelete(...id, "r0", 0, ["id", "paste"]);
    expect(store.undo(...id)).toMatchObject({ kind: "batch", restoredInserts: [{ rowId: "r0", row: ["id", "paste"] }] });
    store.undo(...id); expect(store.session(...id)?.inserts[0].values[0].value.kind).toBe("default");
  });
  it("retains large-value tokens referenced by history, releasing them after history is cleared", () => {
    const store = useResultEditStore();
    store.stageMutation(...id, 0, 2, "old", { kind: "largeValueToken", value: "first" }, "r0");
    store.stageMutation(...id, 0, 2, "old", { kind: "largeValueToken", value: "second" }, "r0");
    expect(store.drainCleanup()).toEqual([]);
    store.undo(...id);
    expect(store.drainCleanup().map(item => item.token)).toEqual(["second"]);
    expect(store.session(...id)?.cells[0].draftMutation).toEqual({ kind: "largeValueToken", value: "first" });
    store.setUnlocked(...id, false); expect(store.drainCleanup()).toEqual([]);
    store.discardPending("e"); expect(store.drainCleanup().map(item => item.token)).toEqual(["first"]);
  });
  it("enforces count and byte limits on history", () => {
    const store = useResultEditStore();
    for (let i = 0; i < MAX_EDIT_HISTORY + 5; i++) store.stage(...id, 0, 1, String(i), String(i + 1), "r0");
    expect(store.histories["e:x:0"]).toHaveLength(MAX_EDIT_HISTORY);
    expect(store.historyTruncated).toBeGreaterThan(0);
    store.stage(...id, 1, 1, "a", "b".repeat(MAX_EDIT_HISTORY_BYTES), "r1");
    expect(store.histories["e:x:0"]).toHaveLength(0);
  });
});

it("treats an explicit NULL pasted over DEFAULT as a change even when both display empty", () => {
  const store = useResultEditStore(); store.addInsert(...id, "r0", 0, [1]);
  store.stageBatch(...id, [cell(0, null, null)]);
  expect(store.session(...id)?.inserts[0].values[0].value).toEqual({ kind: "null" });
  store.undo(...id); expect(store.session(...id)?.inserts[0].values[0].value).toEqual({ kind: "default" });
});

it("groups new paste rows and updates into one undo while preserving prior drafts", () => {
  const store = useResultEditStore(); store.stage(...id, 0, 1, "old", "prior", "r0");
  store.stageBatch(...id, [cell(0, "prior", "pasted"), cell(1, null, "new")], [{ rowId: "r1", rowIndex: 1 }]);
  expect(store.histories["e:x:0"]).toHaveLength(2);
  expect(store.session(...id)?.inserts[0]).toMatchObject({ pasteCreated: true });
  expect(store.undo(...id)).toMatchObject({ kind: "batch", cells: [{ value: "prior" }], removedInserts: ["r1"] });
  expect(store.session(...id)?.cells[0].draftValue).toBe("prior");
  expect(store.session(...id)?.inserts).toHaveLength(0);
});
it("does not mistake a CLOB preview-equal paste for a no-op", () => {
  const store = useResultEditStore();
  const update = { ...cell(0, "preview", "preview"), mutation: { kind: "text" as const, value: "preview" } };
  store.stageBatch(...id, [update]);
  expect(store.session(...id)?.cells[0]).toMatchObject({ draftValue: "preview", draftMutation: update.mutation });
  expect(store.pendingOperationCount("e")).toBe(1);
  const size = store.histories["e:x:0"].length; store.stageBatch(...id, [update]);
  expect(store.histories["e:x:0"]).toHaveLength(size);
  store.undo(...id); expect(store.pendingOperationCount("e")).toBe(0);
});

it("stages a thousand new CLOB rows as one bounded undo operation", () => {
  const store = useResultEditStore();
  const inserts = Array.from({ length: 1000 }, (_, rowIndex) => ({ rowId: `r${rowIndex}`, rowIndex }));
  store.stageBatch(...id, inserts.map(row => ({ ...row, columnIndex: 1, currentValue: null, value: "clob text",
    mutation: { kind: "text", value: "clob text" } })), inserts);
  expect(store.session(...id)?.inserts).toHaveLength(1000);
  expect(store.histories["e:x:0"]).toHaveLength(1);
  const undo = store.undo(...id);
  expect(undo?.kind).toBe("batch");
  if (undo?.kind === "batch") expect(undo.removedInserts).toHaveLength(1000);
  expect(store.session(...id)?.inserts).toHaveLength(0);
});
