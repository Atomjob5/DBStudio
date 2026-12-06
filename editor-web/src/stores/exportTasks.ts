import { computed, ref } from "vue";
import { defineStore } from "pinia";
import type {
  ResultExportFormat,
  ResultExportRequest,
  ResultExportTaskCancelledEvent,
  ResultExportTaskCompletedEvent,
  ResultExportTaskFailedEvent,
  ResultExportTaskProgressEvent,
  ResultExportTaskStartResponse
} from "../types";

export type ExportTaskState = "running" | "completed" | "cancelled" | "failed";

export interface ExportTaskItem {
  taskId: string;
  filename: string;
  format: ResultExportFormat;
  scope: "visible" | "full";
  connectionName: string;
  targetCount: number;
  state: ExportTaskState;
  phase: "streaming" | "packing";
  rows: number;
  sheetCount: number;
  percent: number;
  rowsPerSecond: number;
  elapsedMs: number;
  fileSize?: number;
  expiresAt?: number;
  downloadUrl?: string;
  errorMessage?: string;
  cancelling?: boolean;
  startedAt: number;
  updatedAt: number;
  request?: ResultExportRequest;
}

export function formatExportBadge(format: ResultExportFormat, filename: string): string {
  if (filename.toLowerCase().endsWith(".zip")) return "ZIP";
  if (format === "excel") return "Excel";
  if (format === "sql") return "SQL";
  return "CSV";
}

export function formatExportRows(rows: number): string {
  return Math.max(0, Math.floor(rows)).toLocaleString("zh-CN");
}

export function formatExportBytes(bytes: number | undefined): string {
  if (bytes === undefined || !Number.isFinite(bytes) || bytes < 0) return "";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export function formatExportDuration(elapsedMs: number): string {
  const totalSec = Math.max(0, Math.floor(elapsedMs / 1000));
  const hours = Math.floor(totalSec / 3600);
  const minutes = Math.floor((totalSec % 3600) / 60);
  const seconds = totalSec % 60;
  const mm = String(minutes).padStart(2, "0");
  const ss = String(seconds).padStart(2, "0");
  return hours > 0 ? `${hours}:${mm}:${ss}` : `${mm}:${ss}`;
}

export const useExportTasksStore = defineStore("exportTasks", () => {
  const tasks = ref<Record<string, ExportTaskItem>>({});

  const activeTasks = computed<ExportTaskItem[]>(() =>
    Object.values(tasks.value)
      .filter((item) => item.state === "running")
      .sort((a, b) => b.startedAt - a.startedAt)
  );

  const allTasks = computed<ExportTaskItem[]>(() =>
    Object.values(tasks.value).sort((a, b) => b.updatedAt - a.updatedAt)
  );

  function registerStarted(info: ResultExportTaskStartResponse, request?: ResultExportRequest): ExportTaskItem {
    const existing = tasks.value[info.taskId];
    const now = Date.now();
    const item: ExportTaskItem = {
      taskId: info.taskId,
      filename: info.filename,
      format: info.format,
      scope: info.scope,
      connectionName: info.connectionName ?? existing?.connectionName ?? "",
      targetCount: info.targetCount ?? existing?.targetCount ?? 1,
      state: existing && existing.state !== "running" ? existing.state : "running",
      phase: existing?.phase ?? "streaming",
      rows: existing?.rows ?? 0,
      sheetCount: existing?.sheetCount ?? 1,
      percent: existing?.percent ?? -1,
      rowsPerSecond: existing?.rowsPerSecond ?? 0,
      elapsedMs: existing?.elapsedMs ?? 0,
      fileSize: existing?.fileSize,
      expiresAt: existing?.expiresAt,
      downloadUrl: existing?.downloadUrl,
      errorMessage: existing?.errorMessage,
      cancelling: existing?.cancelling ?? false,
      startedAt: info.startedAt || existing?.startedAt || now,
      updatedAt: now,
      request: request ?? existing?.request
    };
    tasks.value = { ...tasks.value, [info.taskId]: item };
    return item;
  }

  function updateProgress(event: ResultExportTaskProgressEvent): ExportTaskItem {
    const existing = tasks.value[event.taskId];
    const now = Date.now();
    const item: ExportTaskItem = {
      taskId: event.taskId,
      filename: event.filename || existing?.filename || "result",
      format: event.format || existing?.format || "csv",
      scope: event.scope || existing?.scope || "full",
      connectionName: event.connectionName ?? existing?.connectionName ?? "",
      targetCount: existing?.targetCount ?? 1,
      state: "running",
      phase: event.phase || "streaming",
      rows: event.rows ?? existing?.rows ?? 0,
      sheetCount: Math.max(1, event.sheetCount ?? existing?.sheetCount ?? 1),
      percent: event.percent ?? -1,
      rowsPerSecond: event.rowsPerSecond ?? 0,
      elapsedMs: event.elapsedMs ?? Math.max(0, now - (existing?.startedAt ?? now)),
      cancelling: existing?.cancelling ?? false,
      startedAt: existing?.startedAt ?? now,
      updatedAt: now,
      request: existing?.request
    };
    tasks.value = { ...tasks.value, [event.taskId]: item };
    return item;
  }

  function markCancelling(taskId: string): void {
    const existing = tasks.value[taskId];
    if (!existing || existing.state !== "running") return;
    tasks.value = {
      ...tasks.value,
      [taskId]: { ...existing, cancelling: true, updatedAt: Date.now() }
    };
  }

  function markCompleted(event: ResultExportTaskCompletedEvent): ExportTaskItem {
    const existing = tasks.value[event.taskId];
    const now = Date.now();
    const item: ExportTaskItem = {
      taskId: event.taskId,
      filename: event.filename || existing?.filename || "result",
      format: event.format || existing?.format || "csv",
      scope: event.scope || existing?.scope || "full",
      connectionName: event.connectionName ?? existing?.connectionName ?? "",
      targetCount: existing?.targetCount ?? 1,
      state: "completed",
      phase: "packing",
      rows: event.rows ?? existing?.rows ?? 0,
      sheetCount: Math.max(1, event.sheetCount ?? existing?.sheetCount ?? 1),
      percent: 100,
      rowsPerSecond: 0,
      elapsedMs: event.elapsedMs ?? Math.max(0, now - (existing?.startedAt ?? now)),
      fileSize: event.fileSize,
      expiresAt: event.expiresAt,
      downloadUrl: event.downloadUrl,
      cancelling: false,
      startedAt: existing?.startedAt ?? now,
      updatedAt: now,
      request: existing?.request
    };
    tasks.value = { ...tasks.value, [event.taskId]: item };
    return item;
  }

  function markCancelled(event: ResultExportTaskCancelledEvent): ExportTaskItem {
    const existing = tasks.value[event.taskId];
    const now = Date.now();
    const item: ExportTaskItem = {
      taskId: event.taskId,
      filename: event.filename || existing?.filename || "result",
      format: event.format || existing?.format || "csv",
      scope: event.scope || existing?.scope || "full",
      connectionName: event.connectionName ?? existing?.connectionName ?? "",
      targetCount: existing?.targetCount ?? 1,
      state: "cancelled",
      phase: existing?.phase ?? "streaming",
      rows: event.rows ?? existing?.rows ?? 0,
      sheetCount: existing?.sheetCount ?? 1,
      percent: -1,
      rowsPerSecond: 0,
      elapsedMs: event.elapsedMs ?? Math.max(0, now - (existing?.startedAt ?? now)),
      cancelling: false,
      startedAt: existing?.startedAt ?? now,
      updatedAt: now,
      request: existing?.request
    };
    tasks.value = { ...tasks.value, [event.taskId]: item };
    return item;
  }

  function markFailed(event: ResultExportTaskFailedEvent): ExportTaskItem {
    const existing = tasks.value[event.taskId];
    const now = Date.now();
    const item: ExportTaskItem = {
      taskId: event.taskId,
      filename: event.filename || existing?.filename || "result",
      format: event.format || existing?.format || "csv",
      scope: event.scope || existing?.scope || "full",
      connectionName: event.connectionName ?? existing?.connectionName ?? "",
      targetCount: existing?.targetCount ?? 1,
      state: "failed",
      phase: existing?.phase ?? "streaming",
      rows: event.rows ?? existing?.rows ?? 0,
      sheetCount: existing?.sheetCount ?? 1,
      percent: -1,
      rowsPerSecond: 0,
      elapsedMs: event.elapsedMs ?? Math.max(0, now - (existing?.startedAt ?? now)),
      errorMessage: event.message || "导出失败",
      cancelling: false,
      startedAt: existing?.startedAt ?? now,
      updatedAt: now,
      request: existing?.request
    };
    tasks.value = { ...tasks.value, [event.taskId]: item };
    return item;
  }

  function remove(taskId: string): void {
    const { [taskId]: _removed, ...rest } = tasks.value;
    tasks.value = rest;
  }

  function clear(): void {
    tasks.value = {};
  }

  return {
    tasks,
    activeTasks,
    allTasks,
    registerStarted,
    updateProgress,
    markCancelling,
    markCompleted,
    markCancelled,
    markFailed,
    remove,
    clear
  };
});
