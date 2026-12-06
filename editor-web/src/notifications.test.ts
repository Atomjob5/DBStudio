import { afterEach, describe, expect, it, vi } from "vitest";
import {
  clearAllNotifications,
  dismissNotification,
  dismissNotificationToast,
  drawerNotifications,
  formatNotificationTime,
  getNotificationTimeGroup,
  groupNotificationsByTime,
  highestUnreadNotificationSeverity,
  markAllNotificationsRead,
  notificationDrawerOpen,
  notify,
  pauseToastTimer,
  resetNotifications,
  resumeToastTimer,
  setNotificationDrawerOpen,
  unreadNotificationCount,
  visibleToastNotifications,
  type NotificationRecord
} from "./notifications";

describe("unified notifications store", () => {
  afterEach(() => {
    vi.useRealTimers();
    resetNotifications();
  });

  it("applies 3-tier defaults: transient auto-dismisses without persisting, warning tucks unread, error stays pinned", () => {
    vi.useFakeTimers();
    notify.success("已复制 SQL");
    expect(visibleToastNotifications.value).toHaveLength(1);
    expect(visibleToastNotifications.value[0]).toMatchObject({
      priority: "transient",
      persist: false,
      read: true
    });
    expect(drawerNotifications.value).toHaveLength(0);
    expect(unreadNotificationCount.value).toBe(0);

    vi.advanceTimersByTime(3_000);
    expect(visibleToastNotifications.value).toHaveLength(0);
    expect(drawerNotifications.value).toHaveLength(0);

    notify.warning("无 WHERE 子句提醒");
    expect(visibleToastNotifications.value).toHaveLength(1);
    expect(drawerNotifications.value).toHaveLength(1);
    expect(unreadNotificationCount.value).toBe(1);
    expect(highestUnreadNotificationSeverity.value).toBe("warning");

    // Auto-expiry hides floating toast while keeping unread state in drawer
    vi.advanceTimersByTime(5_000);
    expect(visibleToastNotifications.value).toHaveLength(0);
    expect(drawerNotifications.value).toHaveLength(1);
    expect(drawerNotifications.value[0].read).toBe(false);
    expect(unreadNotificationCount.value).toBe(1);

    notify.error("执行失败：表不存在", { title: "查询错误" });
    expect(visibleToastNotifications.value).toHaveLength(1);
    expect(visibleToastNotifications.value[0].priority).toBe("important");
    expect(highestUnreadNotificationSeverity.value).toBe("error");
    vi.advanceTimersByTime(60_000);
    expect(visibleToastNotifications.value).toHaveLength(1);
    expect(unreadNotificationCount.value).toBe(2);
  });

  it("merges duplicate transient toasts within 2.5s and resets timer", () => {
    vi.useFakeTimers();
    const firstId = notify.success("已复制");
    vi.advanceTimersByTime(1_500);
    const secondId = notify.success("已复制");

    expect(secondId).toBe(firstId);
    expect(visibleToastNotifications.value).toHaveLength(1);
    expect(visibleToastNotifications.value[0].count).toBe(2);

    vi.advanceTimersByTime(2_000);
    expect(visibleToastNotifications.value).toHaveLength(1);
    vi.advanceTimersByTime(1_000);
    expect(visibleToastNotifications.value).toHaveLength(0);
  });

  it("pauses and resumes toast timers on hover and while drawer is open", () => {
    vi.useFakeTimers();
    const id = notify.warning("连接超时预警");
    vi.advanceTimersByTime(2_000);
    pauseToastTimer(id);
    vi.advanceTimersByTime(10_000);
    expect(visibleToastNotifications.value).toHaveLength(1);

    resumeToastTimer(id);
    vi.advanceTimersByTime(2_999);
    expect(visibleToastNotifications.value).toHaveLength(1);
    vi.advanceTimersByTime(1);
    expect(visibleToastNotifications.value).toHaveLength(0);

    const secondId = notify.success("文件已保存");
    setNotificationDrawerOpen(true);
    expect(notificationDrawerOpen.value).toBe(true);
    vi.advanceTimersByTime(10_000);
    expect(visibleToastNotifications.value.some((item) => item.id === secondId)).toBe(true);

    setNotificationDrawerOpen(false);
    vi.advanceTimersByTime(3_000);
    expect(visibleToastNotifications.value).toHaveLength(0);
  });

  it("caps visible floating toasts at 3 and preserves persisted overflow in drawer", () => {
    notify.warning("警告 1");
    notify.warning("警告 2");
    notify.warning("警告 3");
    notify.warning("警告 4");

    expect(visibleToastNotifications.value.map((item) => item.message)).toEqual([
      "警告 4",
      "警告 3",
      "警告 2"
    ]);
    expect(drawerNotifications.value).toHaveLength(4);
    expect(unreadNotificationCount.value).toBe(4);
  });

  it("caps persisted event history at 50 items, evicting oldest read items first", () => {
    for (let i = 1; i <= 50; i += 1) {
      const id = notify.warning(`消息 ${i}`, { toast: false, read: i === 25 });
      expect(id).toBeTruthy();
    }
    notify.warning("消息 51", { toast: false });
    expect(drawerNotifications.value).toHaveLength(50);
    expect(drawerNotifications.value.some((item) => item.message === "消息 25")).toBe(false);
    expect(drawerNotifications.value.some((item) => item.message === "消息 51")).toBe(true);
  });

  it("marks manually closed persisted toast as read while keeping it in drawer, and markAllNotificationsRead clears unread and toasts", () => {
    const warnId = notify.warning("一般警告");
    const errId = notify.error("严重错误");
    expect(unreadNotificationCount.value).toBe(2);

    dismissNotificationToast(warnId);
    expect(drawerNotifications.value.find((item) => item.id === warnId)?.read).toBe(true);
    expect(unreadNotificationCount.value).toBe(1);
    expect(visibleToastNotifications.value.map((item) => item.id)).toEqual([errId]);

    markAllNotificationsRead();
    expect(unreadNotificationCount.value).toBe(0);
    expect(highestUnreadNotificationSeverity.value).toBeNull();
    expect(visibleToastNotifications.value).toHaveLength(0);
    expect(drawerNotifications.value).toHaveLength(2);
  });

  it("groups notifications into iOS-style time buckets and formats timestamps cleanly", () => {
    const now = new Date(2026, 10, 25, 14, 30, 0).getTime();
    const recentTs = now - 2 * 60_000;
    const earlierTodayTs = new Date(2026, 10, 25, 8, 5, 0).getTime();
    const yesterdayTs = new Date(2026, 10, 24, 19, 45, 0).getTime();
    const earlierTs = new Date(2026, 10, 20, 10, 0, 0).getTime();
    const prevYearTs = new Date(2025, 5, 1, 9, 0, 0).getTime();

    expect(getNotificationTimeGroup(recentTs, now)).toBe("recent");
    expect(getNotificationTimeGroup(earlierTodayTs, now)).toBe("earlier_today");
    expect(getNotificationTimeGroup(yesterdayTs, now)).toBe("yesterday");
    expect(getNotificationTimeGroup(earlierTs, now)).toBe("earlier");

    expect(formatNotificationTime(now - 20_000, now)).toBe("刚刚");
    expect(formatNotificationTime(recentTs, now)).toBe("2 分钟前");
    expect(formatNotificationTime(earlierTodayTs, now)).toBe("08:05");
    expect(formatNotificationTime(yesterdayTs, now)).toBe("昨天 19:45");
    expect(formatNotificationTime(earlierTs, now)).toBe("11/20 10:00");
    expect(formatNotificationTime(prevYearTs, now)).toBe("2025/06/01");

    const mk = (id: string, updatedAt: number): NotificationRecord => ({
      id,
      message: id,
      tone: "info",
      priority: "normal",
      persist: true,
      read: true,
      toastVisible: false,
      createdAt: updatedAt,
      updatedAt,
      count: 1,
      durationMs: 0,
      source: "event"
    });
    const groups = groupNotificationsByTime(
      [mk("old", earlierTs), mk("rec", recentTs), mk("yest", yesterdayTs), mk("today", earlierTodayTs)],
      now
    );
    expect(groups.map((g) => g.label)).toEqual(["刚刚", "今天较早", "昨天", "更早"]);
  });

  it("syncs status items in single stream, remembers dismissed snapshot until state/message changes, and clears all cleanly", () => {
    const onDismiss = vi.fn();
    notify.syncStatuses([
      { id: "system:session", label: "数据库会话", message: "链接正常 · 自动提交关闭", tone: "success" },
      { id: "completion:env1", label: "SQL补全", message: "加载失败", tone: "error", onDismiss }
    ]);
    expect(drawerNotifications.value).toHaveLength(2);
    expect(visibleToastNotifications.value.map((i) => i.id)).toEqual(["completion:env1"]);
    expect(unreadNotificationCount.value).toBe(1);

    dismissNotification("system:session");
    expect(drawerNotifications.value.some((i) => i.id === "system:session")).toBe(false);

    // Same snapshot remains dismissed on re-sync
    notify.syncStatuses([
      { id: "system:session", label: "数据库会话", message: "链接正常 · 自动提交关闭", tone: "success" },
      { id: "completion:env1", label: "SQL补全", message: "加载失败", tone: "error", onDismiss }
    ]);
    expect(drawerNotifications.value.some((i) => i.id === "system:session")).toBe(false);

    // Snapshot changes -> reappears with updated state
    notify.syncStatuses([
      { id: "system:session", label: "数据库会话", message: "链接配置不可用", tone: "error" },
      { id: "completion:env1", label: "SQL补全", message: "加载失败", tone: "error", onDismiss }
    ]);
    expect(drawerNotifications.value.some((i) => i.id === "system:session")).toBe(true);
    expect(unreadNotificationCount.value).toBe(2);

    clearAllNotifications();
    expect(onDismiss).toHaveBeenCalledTimes(1);
    expect(drawerNotifications.value).toHaveLength(0);
    expect(visibleToastNotifications.value).toHaveLength(0);
    expect(unreadNotificationCount.value).toBe(0);
  });

  it("supports transient toastWarning/toastError without persisting to drawer and deduplicates repeated persisted alerts within 10s", () => {
    vi.useFakeTimers();
    notify.toastWarning("请输入主机名");
    notify.toastError("复制失败");
    expect(visibleToastNotifications.value).toHaveLength(2);
    expect(drawerNotifications.value).toHaveLength(0);
    expect(unreadNotificationCount.value).toBe(0);

    vi.advanceTimersByTime(5_000);
    expect(visibleToastNotifications.value).toHaveLength(0);

    const firstId = notify.warning("JDBC 连接已强制断开", { title: "连接中断" });
    vi.advanceTimersByTime(3_000);
    const secondId = notify.warning("JDBC 连接已强制断开", { title: "连接中断" });
    expect(secondId).toBe(firstId);
    expect(drawerNotifications.value).toHaveLength(1);
    expect(drawerNotifications.value[0].count).toBe(2);
  });
});
