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

const MAX_KEYWORD_TOKENS = 8;

/** Splits keyword by whitespace while keeping double-quoted phrases intact (up to 8 unique tokens). */
export function parseHistoryKeywords(keyword: string): string[] {
  const tokens: string[] = [];
  if (!keyword) return tokens;
  const seen = new Set<string>();
  const len = keyword.length;
  let i = 0;
  while (i < len && tokens.length < MAX_KEYWORD_TOKENS) {
    while (i < len && /\s/.test(keyword[i])) i++;
    if (i >= len) break;
    let token: string;
    if (keyword[i] === "\"") {
      const end = keyword.indexOf("\"", i + 1);
      if (end > i + 1) {
        token = keyword.slice(i + 1, end);
        i = end + 1;
      } else {
        const start = i + 1;
        let next = start;
        while (next < len && !/\s/.test(keyword[next])) next++;
        token = keyword.slice(start, next);
        i = next;
      }
    } else {
      const start = i;
      while (i < len && !/\s/.test(keyword[i])) i++;
      token = keyword.slice(start, i);
    }
    const lower = token.toLowerCase();
    if (token && !seen.has(lower)) {
      seen.add(lower);
      tokens.push(token);
    }
  }
  return tokens;
}

export function highlightHistorySegments(text: string, tokens: string[]): Array<{ text: string; hit: boolean }> {
  if (!text || !tokens.length) return [{ text, hit: false }];
  const lower = text.toLowerCase();
  const sorted = [...tokens].map(t => t.toLowerCase()).filter(Boolean).sort((a, b) => b.length - a.length);
  if (!sorted.length) return [{ text, hit: false }];
  const segments: Array<{ text: string; hit: boolean }> = [];
  let i = 0, plainStart = 0;
  while (i < text.length) {
    let matchedLen = 0;
    for (const token of sorted) {
      if (lower.startsWith(token, i)) { matchedLen = token.length; break; }
    }
    if (matchedLen > 0) {
      if (i > plainStart) segments.push({ text: text.slice(plainStart, i), hit: false });
      segments.push({ text: text.slice(i, i + matchedLen), hit: true });
      i += matchedLen;
      plainStart = i;
    } else {
      i++;
    }
  }
  if (plainStart < text.length) segments.push({ text: text.slice(plainStart), hit: false });
  return segments;
}
