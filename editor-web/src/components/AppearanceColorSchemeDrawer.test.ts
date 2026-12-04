import { describe, expect, it } from "vitest";
import { flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import AppearanceColorSchemeDrawer from "./AppearanceColorSchemeDrawer.vue";
import { cloneColorSchemes, DEFAULT_COLOR_SCHEMES } from "../appearance";

describe("AppearanceColorSchemeDrawer", () => {
  function mountDrawer(activeMode: "light" | "dark" = "light") {
    return mount(AppearanceColorSchemeDrawer, {
      props: { modelValue: true, schemes: cloneColorSchemes(DEFAULT_COLOR_SCHEMES), activeMode },
      global: { plugins: [ElementPlus], stubs: { teleport: true } },
    });
  }

  it("shows six presets and applies a preset only to the selected mode draft", async () => {
    const wrapper = mountDrawer();
    await flushPromises();
    expect(wrapper.findAll(".appearance-preset")).toHaveLength(6);
    await wrapper.findAll(".appearance-preset")[2].trigger("click");
    expect(wrapper.find(".appearance-preset.active").text()).toContain("Solarized Light");
    expect(wrapper.get(".appearance-preview").attributes("style")).toContain("#FDF6E3");
    (wrapper.vm as unknown as { mode: "light" | "dark" }).mode = "dark";
    await flushPromises();
    expect(wrapper.findAll(".appearance-preset")).toHaveLength(6);
    expect(wrapper.find(".appearance-preview").attributes("style")).not.toContain("#FDF6E3");
    wrapper.unmount();
  });

  it("opens and resets to the currently active appearance mode", async () => {
    const wrapper = mountDrawer("dark");
    await flushPromises();
    expect((wrapper.vm as unknown as { mode: "light" | "dark" }).mode).toBe("dark");
    expect(wrapper.get(".appearance-drawer-header").text()).toContain("配色方案");
    expect(wrapper.get('input[aria-label="比较高亮"]').attributes("value")).toBe("#554515");

    (wrapper.vm as unknown as { mode: "light" | "dark" }).mode = "light";
    await wrapper.setProps({ modelValue: false });
    await wrapper.setProps({ modelValue: true });
    await flushPromises();
    expect((wrapper.vm as unknown as { mode: "light" | "dark" }).mode).toBe("dark");
    wrapper.unmount();
  });

  it("previews edits and emits a cloned value on save or cancel", async () => {
    const wrapper = mountDrawer();
    await flushPromises();
    const background = wrapper.get('input[aria-label="背景"]');
    await background.setValue("#123456");
    expect(wrapper.get(".appearance-preview").attributes("style")).toContain("#123456");
    await wrapper.get(".appearance-drawer-footer .el-button--primary").trigger("click");
    const saved = wrapper.emitted("save")?.[0]?.[0] as typeof DEFAULT_COLOR_SCHEMES;
    expect(saved.light.editor.background).toBe("#123456");
    expect(saved.light.presetId).toBe("custom");
    saved.light.editor.background = "#FFFFFF";
    expect((wrapper.props("schemes") as typeof DEFAULT_COLOR_SCHEMES).light.editor.background).toBe("#FFFFFF");
    await wrapper.get(".appearance-drawer-footer .el-button").trigger("click");
    expect(wrapper.emitted("cancel")).toHaveLength(1);
    wrapper.unmount();
  });

  it("pins the live preview and segmented tabs above the scrollable body and switches tabs", async () => {
    const wrapper = mountDrawer();
    await flushPromises();

    expect(wrapper.find(".appearance-pinned-top .appearance-preview").exists()).toBe(true);
    expect(wrapper.find(".appearance-pinned-top .appearance-tabs").exists()).toBe(true);

    const tabs = wrapper.findAll('.appearance-tabs [role="tab"]');
    expect(tabs).toHaveLength(3);
    expect(tabs[0].attributes("aria-selected")).toBe("true");

    await tabs[1].trigger("click");
    expect(tabs[1].attributes("aria-selected")).toBe("true");
    expect(wrapper.get('section[aria-label="编辑器细节"]').isVisible()).toBe(true);

    await tabs[2].trigger("click");
    expect(tabs[2].attributes("aria-selected")).toBe("true");
    expect(wrapper.get('section[aria-label="结果集细节"]').isVisible()).toBe(true);
    wrapper.unmount();
  });

  it("selects, hover-previews, and saves a result loading animation independently for each mode", async () => {
    const wrapper = mountDrawer();
    await flushPromises();
    const wave = wrapper.get('button[aria-label="Wave Physics 动画"]');
    const timeline = wrapper.get('button[aria-label="SQL Timeline 动画"]');
    expect(wrapper.get('button[aria-label="DBStudio 动画"]').attributes("aria-checked")).toBe("true");
    expect(wrapper.find(".preview-loading-overlay.visible").exists()).toBe(false);

    await wave.trigger("mouseenter");
    expect(wrapper.find(".preview-loading-overlay.visible").exists()).toBe(true);
    expect(wrapper.findComponent({ name: "WavePhysicsLoader" }).exists()).toBe(true);
    await wave.trigger("mouseleave");
    expect(wrapper.find(".preview-loading-overlay.visible").exists()).toBe(false);

    await timeline.trigger("mouseenter");
    expect(wrapper.find(".preview-loading-overlay.visible").exists()).toBe(true);
    const previewTimeline = wrapper.findComponent({ name: "SqlExecutionTimelineLoader" });
    expect(previewTimeline.exists()).toBe(true);
    expect(wrapper.find(".preview-loading-overlay .sql-execution-timeline.compact").exists()).toBe(true);
    await timeline.trigger("mouseleave");

    await timeline.trigger("click");
    expect(timeline.attributes("aria-checked")).toBe("true");
    await wrapper.get(".appearance-drawer-footer .el-button--primary").trigger("click");
    const saved = wrapper.emitted("save")?.[0]?.[0] as typeof DEFAULT_COLOR_SCHEMES;
    expect(saved.light.result.loadingAnimation).toBe("sql-timeline");
    expect(saved.dark.result.loadingAnimation).toBe("dbstudio");
    wrapper.unmount();
  });

  it("restores the active mode to its last selected preset", async () => {
    const wrapper = mountDrawer();
    await flushPromises();
    await wrapper.findAll(".appearance-preset")[2].trigger("click");
    expect(wrapper.get(".appearance-preview").attributes("style")).toContain("#FDF6E3");

    await wrapper.get('input[aria-label="背景"]').setValue("#123456");
    expect(wrapper.find(".appearance-drawer-header").text()).toContain("已自定义");
    expect(wrapper.get(".appearance-preview").attributes("style")).toContain("#123456");

    await wrapper.get(".appearance-restore-btn").trigger("click");
    expect(wrapper.get(".appearance-preview").attributes("style")).toContain("#FDF6E3");
    expect(wrapper.find(".appearance-preset.active").text()).toContain("Solarized Light");
    wrapper.unmount();
  });

  it("exposes every editor color and binds every text style to the preview", async () => {
    const wrapper = mountDrawer();
    await flushPromises();

    for (const label of ["行号", "当前行号", "光标"]) {
      expect(wrapper.find(`input[aria-label="${label}"]`).exists()).toBe(true);
    }
    await wrapper.get('input[aria-label="行号"]').setValue("#101010");
    await wrapper.get('input[aria-label="当前行号"]').setValue("#202020");
    await wrapper.get('input[aria-label="光标"]').setValue("#303030");
    await wrapper.get('input[aria-label="普通标识符颜色"]').setValue("#445566");
    await wrapper.get('input[aria-label="字符串颜色"]').setValue("#556677");
    await wrapper.get('input[aria-label="数字颜色"]').setValue("#667788");
    await wrapper.get('input[aria-label="注释颜色"]').setValue("#778899");
    await wrapper.get('input[aria-label="引用标识符颜色"]').setValue("#8899AA");

    const style = wrapper.get(".appearance-preview").attributes("style");
    expect(style).toContain("--preview-editor-line-number: #101010");
    expect(style).toContain("--preview-editor-active-line-number: #202020");
    expect(style).toContain("--preview-editor-cursor: #303030");
    expect(wrapper.findAll(".preview-line")).toHaveLength(4);
    expect(wrapper.find(".preview-current-line").exists()).toBe(true);
    expect(wrapper.find(".preview-selection").exists()).toBe(true);
    expect(wrapper.find(".preview-cursor").exists()).toBe(true);
    expect(wrapper.findAll(".preview-result-row-number")).toHaveLength(4);
    expect(wrapper.find('input[aria-label="斑马纹背景"]').exists()).toBe(true);
    expect(wrapper.find('input[aria-label="比较高亮"]').exists()).toBe(true);

    for (const token of ["keyword", "identifier", "string", "number", "comment", "quoted"]) {
      expect(wrapper.find(`.preview-${token}`).exists()).toBe(true);
    }
    for (const selector of [".preview-result-cell", ".preview-result-header", ".preview-null", ".preview-binary", ".preview-result-row-number"]) {
      expect(wrapper.find(selector).exists()).toBe(true);
    }
    wrapper.unmount();
  });

  it("updates global UI font preview, persists across mode switch, and saves uiFontFamily", async () => {
    const wrapper = mountDrawer("light");
    await flushPromises();
    const uiFontSelect = wrapper.get('select[aria-label="界面字体"]');
    await uiFontSelect.setValue("microsoft-yahei");
    expect(wrapper.get(".appearance-preview").attributes("style")).toContain("--preview-ui-font");
    expect(wrapper.get(".appearance-preview").attributes("style")).toContain("Microsoft YaHei");
    expect(wrapper.find(".preview-ui-bar").exists()).toBe(true);

    (wrapper.vm as unknown as { mode: "light" | "dark" }).mode = "dark";
    await flushPromises();
    expect((wrapper.get('select[aria-label="界面字体"]').element as HTMLSelectElement).value).toBe("microsoft-yahei");
    expect(wrapper.get(".appearance-preview").attributes("style")).toContain("Microsoft YaHei");

    await wrapper.get(".appearance-drawer-footer .el-button--primary").trigger("click");
    const saved = wrapper.emitted("save")?.[0]?.[0] as typeof DEFAULT_COLOR_SCHEMES;
    expect(saved.uiFontFamily).toBe("microsoft-yahei");
    wrapper.unmount();
  });
});
