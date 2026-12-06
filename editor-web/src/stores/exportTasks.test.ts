import { createPinia, setActivePinia } from "pinia";
import { beforeEach, describe, expect, it } from "vitest";
import {
  formatExportBadge,
  formatExportBytes,
  formatExportDuration,
  useExportTasksStore
} from "./exportTasks";
import {
  activeDrawerNotifications,
  clearAllNotifications,
  historyDrawerNotifications,
  notify,
  resetNotifications
} from "../notifications";

describe("exportTasks store and pinned notifications", () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    resetNotifications();
  });

  it("tracks running, packing, completed, and failed export lifecycles", () => {
    const store = useExportTasksStore();
    store.registerStarted({
      taskId: "t1",
      filename: "dbstudio-full-result.xlsx",
      format: "excel",
      scope: "full",
      connectionName: "OB_PROD_ORACLE",
      startedAt: 1_000
    });
    expect(store.activeTasks).toHaveLength(1);

    store.updateProgress({
      taskId: "t1",
      filename: "dbstudio-full-result.xlsx",
      format: "excel",
      scope: "full",
      phase: "streaming",
      rows: 1_120_000,
      sheetCount: 2,
      percent: -1,
      rowsPerSecond: 18_500,
      elapsedMs: 65_000
    });
    expect(store.tasks.t1.sheetCount).toBe(2);
    expect(store.tasks.t1.rows).toBe(1_120_000);

    store.markCompleted({
      taskId: "t1",
      filename: "dbstudio-full-result.xlsx",
      format: "excel",
      scope: "full",
      rows: 1_480_000,
      sheetCount: 2,
      fileSize: 90_596_966,
      elapsedMs: 148_000,
      expiresAt: Date.now() + 1_800_000,
      downloadUrl: "/api/v1/workspaces/w1/result-exports/tasks/t1/download"
    });
    expect(store.activeTasks).toHaveLength(0);
    expect(store.tasks.t1.state).toBe("completed");
    expect(store.tasks.t1.percent).toBe(100);
  });

  it("formats badges, bytes, and durations cleanly", () => {
    expect(formatExportBadge("excel", "result.xlsx")).toBe("Excel");
    expect(formatExportBadge("csv", "results.zip")).toBe("ZIP");
    expect(formatExportBadge("sql", "result.sql")).toBe("SQL");
    expect(formatExportBytes(512)).toBe("512 B");
    expect(formatExportBytes(1024 * 1024 * 12.5)).toBe("12.5 MB");
    expect(formatExportDuration(65_000)).toBe("01:05");
  });

  it("keeps pinned active export notifications when clearing history", () => {
    notify.upsertStatus({
      id: "export:t-running",
      title: "dbstudio-full-result.xlsx",
      badge: "Excel",
      message: "正在流式读取…",
      tone: "running",
      pinnedActive: true,
      dismissible: false
    });
    notify.success("普通历史通知", { persist: true });

    expect(activeDrawerNotifications.value).toHaveLength(1);
    expect(historyDrawerNotifications.value).toHaveLength(1);

    clearAllNotifications();
    expect(activeDrawerNotifications.value).toHaveLength(1);
    expect(historyDrawerNotifications.value).toHaveLength(0);
  });
});
