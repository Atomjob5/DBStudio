import type { HistoryCategory, HistoryContext } from "./types";

export function historyCategoryLabel(categories: HistoryCategory[]): string {
  if (categories.length > 1) return "混合脚本";
  return ({ QUERY: "查询", DATA_CHANGE: "数据变更", STRUCTURE_CHANGE: "结构变更", OTHER: "其他" })[categories[0] ?? "OTHER"];
}
export function historyStatusLabel(status: string): string {
  return ({ SUCCESS: "成功", FAILED: "失败", CANCELLED: "已取消" })[status] ?? status;
}
export function historyStatusType(status: string): "success" | "danger" | "info" {
  return status === "SUCCESS" ? "success" : status === "FAILED" ? "danger" : "info";
}
export const historyContextId = (value: string | null | undefined): string => value || "__unknown__";
export function historyOptions(paths: HistoryContext[], kind: "system" | "environment" | "profile") {
  const result = new Map<string, string>();
  for (const path of paths) {
    const id = historyContextId(path[`${kind}Id`]);
    if (!result.has(id)) result.set(id, path[`${kind}Name`] || "未知");
  }
  return [...result].map(([id, name]) => ({ id, name }));
}
/** Date pickers provide calendar dates; never interpret them in the browser's local timezone. */
export function historyDateRange(value: string[] | null): { from?: string; to?: string } {
  if (!value || value.length !== 2) return {};
  return {
    from: new Date(`${value[0]}T00:00:00+08:00`).toISOString(),
    to: new Date(Date.parse(`${value[1]}T00:00:00+08:00`) + 86_400_000).toISOString()
  };
}
