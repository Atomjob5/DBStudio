import { describe, expect, it } from "vitest";
import { mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultDataContextMenu from "./ResultDataContextMenu.vue";

function mountMenu(mode: "cells" | "rows") {
  return mount(ResultDataContextMenu, {
    props: {
      visible: true,
      x: 20,
      y: 30,
      mode,
      canIn: true,
      canSelect: true,
      canEquals: true,
      canInsert: true,
      canUpdate: true,
      canDelete: true,
      canCompare: false,
      canSum: false,
    },
    global: {
      plugins: [ElementPlus],
      stubs: {
        teleport: true,
      },
    },
  });
}

describe("ResultDataContextMenu", () => {
  it("renders raw and escaped copy options in cells mode and emits escaped commands", async () => {
    const wrapper = mountMenu("cells");

    expect(wrapper.text()).toContain("复制数据");
    expect(wrapper.text()).toContain("复制数据（转义）");
    expect(wrapper.text()).toContain("复制列名和数据");
    expect(wrapper.text()).toContain("复制列名和数据（转义）");

    const menu = wrapper.findComponent({ name: "ElMenu" });
    menu.vm.$emit("select", "copy-data-escaped");
    menu.vm.$emit("select", "copy-all-escaped");
    await wrapper.vm.$nextTick();

    expect(wrapper.emitted("command")).toEqual([
      ["copy-data-escaped"],
      ["copy-all-escaped"],
    ]);
  });

  it("renders raw and escaped row copy options in rows mode and emits copy-data-escaped", async () => {
    const wrapper = mountMenu("rows");

    expect(wrapper.text()).toContain("复制数据");
    expect(wrapper.text()).toContain("复制数据（转义）");
    expect(wrapper.text()).not.toContain("复制列名和数据");

    const menu = wrapper.findComponent({ name: "ElMenu" });
    menu.vm.$emit("select", "copy-data-escaped");
    await wrapper.vm.$nextTick();

    expect(wrapper.emitted("command")).toEqual([["copy-data-escaped"]]);
  });
});
