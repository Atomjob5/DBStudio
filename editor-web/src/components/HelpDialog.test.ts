import { afterEach, describe, expect, it } from "vitest";
import { nextTick } from "vue";
import { enableAutoUnmount, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import HelpDialog from "./HelpDialog.vue";

enableAutoUnmount(afterEach);

describe("HelpDialog", () => {
  it("pre-selects initialVersion when opened from an upgrade prompt and resets on normal open", async () => {
    const wrapper = mount(HelpDialog, {
      attachTo: document.body,
      props: { modelValue: true, initialVersion: "v1.5.6" },
      global: { plugins: [ElementPlus] }
    });
    await nextTick();

    const versionSelect = () => document.body.querySelector('select[aria-label="筛选功能版本"]') as HTMLSelectElement;
    expect(Array.from(versionSelect().options).map(option => option.textContent)).toEqual([
      "全部版本",
      "v1.5.6",
      "v1.5.4",
      "v1.5.3",
      "v1.5.1",
      "v1.5.0",
      "v1.1.1",
      "v1.1.0",
      "v1.0.0"
    ]);
    expect(versionSelect().value).toBe("v1.5.6");
    expect(document.body.querySelectorAll(".help-reader li.matched").length).toBeGreaterThan(0);

    versionSelect().value = "v1.5.1";
    versionSelect().dispatchEvent(new Event("change"));
    await nextTick();
    expect(Array.from(document.body.querySelectorAll(".help-outline button")).map(button => button.textContent?.trim()))
      .toEqual(["帮助中心", "执行摘要"]);
    expect(document.body.querySelector(".help-reader h2")?.textContent).toBe("帮助中心");
    expect(document.body.querySelector(".help-reader li.matched")?.textContent).toContain("查看新增功能");

    await wrapper.setProps({ modelValue: false, initialVersion: "" });
    await nextTick();
    await wrapper.setProps({ modelValue: true, initialVersion: "" });
    await nextTick();

    expect(versionSelect().value).toBe("");
    expect(document.body.querySelector(".help-reader h2")?.textContent).toBe("工作空间");
  });
});
