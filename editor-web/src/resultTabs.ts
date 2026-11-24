import type { QueryExecutionState, QueryResult } from "./types";

export interface ResultTabDescriptor {
  key: string;
  label: string;
  closable: boolean;
  kind: "result" | "summary" | "plan" | "loading";
  execution: QueryExecutionState;
  result?: QueryResult;
  summaryResults?: QueryResult[];
  error?: boolean;
}

export type ExecutionSummaryStatusFilter = "all" | "success" | "failed";

export interface ExecutionSummaryStats {
  total: number;
  succeeded: number;
  failed: number;
  running: number;
  affectedRows: number;
  durationMs: number;
}

export function isSummaryCandidate(result: QueryResult): boolean {
  return !result.plan && result.displayType !== "execution-plan" && result.columns.length === 0;
}

export function resultKeyFor(executionId: string, resultIndex: number): string {
  return resultIndex === 0 ? executionId : `${executionId}:${resultIndex}`;
}

export function summaryTabKeyFor(executionId: string, firstResultIndex: number): string {
  return firstResultIndex === 0 ? executionId : `${executionId}:summary`;
}

export function summarizeNonQueryResults(results: readonly QueryResult[]): ExecutionSummaryStats {
  let succeeded = 0;
  let failed = 0;
  let running = 0;
  let affectedRows = 0;
  let durationMs = 0;
  for (let index = 0; index < results.length; index++) {
    const item = results[index];
    durationMs += Math.max(0, item.durationMs || 0);
    if (item.errorMessage) {
      failed += 1;
    } else if (!item.complete) {
      running += 1;
    } else {
      succeeded += 1;
      if (item.updateCount > 0) affectedRows += item.updateCount;
    }
  }
  return {
    total: results.length,
    succeeded,
    failed,
    running,
    affectedRows,
    durationMs
  };
}

export function buildResultTabs(executions: readonly QueryExecutionState[]): ResultTabDescriptor[] {
  const tabs: ResultTabDescriptor[] = [];
  let displayOrdinal = 0;

  for (const execution of executions) {
    const closable = execution.temporary === true && !execution.busy;

    if (execution.displayType === "execution-plan") {
      if (execution.results.length) {
        for (const result of execution.results) {
          displayOrdinal += 1;
          const suffix = execution.cancelled ? " · 已取消"
            : execution.failed || result.errorMessage ? " · 失败" : "";
          tabs.push({
            key: resultKeyFor(execution.executionId, result.resultIndex),
            label: `执行计划 ${displayOrdinal}${suffix}`,
            closable,
            kind: "plan",
            execution,
            result,
            error: Boolean(result.errorMessage || execution.failed)
          });
        }
      } else {
        displayOrdinal += 1;
        const suffix = execution.cancelled ? " · 已取消" : execution.failed ? " · 失败" : "";
        tabs.push({
          key: execution.executionId,
          label: `执行计划 ${displayOrdinal}${suffix}`,
          closable,
          kind: "plan",
          execution,
          error: execution.failed
        });
      }
      continue;
    }

    if (!execution.results.length) {
      if (execution.busy) {
        displayOrdinal += 1;
        tabs.push({
          key: execution.executionId,
          label: `结果 ${displayOrdinal}`,
          closable,
          kind: "loading",
          execution
        });
      }
      continue;
    }

    const summaryResults: QueryResult[] = [];
    for (let index = 0; index < execution.results.length; index++) {
      const item = execution.results[index];
      if (isSummaryCandidate(item)) summaryResults.push(item);
    }

    const collapseNonQuery = summaryResults.length >= 2;
    if (!collapseNonQuery) {
      for (const result of execution.results) {
        displayOrdinal += 1;
        tabs.push({
          key: resultKeyFor(execution.executionId, result.resultIndex),
          label: result.errorMessage ? `错误 ${displayOrdinal}` : `结果 ${displayOrdinal}`,
          closable,
          kind: "result",
          execution,
          result,
          error: Boolean(result.errorMessage)
        });
      }
      continue;
    }

    let summaryInserted = false;
    let failedCount = 0;
    for (let index = 0; index < summaryResults.length; index++) {
      if (summaryResults[index].errorMessage) failedCount += 1;
    }

    for (const result of execution.results) {
      if (isSummaryCandidate(result)) {
        if (summaryInserted) continue;
        summaryInserted = true;
        displayOrdinal += 1;
        tabs.push({
          key: summaryTabKeyFor(execution.executionId, result.resultIndex),
          label: "执行摘要",
          closable,
          kind: "summary",
          execution,
          summaryResults,
          error: failedCount > 0
        });
      } else {
        displayOrdinal += 1;
        tabs.push({
          key: resultKeyFor(execution.executionId, result.resultIndex),
          label: `结果 ${displayOrdinal}`,
          closable,
          kind: "result",
          execution,
          result
        });
      }
    }
  }

  return tabs;
}

export function findActiveResultTab(tabs: readonly ResultTabDescriptor[],
                                    activeKey: string | number,
                                    singleExecution: boolean): ResultTabDescriptor | undefined {
  if (!tabs.length) return undefined;
  const keyText = String(activeKey);
  const direct = tabs.find((item) => item.key === keyText);
  if (direct) return direct;
  if (singleExecution) {
    const numeric = Number(activeKey);
    if (Number.isInteger(numeric)) {
      const byIndex = tabs.find((item) => item.result?.resultIndex === numeric
        || item.summaryResults?.some((result) => result.resultIndex === numeric));
      if (byIndex) return byIndex;
    }
  }
  const byMergedKey = tabs.find((item) => item.kind === "summary"
    && (keyText === `${item.execution.executionId}:summary`
      || keyText === item.execution.executionId
      || item.summaryResults?.some((result) => resultKeyFor(item.execution.executionId, result.resultIndex) === keyText)));
  return byMergedKey ?? tabs[0];
}
