import { mount } from "@vue/test-utils";
import { describe, expect, it, vi } from "vitest";

const updateOptionsMock = vi.fn();
const setModelMock = vi.fn();
const disposeEditorMock = vi.fn();
const disposeModelMock = vi.fn();
const focusModifiedMock = vi.fn();
let createdModels: Array<{
  value: string;
  listeners: Array<() => void>;
  getValue: () => string;
  setValue: (next: string) => void;
  onDidChangeContent: (cb: () => void) => { dispose: () => void };
  dispose: () => void;
}> = [];

vi.mock("../monaco", () => ({
  editor: {
    createDiffEditor: vi.fn(() => ({
      setModel: setModelMock,
      updateOptions: updateOptionsMock,
      getModifiedEditor: () => ({ focus: focusModifiedMock }),
      dispose: disposeEditorMock,
    })),
    createModel: vi.fn((initial: string) => {
      const model = {
        value: initial,
        listeners: [] as Array<() => void>,
        getValue() {
          return this.value;
        },
        setValue(next: string) {
          this.value = next;
          this.listeners.forEach((cb) => cb());
        },
        onDidChangeContent(cb: () => void) {
          this.listeners.push(cb);
          return { dispose: vi.fn() };
        },
        dispose: disposeModelMock,
      };
      createdModels.push(model);
      return model;
    }),
  },
}));

vi.mock("monaco-editor/esm/vs/editor/editor.worker?worker", () => ({
  default: class MockWorker {},
}));

import McpSqlDiffPane from "./McpSqlDiffPane.vue";

describe("McpSqlDiffPane", () => {
  it("renders Apple HIG 3-group toolbar, switches side/inline mode, toggles lock editing, and emits actions", async () => {
    createdModels = [];
    updateOptionsMock.mockClear();
    focusModifiedMock.mockClear();

    const wrapper = mount(McpSqlDiffPane, {
      props: {
        theme: "dark",
        diff: {
          sourceEditorId: "ed-1",
          sourceTitle: "orders_query.sql",
          originalSql: "SELECT id FROM orders;",
          modifiedSql: "-- 订单查询\nSELECT id FROM orders;",
          appliedAt: 1700000000000,
        },
      },
    });

    expect(wrapper.text()).toContain("orders_query.sql");
    expect(wrapper.text()).toContain("AI / MCP 修改");
    expect(wrapper.text()).toContain("恢复原稿");
    expect(wrapper.text()).toContain("保留修改");
    expect(wrapper.text()).toContain("原稿");
    expect(wrapper.text()).toContain("MCP 修改后（只读）");

    const lockBtn = wrapper.get('[data-testid="mcp-diff-toggle-lock"]');
    expect(lockBtn.attributes("aria-pressed")).toBe("false");
    expect(lockBtn.text()).toContain("只读");

    await lockBtn.trigger("click");
    expect(lockBtn.attributes("aria-pressed")).toBe("true");
    expect(lockBtn.text()).toContain("编辑中");
    expect(wrapper.text()).toContain("MCP 修改后（可编辑 · 实时同步原标签）");
    expect(updateOptionsMock).toHaveBeenCalledWith({ readOnly: false, originalEditable: false });
    expect(focusModifiedMock).toHaveBeenCalledTimes(1);

    // Simulate user editing the unlocked right-hand modified model
    const modifiedModel = createdModels[1];
    modifiedModel.setValue("-- 订单查询（已微调）\nSELECT id, status FROM orders;");
    await wrapper.vm.$nextTick();
    expect(wrapper.emitted("update:modifiedSql")?.[0]).toEqual([
      "-- 订单查询（已微调）\nSELECT id, status FROM orders;",
    ]);
    expect(wrapper.text()).toContain("AI / MCP 修改 · 已手动微调");

    // Re-lock returns to read-only mode
    await lockBtn.trigger("click");
    expect(lockBtn.attributes("aria-pressed")).toBe("false");
    expect(updateOptionsMock).toHaveBeenCalledWith({ readOnly: true, originalEditable: false });

    await wrapper.get('[data-testid="mcp-diff-mode-inline"]').trigger("click");
    expect(updateOptionsMock).toHaveBeenCalledWith({ renderSideBySide: false });

    await wrapper.get('[data-testid="mcp-diff-goto-source"]').trigger("click");
    expect(wrapper.emitted("gotoSource")).toHaveLength(1);

    await wrapper.get('[data-testid="mcp-diff-revert"]').trigger("click");
    expect(wrapper.emitted("revert")).toHaveLength(1);

    await wrapper.get('[data-testid="mcp-diff-accept"]').trigger("click");
    expect(wrapper.emitted("accept")).toHaveLength(1);

    wrapper.unmount();
    expect(disposeEditorMock).toHaveBeenCalled();
  });
});
