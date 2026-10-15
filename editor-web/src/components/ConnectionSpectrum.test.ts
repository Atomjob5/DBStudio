import { mount } from "@vue/test-utils";
import { nextTick } from "vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import ConnectionSpectrum from "./ConnectionSpectrum.vue";

afterEach(() => vi.restoreAllMocks());

describe("connection spectrum lifecycle", () => {
  it("only creates decorative layers while the connection is enabled", async () => {
    const wrapper = mount(ConnectionSpectrum, { props: { enabled: false } });
    expect(wrapper.find(".connection-spectrum").exists()).toBe(false);
    await wrapper.setProps({ enabled: true });
    expect(wrapper.attributes("aria-hidden")).toBe("true");
    expect(wrapper.findAll(".connection-spectrum__gradient")).toHaveLength(1);
    await wrapper.setProps({ enabled: false });
    expect(wrapper.find(".connection-spectrum").exists()).toBe(false);
    await wrapper.setProps({ enabled: true });
    expect(wrapper.findAll(".connection-spectrum__gradient")).toHaveLength(1);
    wrapper.unmount();
  });

  it("tracks initial visibility and removes its single listener after repeated hide/show cycles", async () => {
    let hidden = true;
    vi.spyOn(document, "hidden", "get").mockImplementation(() => hidden);
    const add = vi.spyOn(document, "addEventListener");
    const remove = vi.spyOn(document, "removeEventListener");
    const wrapper = mount(ConnectionSpectrum, { props: { enabled: true } });
    expect(wrapper.classes()).toContain("is-page-hidden");
    for (let i = 0; i < 4; i++) {
      hidden = !hidden;
      document.dispatchEvent(new Event("visibilitychange"));
      await nextTick();
      expect(wrapper.classes().includes("is-page-hidden")).toBe(hidden);
    }
    const listeners = add.mock.calls.filter(([type]) => type === "visibilitychange");
    expect(listeners).toHaveLength(1);
    wrapper.unmount();
    expect(remove).toHaveBeenCalledWith("visibilitychange", listeners[0]![1]);
  });
});
