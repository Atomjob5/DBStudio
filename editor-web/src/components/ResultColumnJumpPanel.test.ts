import { afterEach, describe, expect, it } from "vitest";
import { enableAutoUnmount, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultColumnJumpPanel from "./ResultColumnJumpPanel.vue";
import { resultColumnOptions } from "../columnFilter";

enableAutoUnmount(afterEach);
const columns = resultColumnOptions(["id", "name", "name"]);
columns[1].name = "customer_name";
columns[1].remarks = "客户名称";
columns[2].remarks = "商品名称";

describe("ResultColumnJumpPanel", () => {
  it("searches labels, source names and comments and preserves queries when choosing duplicate columns", async () => {
    const wrapper = mount(ResultColumnJumpPanel, {
      props: { columns, query: "NAME", pinned: false }, global: { plugins: [ElementPlus] }
    });
    expect(wrapper.findAll(".column-jump-item").map(item => item.text())).toEqual(["name#2客户名称", "name#3商品名称"]);
    await wrapper.get('[data-column-index="2"]').trigger("click");
    expect(wrapper.emitted("jump")).toEqual([[2]]);
    expect(wrapper.emitted("update:query")).toBeUndefined();
    expect(wrapper.get("input").element.value).toBe("NAME");
    expect(wrapper.get('[aria-label="固定跳转列面板"] svg').attributes("data-icon")).toBe("pin");
    await wrapper.setProps({ pinned: true });
    expect(wrapper.get('[aria-label="固定跳转列面板"] svg').attributes("data-icon")).toBe("unpin");
    await wrapper.setProps({ query: "CUSTOMER" });
    expect(wrapper.findAll(".column-jump-item")).toHaveLength(1);
    await wrapper.setProps({ query: "商品" });
    expect(wrapper.get(".column-jump-item").attributes("data-column-index")).toBe("2");
    await wrapper.setProps({ query: "missing" });
    expect(wrapper.get('[role="status"]').text()).toBe("没有匹配的列");
    await wrapper.get("input").trigger("keydown", { key: "Enter" });
    expect(wrapper.emitted("jump")).toHaveLength(1);
  });

  it("focuses the search on request, wraps keyboard selection, isolates keys and preserves search after Enter and Escape", async () => {
    const wrapper = mount(ResultColumnJumpPanel, {
      props: { columns, query: "name", pinned: true }, attachTo: document.body, global: { plugins: [ElementPlus] }
    });
    const input = wrapper.get("input");
    expect(document.activeElement).not.toBe(input.element);
    wrapper.vm.focusSearch();
    expect(document.activeElement).toBe(input.element);
    await input.trigger("keydown", { key: "ArrowUp" });
    expect(wrapper.get(".column-jump-item.active").attributes("data-column-index")).toBe("2");
    await input.trigger("keydown", { key: "Enter" });
    expect(wrapper.emitted("jump")).toEqual([[2]]);
    expect(input.element.value).toBe("name");
    await input.trigger("keydown", { key: "ArrowDown" });
    expect(wrapper.get(".column-jump-item.active").attributes("data-column-index")).toBe("1");
    await input.trigger("keydown", { key: "Enter", isComposing: true });
    expect(wrapper.emitted("jump")).toHaveLength(1);
    await wrapper.get('[aria-label="固定跳转列面板"]').trigger("click");
    expect(wrapper.emitted("update:pinned")).toEqual([[false]]);
    await input.trigger("keydown", { key: "Escape" });
    expect(wrapper.emitted("close")).toHaveLength(1);
    expect(wrapper.emitted("update:query")).toBeUndefined();
  });
});
