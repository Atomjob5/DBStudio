import type { QueryResult } from "./types";

export type QueryBatchOperation =
  | { kind: "meta"; result: QueryResult }
  | { kind: "rows"; resultIndex: number; rows: Array<Array<string | null>>; rowIds?: string[] }
  | { kind: "complete"; resultIndex: number; values: Partial<QueryResult> }
  | { kind: "remarks"; resultIndex: number; remarks: Array<{ index: number; remarks: string }> };

export interface QueryEventBatcherOptions {
  applyBatch: (editorId: string, executionId: string | undefined, operations: QueryBatchOperation[]) => void;
  now?: () => number;
  requestFrame?: (callback: () => void) => number;
  cancelFrame?: (handle: number) => void;
  setTimeout?: (callback: () => void, delayMs: number) => number;
  clearTimeout?: (handle: number) => void;
  fallbackDelayMs?: number;
  largeBatchIntervalMs?: number;
}

interface PendingExecutionBucket {
  editorId: string;
  executionId: string | undefined;
  operations: QueryBatchOperation[];
}

function bucketKey(editorId: string, executionId?: string): string {
  return `${editorId}\u0000${executionId ?? ""}`;
}

export class QueryEventBatcher {
  private readonly buckets = new Map<string, PendingExecutionBucket>();
  private readonly now: () => number;
  private readonly requestFrame?: (callback: () => void) => number;
  private readonly cancelFrame?: (handle: number) => void;
  private readonly setTimer: (callback: () => void, delayMs: number) => number;
  private readonly clearTimer: (handle: number) => void;
  private readonly fallbackDelayMs: number;
  private readonly largeBatchIntervalMs: number;
  private frameHandle?: number;
  private timerHandle?: number;
  private lastFlushAt = 0;

  constructor(private readonly options: QueryEventBatcherOptions) {
    this.now = options.now ?? (() => Date.now());
    this.requestFrame = options.requestFrame
      ?? (typeof window !== "undefined" && typeof window.requestAnimationFrame === "function"
        ? (callback) => window.requestAnimationFrame(callback) : undefined);
    this.cancelFrame = options.cancelFrame
      ?? (typeof window !== "undefined" && typeof window.cancelAnimationFrame === "function"
        ? (handle) => window.cancelAnimationFrame(handle) : undefined);
    this.setTimer = options.setTimeout ?? ((callback, delayMs) => window.setTimeout(callback, delayMs));
    this.clearTimer = options.clearTimeout ?? ((handle) => window.clearTimeout(handle));
    this.fallbackDelayMs = options.fallbackDelayMs ?? 50;
    this.largeBatchIntervalMs = options.largeBatchIntervalMs ?? 60;
  }

  hasPending(editorId: string, executionId?: string): boolean {
    return this.buckets.has(bucketKey(editorId, executionId));
  }

  pendingRowCount(editorId: string, executionId: string | undefined, resultIndex: number): number {
    const bucket = this.buckets.get(bucketKey(editorId, executionId));
    if (!bucket) return 0;
    let count = 0;
    for (const op of bucket.operations) {
      if (op.kind === "rows" && op.resultIndex === resultIndex) count += op.rows.length;
    }
    return count;
  }

  enqueue(editorId: string, executionId: string | undefined, operation: QueryBatchOperation,
          behavior: { immediate?: boolean; throttled?: boolean } = {}): void {
    const key = bucketKey(editorId, executionId);
    const existing = this.buckets.get(key);
    if (behavior.immediate && !existing) {
      this.lastFlushAt = this.now();
      this.options.applyBatch(editorId, executionId, [operation]);
      return;
    }
    if (existing) {
      this.appendOperation(existing.operations, operation);
    } else {
      this.buckets.set(key, { editorId, executionId, operations: [this.cloneOperation(operation)] });
    }
    this.schedule(Boolean(behavior.throttled));
  }

  flush(editorId?: string, executionId?: string): void {
    const matched: PendingExecutionBucket[] = [];
    for (const [key, bucket] of [...this.buckets]) {
      if (editorId !== undefined && bucket.editorId !== editorId) continue;
      if (executionId !== undefined && bucket.executionId !== executionId) continue;
      this.buckets.delete(key);
      if (bucket.operations.length) matched.push(bucket);
    }
    if (!this.buckets.size) this.cancelScheduled();
    if (!matched.length) return;
    this.lastFlushAt = this.now();
    for (const bucket of matched) {
      this.options.applyBatch(bucket.editorId, bucket.executionId, bucket.operations);
    }
  }

  clear(editorId?: string, executionId?: string): void {
    for (const [key, bucket] of [...this.buckets]) {
      if (editorId !== undefined && bucket.editorId !== editorId) continue;
      if (executionId !== undefined && bucket.executionId !== executionId) continue;
      this.buckets.delete(key);
    }
    if (!this.buckets.size) this.cancelScheduled();
  }

  dispose(): void {
    this.buckets.clear();
    this.cancelScheduled();
  }

  private cloneOperation(operation: QueryBatchOperation): QueryBatchOperation {
    if (operation.kind === "rows") {
      return {
        kind: "rows",
        resultIndex: operation.resultIndex,
        rows: [...operation.rows],
        rowIds: operation.rowIds ? [...operation.rowIds] : undefined
      };
    }
    return operation;
  }

  private appendOperation(operations: QueryBatchOperation[], operation: QueryBatchOperation): void {
    const previous = operations[operations.length - 1];
    if (operation.kind === "rows" && previous?.kind === "rows" && previous.resultIndex === operation.resultIndex) {
      const nextRows = operation.rows;
      if (previous.rowIds || operation.rowIds) {
        const previousIds = previous.rowIds
          ?? Array.from({ length: previous.rows.length }, () => crypto.randomUUID());
        const addedIds = operation.rowIds && operation.rowIds.length === nextRows.length
          ? operation.rowIds
          : nextRows.map(() => crypto.randomUUID());
        previousIds.push(...addedIds);
        previous.rowIds = previousIds;
      }
      previous.rows.push(...nextRows);
      return;
    }
    if (operation.kind === "complete" && previous?.kind === "meta"
        && previous.result.resultIndex === operation.resultIndex) {
      previous.result = { ...previous.result, ...operation.values, complete: true };
      return;
    }
    operations.push(this.cloneOperation(operation));
  }

  private schedule(throttled: boolean): void {
    if (throttled) {
      const elapsed = this.now() - this.lastFlushAt;
      const remaining = Math.max(0, this.largeBatchIntervalMs - elapsed);
      if (remaining > 0) {
        if (this.timerHandle === undefined && this.frameHandle === undefined) {
          this.timerHandle = this.setTimer(() => {
            this.timerHandle = undefined;
            this.flush();
          }, remaining);
        }
        return;
      }
    }
    if (this.frameHandle === undefined) {
      if (this.requestFrame) {
        this.frameHandle = this.requestFrame(() => {
          this.frameHandle = undefined;
          this.flush();
        });
      } else {
        this.frameHandle = this.setTimer(() => {
          this.frameHandle = undefined;
          this.flush();
        }, 0);
      }
    }
    if (this.timerHandle === undefined) {
      this.timerHandle = this.setTimer(() => {
        this.timerHandle = undefined;
        if (this.frameHandle !== undefined) {
          this.cancelFrame?.(this.frameHandle);
          this.clearTimer(this.frameHandle);
          this.frameHandle = undefined;
        }
        this.flush();
      }, this.fallbackDelayMs);
    }
  }

  private cancelScheduled(): void {
    if (this.frameHandle !== undefined) {
      this.cancelFrame?.(this.frameHandle);
      this.clearTimer(this.frameHandle);
      this.frameHandle = undefined;
    }
    if (this.timerHandle !== undefined) {
      this.clearTimer(this.timerHandle);
      this.timerHandle = undefined;
    }
  }
}
