import { afterEach, describe, expect, it } from "vitest";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import { defineComponent, ref } from "vue";
import ElementPlus from "element-plus";
import { CloseIcon, FormatSqlIcon, HidePasswordIcon, JumpColumnIcon, ShowPasswordIcon, SqlUppercaseIcon } from "./index";

enableAutoUnmount(afterEach);

describe("application SVG icons", () => {
  it("inherits control sizing and color, forwards attributes, and stays decorative by default", async () => {
    const wrapper = mount(SqlUppercaseIcon, { attrs: { class: "toolbar-glyph", "data-test": "uppercase" } });
    expect(wrapper.attributes()).toMatchObject({ width: "1em", height: "1em", stroke: "currentColor",
      "stroke-width": "1.65", "aria-hidden": "true", focusable: "false", "data-test": "uppercase" });
    expect(wrapper.classes()).toContain("db-icon");
    expect(wrapper.classes()).toContain("toolbar-glyph");
    await wrapper.setProps({ size: 22, color: "red", strokeWidth: 1.5 });
    expect(wrapper.attributes()).toMatchObject({ width: "22", height: "22", stroke: "red", "stroke-width": "1.5" });
  });

  it("supports named standalone images without hiding them from assistive technology", () => {
    const wrapper = mount(CloseIcon, { attrs: { "aria-label": "关闭" } });
    expect(wrapper.attributes("aria-hidden")).toBeUndefined();
    expect(wrapper.attributes("role")).toBe("img");
  });

  it("renders hierarchical secondary geometry alongside primary action strokes", () => {
    const format = mount(FormatSqlIcon);
    expect(format.find('[opacity="0.46"]').exists()).toBe(true);
    expect(format.findAll("path").length).toBeGreaterThanOrEqual(2);
    const jump = mount(JumpColumnIcon);
    expect(jump.find('rect[opacity="0.46"]').exists()).toBe(true);
    expect(jump.find("path").exists()).toBe(true);
  });

  it("uses the public dialog and input APIs while preserving close and password behavior", async () => {
    const Fixture = defineComponent({
      components: { HidePasswordIcon, ShowPasswordIcon },
      setup: () => ({ open: ref(true), CloseIcon }),
      template: `<el-dialog v-model="open" title="图标测试" :close-icon="CloseIcon" :teleported="false">
        <el-input model-value="secret" type="password" show-password>
          <template #password-icon="{ visible }"><HidePasswordIcon v-if="visible" /><ShowPasswordIcon v-else /></template>
        </el-input>
      </el-dialog>`
    });
    const wrapper = mount(Fixture, { attachTo: document.body, global: { plugins: [ElementPlus] } });
    await flushPromises();
    expect(wrapper.get("input").attributes("type")).toBe("password");
    await wrapper.get('[data-icon="show-password"]').trigger("click");
    expect(wrapper.get("input").attributes("type")).toBe("text");
    expect(wrapper.find('[data-icon="hide-password"]').exists()).toBe(true);
    expect(wrapper.get(".el-dialog__headerbtn svg").attributes("data-icon")).toBe("close");
    await wrapper.get(".el-dialog__headerbtn").trigger("click");
    expect(wrapper.get(".el-overlay").isVisible()).toBe(false);
  });
});
