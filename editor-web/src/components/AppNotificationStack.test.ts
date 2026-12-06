import { afterEach, describe, expect, it, vi } from "vitest";
import { enableAutoUnmount, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import AppNotificationStack from "./AppNotificationStack.vue";
import { notify, resetNotifications } from "../notifications";

enableAutoUnmount(afterEach);

describe("AppNotificationStack", () => {
  afterEach(() => {
    vi.useRealTimers();
    resetNotifications();
  });

  it("spawns floating +1 bubbles instead of inline ×N badge on repeated warnings/errors", async () => {
    vi.useFakeTimers();
    const wrapper = mount(AppNotificationStack, {
      global: { plugins: [ElementPlus] }
    });

    notify.warning("结果中有尚未应用的本地草稿，请先点击“应用更改”");
    await wrapper.vm.$nextTick();

    expect(wrapper.find(".app-toast-card__header").exists()).toBe(false);
    expect(wrapper.find(".app-toast-card__count").exists()).toBe(false);
    expect(wrapper.findAll(".app-toast-card__bubble")).toHaveLength(0);

    // Repeat 3 more times
    notify.warning("结果中有尚未应用的本地草稿，请先点击“应用更改”");
    await wrapper.vm.$nextTick();
    notify.warning("结果中有尚未应用的本地草稿，请先点击“应用更改”");
    await wrapper.vm.$nextTick();
    notify.warning("结果中有尚未应用的本地草稿，请先点击“应用更改”");
    await wrapper.vm.$nextTick();

    expect(wrapper.find(".app-toast-card__header").exists()).toBe(false);
    expect(wrapper.find(".app-toast-card__count").exists()).toBe(false);
    const bubbles = wrapper.findAll(".app-toast-card__bubble");
    expect(bubbles).toHaveLength(3);
    expect(bubbles.every((bubble) => bubble.text() === "+1")).toBe(true);
    expect(wrapper.get(".app-toast-card__sr-only").text()).toContain("已重复 4 次");

    // animationend on the bubble track removes a single bubble immediately
    const tracks = wrapper.findAll(".app-toast-card__bubble-track");
    await tracks[0].trigger("animationend");
    expect(wrapper.findAll(".app-toast-card__bubble")).toHaveLength(2);

    // Remaining bubbles clean up after lifetime fallback
    vi.advanceTimersByTime(1_800);
    await wrapper.vm.$nextTick();
    expect(wrapper.findAll(".app-toast-card__bubble")).toHaveLength(0);
  });

  it("caps concurrent +1 bubbles per toast during rapid bursts and works for transient toasts", async () => {
    vi.useFakeTimers();
    const wrapper = mount(AppNotificationStack, {
      global: { plugins: [ElementPlus] }
    });

    notify.success("已复制");
    await wrapper.vm.$nextTick();
    for (let i = 0; i < 10; i += 1) {
      notify.success("已复制");
      await wrapper.vm.$nextTick();
    }

    expect(wrapper.find(".app-toast-card__count").exists()).toBe(false);
    expect(wrapper.findAll(".app-toast-card__bubble")).toHaveLength(8);

    vi.advanceTimersByTime(1_800);
    await wrapper.vm.$nextTick();
    expect(wrapper.findAll(".app-toast-card__bubble")).toHaveLength(0);
  });
});
