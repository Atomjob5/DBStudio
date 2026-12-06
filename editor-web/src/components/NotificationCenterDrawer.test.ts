import { afterEach, describe, expect, it, vi } from "vitest";
import { enableAutoUnmount, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import NotificationCenterDrawer from "./NotificationCenterDrawer.vue";
import { drawerNotifications, notify, resetNotifications } from "../notifications";

enableAutoUnmount(afterEach);

describe("NotificationCenterDrawer", () => {
  afterEach(() => {
    vi.useRealTimers();
    resetNotifications();
    document.body.innerHTML = "";
  });

  it("renders a single iOS time-grouped stream, marks all read, closes individual cards, and clears all", async () => {
    vi.useFakeTimers();
    const base = new Date(2026, 10, 25, 12, 0, 0).getTime();
    vi.setSystemTime(base - 20 * 60_000);
    notify.warning("20 分钟前的警告", { title: "早间告警", toast: false });

    vi.setSystemTime(base);
    notify.syncStatuses([
      { id: "system:session", label: "数据库会话", message: "链接正常 · 自动提交关闭", tone: "success" }
    ]);
    const actionClick = vi.fn();
    notify.error("执行超时", {
      title: "后台查询",
      action: { label: "查看结果", onClick: actionClick }
    });

    const wrapper = mount(NotificationCenterDrawer, {
      props: { modelValue: true },
      global: { plugins: [ElementPlus], stubs: { teleport: true } }
    });
    await wrapper.vm.$nextTick();

    const groups = wrapper.findAll(".notification-group");
    expect(groups.map((group) => group.get(".notification-group__title").text())).toEqual(["刚刚", "今天较早"]);
    expect(wrapper.get(".notification-drawer__unread-pill").text()).toContain("2 条未读");

    // Clicking action invokes handler, marks read, and requests closing drawer
    await wrapper.get(".notification-card__action").trigger("click");
    expect(actionClick).toHaveBeenCalledTimes(1);
    expect(wrapper.emitted("update:modelValue")?.at(-1)).toEqual([false]);
    expect(wrapper.get(".notification-drawer__unread-pill").text()).toContain("1 条未读");

    // Manual close removes individual card
    await wrapper.get('.notification-card[data-notification-id="system:session"] .notification-card__close').trigger("click");
    expect(wrapper.find('[data-notification-id="system:session"]').exists()).toBe(false);

    // 全部已读 clears unread dot & badge
    await wrapper.get(".notification-drawer__mark-read").trigger("click");
    expect(wrapper.find(".notification-drawer__unread-pill").exists()).toBe(false);
    expect(wrapper.find(".notification-card__unread-dot").exists()).toBe(false);
    expect(drawerNotifications.value.length).toBeGreaterThan(0);

    // 清空 shows empty state
    await wrapper.get(".notification-drawer__clear").trigger("click");
    expect(wrapper.find(".notification-drawer__empty").text()).toContain("暂无通知");
  });

  it("clamps long messages with expand/collapse toggle and renders full title tooltips", async () => {
    const longError = "ORA-02292: integrity constraint violated\nLine 2: DELETE FROM orders\nLine 3: WHERE batch_date < DATE '2026-11-01'\nLine 4: Connection prod-oracle\nLine 5: Child table order_items";
    notify.error(longError, {
      title: "[monthly_settlement_reconcile_prod.sql]执行失败",
      footnote: "生产环境-核心订单主库 (MySQL 8.0) · 完整导出"
    });

    const wrapper = mount(NotificationCenterDrawer, {
      props: { modelValue: true },
      global: { plugins: [ElementPlus], stubs: { teleport: true } }
    });
    await wrapper.vm.$nextTick();

    expect(wrapper.get(".notification-card__title").attributes("title")).toBe("[monthly_settlement_reconcile_prod.sql]执行失败");
    expect(wrapper.get(".notification-card__footnote").attributes("title")).toBe("生产环境-核心订单主库 (MySQL 8.0) · 完整导出");
    expect(wrapper.get(".notification-card__message").classes()).toContain("is-clamped");
    expect(wrapper.get(".notification-card__expand").text()).toBe("展开全部");

    await wrapper.get(".notification-card__expand").trigger("click");
    expect(wrapper.get(".notification-card__message").classes()).not.toContain("is-clamped");
    expect(wrapper.get(".notification-card__expand").text()).toBe("收起");
  });

  it("clamps long detail text on error status cards with expand/collapse toggle", async () => {
    const longDetail = "Line 1: Export failed\nLine 2: SQL error\nLine 3: Table lock timeout\nLine 4: Session #1024\nLine 5: Rolled back";
    notify.upsertStatus({
      id: "export:failed-1",
      title: "orders_20261206.xlsx",
      badge: "Excel",
      message: "导出失败",
      detail: longDetail,
      tone: "error",
      priority: "important",
      read: false,
      toast: false
    });

    const wrapper = mount(NotificationCenterDrawer, {
      props: { modelValue: true },
      global: { plugins: [ElementPlus], stubs: { teleport: true } }
    });
    await wrapper.vm.$nextTick();

    expect(wrapper.get(".notification-card__detail").classes()).toContain("is-clamped");
    expect(wrapper.get(".notification-card__expand").text()).toBe("展开全部");

    await wrapper.get(".notification-card__expand").trigger("click");
    expect(wrapper.get(".notification-card__detail").classes()).not.toContain("is-clamped");
    expect(wrapper.get(".notification-card__expand").text()).toBe("收起");
  });
});
