import { describe, expect, it, vi } from "vitest";
import { mount } from "@vue/test-utils";
import { defineComponent, nextTick } from "vue";
import InsertEditorHost from "./InsertEditorHost.vue";
import { parseInsertAt, type InsertSnapshot } from "../sqlInsert";
import type { InsertEditorOpenRequest } from "../insertEditor";

const activate = vi.fn();
const Panel = defineComponent({ name: "InsertValuesPanel", props: ["request", "sourceVersion", "released"],
  setup(_props, { expose }) { expose({ activate, closeTransient: vi.fn() }); return () => null; } });
const sql = "INSERT INTO t(a) VALUES(1); INSERT INTO t(a) VALUES(2)";
function request(offset: number, modelKey = "model-1"): InsertEditorOpenRequest {
  const snapshot: InsertSnapshot = { modelKey, versionId: 1, offset, sql, statement: parseInsertAt(sql, offset, "mysql")! };
  return { snapshot, providerId: "mysql", editorId: modelKey, connectionDisplay: "DEV", x: 10, y: 20,
    read: vi.fn(() => snapshot), apply: vi.fn(), dispose: vi.fn() };
}
describe("INSERT panel identity and source lifecycle", () => {
  it("activates an existing statement and disposes the unused source anchor", async () => {
    const wrapper = mount(InsertEditorHost, { props: { opacity: 100 }, global: { stubs: { InsertValuesPanel: Panel } } });
    const first = request(0); wrapper.vm.open(first); await nextTick();
    const duplicate = request(0); wrapper.vm.open(duplicate); await nextTick();
    expect(wrapper.findAllComponents(Panel)).toHaveLength(1);
    expect(activate).toHaveBeenCalledWith(10, 20);
    expect(duplicate.dispose).toHaveBeenCalledOnce();
    wrapper.unmount(); expect(first.dispose).toHaveBeenCalledOnce();
  });
  it("keeps same-table statements distinct and invalidates only their own source model", async () => {
    const wrapper = mount(InsertEditorHost, { props: { opacity: 100 }, global: { stubs: { InsertValuesPanel: Panel } } });
    wrapper.vm.open(request(0)); wrapper.vm.open(request(sql.lastIndexOf("INSERT"))); wrapper.vm.open(request(0, "model-2"));
    await nextTick();
    expect(wrapper.findAllComponents(Panel)).toHaveLength(3);
    wrapper.vm.sourceChanged("model-1", 2); wrapper.vm.sourceReleased("model-1"); await nextTick();
    const panels = wrapper.findAllComponents(Panel);
    expect(panels.map(panel => panel.props("sourceVersion"))).toEqual([2, 2, 1]);
    expect(panels.map(panel => panel.props("released"))).toEqual([true, true, false]);
    wrapper.unmount();
  });
});
