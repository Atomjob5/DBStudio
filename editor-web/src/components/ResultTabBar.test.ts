import { afterEach, describe, expect, it, vi } from "vitest";
import { enableAutoUnmount, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultTabBar from "./ResultTabBar.vue";
import type { ResultTabDescriptor } from "../resultTabs";
import type { QueryExecutionState } from "../types";

enableAutoUnmount(afterEach);

function makeTabs(count: number): ResultTabDescriptor[] {
  const execution: QueryExecutionState = {
    executionId: "exec-1",
    editorId: "editor-1",
    results: [],
    busy: false,
    cancelled: false,
    failed: false,
    durationMs: 10
  };
  return Array.from({ length: count }, (_, index) => ({
    key: index === 0 ? "exec-1" : `exec-1:${index}`,
    label: `结果 ${index + 1}`,
    closable: index === count - 1,
    kind: "result",
    execution
  }));
}

describe("ResultTabBar", () => {
  it("renders all tabs without virtualizing and uses at most one ResizeObserver regardless of tab count", async () => {
    const observed: Element[] = [];
    const originalResizeObserver = globalThis.ResizeObserver;
    class MockResizeObserver {
      observe(target: Element) { observed.push(target); }
      unobserve() { /* noop */ }
      disconnect() { /* noop */ }
    }
    vi.stubGlobal("ResizeObserver", MockResizeObserver);
    try {
      const wrapper = mount(ResultTabBar, {
        props: { tabs: makeTabs(100), modelValue: "exec-1" },
        global: { plugins: [ElementPlus] }
      });

      expect(wrapper.findAll('[role="tab"]')).toHaveLength(100);
      expect(observed).toHaveLength(1);

      // Growing to 1000 tabs must not create per-tab ResizeObservers
      await wrapper.setProps({ tabs: makeTabs(1000) });
      expect(wrapper.findAll('[role="tab"]')).toHaveLength(1000);
      expect(observed).toHaveLength(1);

      await wrapper.findAll('[role="tab"]')[2].trigger("click");
      expect(wrapper.emitted("update:modelValue")).toEqual([["exec-1:2"]]);
      expect(wrapper.emitted("tab-click")).toEqual([["exec-1:2"]]);

      await wrapper.get(".is-icon-close").trigger("click");
      expect(wrapper.emitted("tab-remove")).toEqual([["exec-1:999"]]);
    } finally {
      vi.stubGlobal("ResizeObserver", originalResizeObserver);
    }
  });
});
