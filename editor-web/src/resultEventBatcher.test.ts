import { describe, expect, it, vi } from "vitest";
import { QueryEventBatcher, type QueryBatchOperation } from "./resultEventBatcher";
import type { QueryResult } from "./types";

function makeMeta(resultIndex: number, overrides: Partial<QueryResult> = {}): QueryResult {
  return {
    resultIndex,
    sql: `insert into t values (${resultIndex})`,
    type: "INSERT",
    columns: [],
    rows: [],
    updateCount: -1,
    truncated: false,
    durationMs: 0,
    complete: false,
    ...overrides
  };
}

describe("QueryEventBatcher", () => {
  it("publishes the first immediate operation synchronously and coalesces subsequent events", () => {
    const batches: Array<{ editorId: string; executionId?: string; operations: QueryBatchOperation[] }> = [];
    const frames: Array<() => void> = [];
    const timers = new Map<number, () => void>();
    let nextId = 1;
    let clock = 100;

    const batcher = new QueryEventBatcher({
      applyBatch: (editorId, executionId, operations) => batches.push({ editorId, executionId, operations }),
      now: () => clock,
      requestFrame: (callback) => { frames.push(callback); return nextId++; },
      cancelFrame: () => undefined,
      setTimeout: (callback) => { const id = nextId++; timers.set(id, callback); return id; },
      clearTimeout: (id) => { timers.delete(id); },
      fallbackDelayMs: 50,
      largeBatchIntervalMs: 60
    });

    batcher.enqueue("e1", "exec-1", { kind: "meta", result: makeMeta(0) }, { immediate: true });
    expect(batches).toHaveLength(1);
    expect(batches[0].operations).toHaveLength(1);

    // Coalesce 1000 meta + complete pairs into a single batch
    for (let i = 1; i <= 1000; i++) {
      batcher.enqueue("e1", "exec-1", { kind: "meta", result: makeMeta(i) }, { throttled: i >= 50 });
      batcher.enqueue("e1", "exec-1", {
        kind: "complete", resultIndex: i, values: { updateCount: 1, durationMs: 2 }
      }, { throttled: i >= 50 });
    }

    // No extra store mutations occurred synchronously during the flood
    expect(batches).toHaveLength(1);
    expect(batcher.hasPending("e1", "exec-1")).toBe(true);

    // Triggering the scheduled frame flushes everything in one store update,
    // and meta+complete pairs were folded in place.
    clock += 16;
    frames.shift()?.();
    expect(batches).toHaveLength(2);
    expect(batches[1].operations).toHaveLength(1000);
    expect(batches[1].operations[0]).toMatchObject({
      kind: "meta",
      result: { resultIndex: 1, updateCount: 1, durationMs: 2, complete: true }
    });
    expect(batcher.hasPending("e1", "exec-1")).toBe(false);
  });

  it("merges consecutive row batches for the same resultIndex and tracks pendingRowCount", () => {
    const applyBatch = vi.fn();
    const batcher = new QueryEventBatcher({
      applyBatch,
      requestFrame: () => 1,
      cancelFrame: () => undefined,
      setTimeout: () => 2,
      clearTimeout: () => undefined
    });

    batcher.enqueue("e1", "exec-1", {
      kind: "rows", resultIndex: 0, rows: [["1"], ["2"]], rowIds: ["r1", "r2"]
    });
    batcher.enqueue("e1", "exec-1", {
      kind: "rows", resultIndex: 0, rows: [["3"]], rowIds: ["r3"]
    });

    expect(batcher.pendingRowCount("e1", "exec-1", 0)).toBe(3);
    batcher.flush("e1", "exec-1");

    expect(applyBatch).toHaveBeenCalledTimes(1);
    const [, , operations] = applyBatch.mock.calls[0];
    expect(operations).toHaveLength(1);
    expect(operations[0]).toEqual({
      kind: "rows",
      resultIndex: 0,
      rows: [["1"], ["2"], ["3"]],
      rowIds: ["r1", "r2", "r3"]
    });
  });

  it("throttles large batch flushes until largeBatchIntervalMs elapses", () => {
    const applyBatch = vi.fn();
    const timers: Array<{ delay: number; callback: () => void }> = [];
    let clock = 1000;

    const batcher = new QueryEventBatcher({
      applyBatch,
      now: () => clock,
      requestFrame: () => 1,
      cancelFrame: () => undefined,
      setTimeout: (callback, delay) => { timers.push({ delay, callback }); return timers.length; },
      clearTimeout: () => undefined,
      largeBatchIntervalMs: 60
    });

    batcher.enqueue("e1", "exec-1", { kind: "meta", result: makeMeta(0) }, { immediate: true });
    expect(applyBatch).toHaveBeenCalledTimes(1);

    clock += 10;
    batcher.enqueue("e1", "exec-1", { kind: "meta", result: makeMeta(1) }, { throttled: true });
    expect(timers).toHaveLength(1);
    expect(timers[0].delay).toBe(50);

    clock += 50;
    timers[0].callback();
    expect(applyBatch).toHaveBeenCalledTimes(2);
  });

  it("drops queued operations when cleared for an editor or execution", () => {
    const applyBatch = vi.fn();
    const batcher = new QueryEventBatcher({
      applyBatch,
      requestFrame: () => 1,
      cancelFrame: () => undefined,
      setTimeout: () => 2,
      clearTimeout: () => undefined
    });

    batcher.enqueue("e1", "exec-1", { kind: "meta", result: makeMeta(0) });
    batcher.enqueue("e2", "exec-2", { kind: "meta", result: makeMeta(0) });
    batcher.clear("e1");

    expect(batcher.hasPending("e1", "exec-1")).toBe(false);
    expect(batcher.hasPending("e2", "exec-2")).toBe(true);
    batcher.flush();
    expect(applyBatch).toHaveBeenCalledTimes(1);
    expect(applyBatch.mock.calls[0][0]).toBe("e2");
  });
});
