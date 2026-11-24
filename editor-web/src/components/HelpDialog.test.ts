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
      props: { modelValue: true, initialVersion: "v1.5" },
      global: { plugins: [ElementPlus] }
    });
    await nextTick();

    const versionSelect = () => document.body.querySelector('select[aria-label="筛选功能版本"]') as HTMLSelectElement;
    expect(versionSelect().value).toBe("v1.5");
    expect(document.body.querySelectorAll(".help-reader li.matched").length).toBeGreaterThan(0);

    await wrapper.setProps({ modelValue: false, initialVersion: "" });
    await nextTick();
    await wrapper.setProps({ modelValue: true, initialVersion: "" });
    await nextTick();

    expect(versionSelect().value).toBe("");
    expect(document.body.querySelector(".help-reader h2")?.textContent).toBe("工作空间");
  });
});
