import { afterEach, describe, expect, it } from "vitest";
import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import ResultValueDialog from "./ResultValueDialog.vue";

enableAutoUnmount(afterEach);

async function dialog(value: string | null, defaultFontSize?: number) {
  const wrapper = mount(ResultValueDialog, {
    props: { modelValue: true, value, defaultFontSize },
    global: { plugins: [ElementPlus], stubs: { teleport: true, transition: false } }
  });
  await flushPromises();
  return wrapper;
}

type Dialog = Awaited<ReturnType<typeof dialog>>;
async function selectTab(wrapper: Dialog, label: string) {
  await wrapper.findAll('[role="tab"]').find(tab => tab.text() === label)!.trigger("click");
  await flushPromises();
}

describe("result value reading preview", () => {
  it.each(["ordinary text", ""])("provides text and lazy reading tabs for %j", async value => {
    const wrapper = await dialog(value);
    expect(wrapper.findAll('[role="tab"]').map(tab => tab.text())).toEqual(["文本", "老年模式"]);
    expect(wrapper.get('[role="tab"][aria-selected="true"]').text()).toBe("文本");
    expect(wrapper.get(".result-value-content").element.textContent).toBe(value);
    expect(wrapper.find(".result-value-reading").exists()).toBe(false);
    await selectTab(wrapper, "老年模式");
    expect(wrapper.get(".result-value-reading").element.textContent).toBe(value);
    expect(wrapper.findAll("button").some(button => button.text().includes("复制"))).toBe(false);
  });

  it("keeps NULL distinct from empty text without reading tabs", async () => {
    const wrapper = await dialog(null);
    expect(wrapper.find('[role="tab"]').exists()).toBe(false);
    expect(wrapper.get(".result-value-content").text()).toBe("NULL");
  });

  it.each(['{"id":"ABC123456789XY"}', '[1,{"name":"中文"}]'])("retains JSON formatting and tab order for %s", async value => {
    const wrapper = await dialog(value);
    expect(wrapper.findAll('[role="tab"]').map(tab => tab.text())).toEqual(["文本", "老年模式", "JSON"]);
    await selectTab(wrapper, "JSON");
    expect(wrapper.get(".result-value-json").element.textContent).toBe(JSON.stringify(JSON.parse(value), null, 2));
    await selectTab(wrapper, "老年模式");
    expect(wrapper.get(".result-value-reading").element.textContent).toBe(value);
  });

  it.each(['"ABC123456789"', "1234567", "{bad json"])("keeps %s as text without a JSON tab", async value => {
    const wrapper = await dialog(value);
    expect(wrapper.findAll('[role="tab"]').map(tab => tab.text())).toEqual(["文本", "老年模式"]);
  });

  it.each([
    { value: "ABC123", groups: ["ABC123"], continued: 0 },
    { value: "ABC1234", groups: ["ABC123", "4"], continued: 1 },
    { value: "ABC123456789", groups: ["ABC123", "456789"], continued: 1 },
    { value: "ABC123456789X", groups: ["ABC123", "456789", "X"], continued: 2 },
    { value: "中文ABC123456789XY，abcdefghi  123456789012\n第二行🙂\tA1B2C3D4",
      groups: ["ABC123", "456789", "XY", "abcdef", "ghi", "123456", "789012", "A1B2C3", "D4"], continued: 5 },
    { value: "123456-7890123.abcdefg", groups: ["123456", "789012", "3", "abcdef", "g"], continued: 2 },
    { value: "中文🙂👨‍👩‍👧‍👦e\u0301\r\n\t　", groups: ["e"], continued: 0 }
  ])("groups only ASCII runs without altering $value", async ({ value, groups, continued }) => {
    const wrapper = await dialog(value);
    await selectTab(wrapper, "老年模式");
    const content = wrapper.get(".result-value-reading");
    expect(content.element.textContent).toBe(value);
    expect(content.findAll(".result-value-reading-group").map(group => group.text())).toEqual(groups);
    expect(content.findAll(".result-value-reading-group--continued")).toHaveLength(continued);
  });

  it("renders HTML as literal text", async () => {
    const value = '<img src=x onerror="alert(1)">\n<script>alert(2)</script>';
    const wrapper = await dialog(value);
    await selectTab(wrapper, "老年模式");
    expect(wrapper.get(".result-value-reading").element.textContent).toBe(value);
    expect(wrapper.find("img, script").exists()).toBe(false);
  });

  it("bounds font controls, retains size across tabs, and resets on reopening", async () => {
    const wrapper = await dialog("ABC123456789XY");
    await selectTab(wrapper, "老年模式");
    const increase = () => wrapper.get('[aria-label="放大字号"]');
    const decrease = () => wrapper.get('[aria-label="缩小字号"]');
    const size = () => wrapper.get('[aria-label="当前字号"]').text();
    expect(size()).toBe("30px");
    await increase().trigger("click");
    expect(size()).toBe("32px");
    await selectTab(wrapper, "文本");
    expect(wrapper.find(".result-value-reading").exists()).toBe(false);
    await selectTab(wrapper, "老年模式");
    expect(size()).toBe("32px");
    for (let i = 0; i < 2; i++) await increase().trigger("click");
    expect(size()).toBe("36px");
    expect(increase().attributes("disabled")).toBeDefined();
    expect(wrapper.get(".result-value-reading").attributes("style")).toContain("font-size: 36px");
    for (let i = 0; i < 8; i++) await decrease().trigger("click");
    expect(size()).toBe("20px");
    expect(decrease().attributes("disabled")).toBeDefined();
    await wrapper.setProps({ modelValue: false });
    await flushPromises();
    await wrapper.setProps({ modelValue: true });
    await flushPromises();
    expect(wrapper.get('[role="tab"][aria-selected="true"]').text()).toBe("文本");
    await selectTab(wrapper, "老年模式");
    expect(size()).toBe("30px");
  });

  it("uses the configured default on each opening without changing the current preview", async () => {
    const wrapper = await dialog("ABC123456789", 28);
    await selectTab(wrapper, "老年模式");
    expect(wrapper.get('[aria-label="当前字号"]').text()).toBe("28px");
    await wrapper.get('[aria-label="放大字号"]').trigger("click");
    await wrapper.setProps({ defaultFontSize: 34 });
    expect(wrapper.get('[aria-label="当前字号"]').text()).toBe("30px");
    await wrapper.setProps({ modelValue: false });
    await flushPromises();
    await wrapper.setProps({ modelValue: true });
    await flushPromises();
    await selectTab(wrapper, "老年模式");
    expect(wrapper.get('[aria-label="当前字号"]').text()).toBe("34px");
  });

  it.each([19, 21, 37, NaN])("falls back to 30px for an invalid default %s", async size => {
    const wrapper = await dialog("1234567", size);
    await selectTab(wrapper, "老年模式");
    expect(wrapper.get('[aria-label="当前字号"]').text()).toBe("30px");
  });

  it("returns to text when the source value changes, including JSON and NULL", async () => {
    const wrapper = await dialog('{"id":1234567}');
    await selectTab(wrapper, "JSON");
    await wrapper.setProps({ value: "new value" });
    expect(wrapper.get('[role="tab"][aria-selected="true"]').text()).toBe("文本");
    await selectTab(wrapper, "老年模式");
    await wrapper.setProps({ value: null });
    expect(wrapper.find('[role="tab"]').exists()).toBe(false);
    expect(wrapper.get(".result-value-content").text()).toBe("NULL");
    await wrapper.setProps({ value: "" });
    expect(wrapper.get('[role="tab"][aria-selected="true"]').text()).toBe("文本");
  });
});
