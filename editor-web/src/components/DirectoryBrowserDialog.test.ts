import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import ElementPlus, { ElCheckbox, ElTree } from "element-plus";
import DirectoryBrowserDialog from "./DirectoryBrowserDialog.vue";
import type { RpcClient } from "../bridge/rpc";
import type { BrowseNode, DirectoryListing } from "../files/directoryBrowser";

const locations = [
  { name: "主目录", path: "/home", selectable: true, kind: "home" },
  { name: "慢目录", path: "/slow", selectable: true, kind: "shortcut" },
  { name: "快目录", path: "/fast", selectable: true, kind: "root" },
  { name: "离线磁盘", path: "/offline", selectable: false, reason: "磁盘已断开", kind: "root" },
];
function listing(path: string): DirectoryListing {
  return { path, parent: path === "/" ? null : "/", ancestors: path === "/" ? [{ name: "/", path: "/" }]
    : [{ name: "/", path: "/" }, { name: path.slice(1), path }],
    entries: path === "/home" ? [
      { name: "子目录", path: "/home/child", selectable: true },
      { name: "链接", path: "/home/link", selectable: false, symlink: true, reason: "符号链接不支持选择" },
    ] : [] };
}
describe("page directory browser", () => {
  let wrapper: VueWrapper;
  const request = vi.fn();
  const baseRequest = async (type: string, body: Record<string, unknown> = {}) => type === "files.directoryRoots"
    ? { home: "/home", locations } : listing(String(body.path));
  beforeEach(() => { request.mockReset().mockImplementation(baseRequest); });
  afterEach(() => { wrapper?.unmount(); document.body.innerHTML = ""; });
  async function open(initialDirectory = ""): Promise<void> {
    wrapper = mount(DirectoryBrowserDialog, { attachTo: document.body, props: { modelValue: true, initialDirectory,
      rpc: { request, activeWorkspaceId: "workspace" } as unknown as RpcClient }, global: { plugins: [ElementPlus] } });
    await flushPromises();
  }
  async function button(label: string): Promise<void> {
    const item = Array.from(document.querySelectorAll<HTMLButtonElement>("button")).find(b => b.textContent?.trim() === label);
    expect(item, label).toBeDefined(); item!.click(); await flushPromises();
  }
  const selectedPath = () => document.querySelector('[aria-label="待选择目录"]')?.textContent;
  it("starts at home, lists unavailable locations and loads child folders only on expansion", async () => {
    await open(); expect(selectedPath()).toBe("/home");
    expect(request.mock.calls.filter(call => call[0] === "files.browseDirectories")).toHaveLength(1);
    const offline = Array.from(document.querySelectorAll<HTMLButtonElement>("button")).find(b => b.textContent?.includes("离线磁盘"))!;
    expect(offline.disabled).toBe(true);
    const child = wrapper.findComponent(ElTree).findAll(".el-tree-node").find(node => node.find(".directory-node").text() === "子目录")!;
    await child.find(".el-tree-node__expand-icon").trigger("click"); await flushPromises();
    expect(request).toHaveBeenCalledWith("files.browseDirectories", { path: "/home/child", showHidden: false });
    expect(selectedPath()).toBe("/home");
  });
  it("selects a directory without writing configuration, revalidates on confirmation and keeps cancel side-effect-free", async () => {
    await open();
    const node: BrowseNode = { name: "子目录", path: "/home/child", selectable: true, leaf: false,
      ancestors: [...listing("/home").ancestors, { name: "子目录", path: "/home/child" }] };
    wrapper.findComponent(ElTree).vm.$emit("node-click", node); await flushPromises();
    expect(selectedPath()).toBe("/home/child"); await button("选择此目录");
    expect(request).toHaveBeenLastCalledWith("files.browseDirectories", { path: "/home/child", showHidden: false });
    expect(wrapper.emitted("selected")?.[0]).toEqual(["/home/child"]);
    expect(request.mock.calls.some(call => call[0] === "files.configure")).toBe(false);
    await wrapper.setProps({ modelValue: false }); await wrapper.setProps({ modelValue: true }); await flushPromises();
    await button("取消"); expect(wrapper.emitted("selected")).toHaveLength(1);
  });
  it("falls back from a missing configured directory and keeps links unselectable", async () => {
    request.mockImplementation(async (type, body) => {
      if (body?.path === "/removed") throw { message: "目录不存在" };
      return baseRequest(type, body);
    });
    await open("/removed"); expect(selectedPath()).toBe("/home"); expect(document.body.textContent).toContain("原目录不可用");
    wrapper.findComponent(ElTree).vm.$emit("node-click", { ...listing("/home").entries[1], ancestors: [], leaf: true });
    await flushPromises(); expect(selectedPath()).toBe("/home");
  });
  it("navigates breadcrumbs and requests hidden folders only when enabled", async () => {
    await open(); await button("/"); expect(selectedPath()).toBe("/");
    wrapper.findComponent(ElCheckbox).vm.$emit("update:modelValue", true); wrapper.findComponent(ElCheckbox).vm.$emit("change", true);
    await flushPromises(); expect(request).toHaveBeenLastCalledWith("files.browseDirectories", { path: "/", showHidden: true });
  });
  it("keeps the displayed tree after a failed navigation and supports retry", async () => {
    await open(); request.mockRejectedValueOnce({ message: "无权访问目录" }); await button("快目录");
    expect(selectedPath()).toBe("/home"); expect(wrapper.findComponent(ElTree).exists()).toBe(true);
    expect(document.body.textContent).toContain("无权访问目录"); await button("重试"); expect(selectedPath()).toBe("/fast");
  });
  it("does not overwrite a later navigation or a reopened dialog with stale replies", async () => {
    let complete!: (result: DirectoryListing) => void;
    const slow = new Promise<DirectoryListing>(resolve => { complete = resolve; });
    request.mockImplementation((type, body) => body?.path === "/slow" ? slow : baseRequest(type, body));
    await open(); await button("慢目录"); await button("快目录");
    complete(listing("/slow")); await flushPromises(); expect(selectedPath()).toBe("/fast");
    let completeClosed!: (result: DirectoryListing) => void;
    request.mockImplementation((type, body) => body?.path === "/slow" ? new Promise(resolve => { completeClosed = resolve; }) : baseRequest(type, body));
    await button("慢目录"); await wrapper.setProps({ modelValue: false });
    await wrapper.setProps({ modelValue: true }); await flushPromises();
    completeClosed(listing("/slow")); await flushPromises(); expect(selectedPath()).toBe("/home");
  });
  it("refuses confirmation if the selected directory disappears", async () => {
    await open(); request.mockRejectedValueOnce({ message: "磁盘已断开" }); await button("选择此目录");
    expect(wrapper.emitted("selected")).toBeUndefined(); expect(document.body.textContent).toContain("磁盘已断开");
  });
});
