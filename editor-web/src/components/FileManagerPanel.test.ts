import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus, { ElDialog, ElSelect, ElTree } from "element-plus";
import type { RpcClient } from "../bridge/rpc";
import FileManagerMenu from "./FileManagerMenu.vue";
import FileManagerPanel from "./FileManagerPanel.vue";
import DirectoryBrowserDialog from "./DirectoryBrowserDialog.vue";
import { useFileStore } from "../stores/files";

const root = { id: "root", name: "SQL 工作区", directory: "/scripts", extensions: [] as string[], online: true };
const rootNode = { root: true, rootId: "root", path: "", name: root.name, directory: true, key: "root:" };
describe("file manager panel", () => {
  let wrapper: VueWrapper;
  const request = vi.fn(), beforeChange = vi.fn();
  beforeEach(() => {
    setActivePinia(createPinia()); request.mockReset(); beforeChange.mockReset().mockResolvedValue(true);
    request.mockImplementation(async (type: string, body: Record<string, unknown>) => {
      if (type === "files.roots") return [root];
      if (type === "files.recent" || type === "files.folderColors") return [];
      if (type === "files.directoryRoots") return { home: "/scripts", locations: [
        { name: "主目录", path: "/scripts", kind: "home", selectable: true },
        { name: "新目录", path: "/new-scripts", kind: "shortcut", selectable: true },
      ] };
      if (type === "files.browseDirectories") return { path: body.path, parent: "/", ancestors: [{ name: "/", path: "/" }, { name: String(body.path).slice(1), path: body.path }], entries: [] };
      if (type === "files.validateRoot") return { directory: body.directory, changed: body.directory !== root.directory };
      if (type === "files.list") return [
        { path: "queries", name: "queries", directory: true },
        { path: "a.sql", name: "a.sql", directory: false },
        { path: "link", name: "link", directory: false, symlink: true },
      ];
      return {};
    });
    wrapper = mount(FileManagerPanel, { attachTo: document.body,
      props: { rpc: { request, activeWorkspaceId: "workspace" } as unknown as RpcClient,
        beforeDelete: vi.fn().mockResolvedValue(true), beforeDirectoryChange: beforeChange },
      global: { plugins: [ElementPlus] } });
  });
  afterEach(() => { wrapper.unmount(); vi.useRealTimers(); document.body.innerHTML = ""; });
  const headerMenu = () => wrapper.findComponent(FileManagerMenu);
  async function command(value: string): Promise<void> {
    await wrapper.find('[aria-label="文件操作菜单"]').trigger('click');
    headerMenu().vm.$emit('command', value); await flushPromises();
  }
  async function openSettings(): Promise<void> {
    await flushPromises();
    wrapper.findComponent(ElTree).vm.$emit("node-click", rootNode);
    await wrapper.vm.$nextTick(); await command("settings"); await flushPromises();
  }
  async function button(label: string): Promise<void> {
    const element = Array.from(document.querySelectorAll<HTMLButtonElement>("button")).find(b => b.textContent?.trim() === label);
    expect(element, label).toBeDefined(); element!.click(); await flushPromises();
  }
  async function chooseNewDirectory(): Promise<void> {
    await button("重新选择"); await button("新目录"); await button("选择此目录");
  }
  it("uses Element Plus menus for both entry points, selects the right-clicked node and protects roots", async () => {
    await flushPromises();
    await wrapper.find('.file-node').trigger('contextmenu'); await flushPromises();
    const action = (label: string) => headerMenu().props('actions').find(item => item.label === label)!;
    expect(action("移到系统回收站").disabled).toBe(true);
    expect(action("新建文件").disabled).toBe(false);
    expect(action("移除文件工作区").disabled).toBe(false);
    wrapper.findComponent(ElTree).vm.$emit("node-click", { ...rootNode, rootId: "other", key: "other:" });
    await wrapper.find(".file-node").trigger("contextmenu"); await flushPromises();
    await command("settings"); await flushPromises();
    expect(document.querySelector<HTMLInputElement>('[aria-label="已选择的磁盘目录"]')?.value).toBe("/scripts");
    expect(document.querySelector(".file-context-overlay")).toBeNull();
  });
  it("loads children lazily and opens files by double click", async () => {
    await flushPromises(); expect(request.mock.calls.some(call => call[0] === "files.list")).toBe(false);
    await wrapper.find(".el-tree-node__expand-icon").trigger("click"); await flushPromises();
    expect(request).toHaveBeenCalledWith("files.list", { rootId: "root", path: "", directoriesOnly: false });
    const file = wrapper.findAll(".file-node").find(item => item.text() === "a.sql")!;
    await file.trigger("dblclick"); expect(wrapper.emitted("open")?.[0]?.[0]).toMatchObject({ rootId: "root", path: "a.sql" });
  });
  it("keeps offline settings editable and uses a read-only path with a reselect button", async () => {
    await flushPromises(); useFileStore().roots = [{ ...root, online: false }]; await wrapper.vm.$nextTick();
    expect(wrapper.text()).toContain("离线"); await openSettings();
    const path = document.querySelector<HTMLInputElement>('[aria-label="已选择的磁盘目录"]')!;
    expect(path.value).toBe("/scripts"); expect(path.readOnly).toBe(true); expect(path.disabled).toBe(false);
    await chooseNewDirectory(); expect(path.value).toBe("/new-scripts");
  });
  it("keeps the old path when the page dialog is cancelled or browsing fails", async () => {
    await openSettings(); await button("重新选择");
    wrapper.findComponent(DirectoryBrowserDialog).vm.$emit("update:modelValue", false); await flushPromises();
    expect(document.querySelector<HTMLInputElement>('[aria-label="已选择的磁盘目录"]')?.value).toBe("/scripts");
    request.mockRejectedValueOnce({ message: "目录无权访问" }); await button("重新选择");
    expect(document.body.textContent).toContain("目录无权访问");
    expect(document.querySelector<HTMLInputElement>('[aria-label="已选择的磁盘目录"]')?.value).toBe("/scripts");
  });
  it("opens one page dialog and has no native picker or polling requests", async () => {
    await openSettings(); await button("重新选择");
    const picker = Array.from(document.querySelectorAll<HTMLButtonElement>("button")).find(b => b.textContent?.trim() === "重新选择")!;
    expect(picker.disabled).toBe(true);
    expect(wrapper.findComponent(DirectoryBrowserDialog).props("modelValue")).toBe(true);
    expect(request.mock.calls.some(call => ["files.pickDirectory", "files.directorySelection"].includes(call[0]))).toBe(false);
    await button("选择此目录"); expect(picker.disabled).toBe(false);
    wrapper.findComponent(DirectoryBrowserDialog).findComponent(ElDialog).vm.$emit("closeAutoFocus"); await flushPromises();
    expect(document.activeElement).toBe(picker);
  });
  it("validates first, closes old tabs before changing roots and clears only that root's expansion", async () => {
    await openSettings(); useFileStore().expandedKeys = ["root:", "root:old", "other:keep"];
    await chooseNewDirectory(); await button("保存");
    expect(beforeChange).toHaveBeenCalledWith("root");
    const validate = request.mock.invocationCallOrder[request.mock.calls.findIndex(call => call[0] === "files.validateRoot")];
    const configure = request.mock.invocationCallOrder[request.mock.calls.findIndex(call => call[0] === "files.configure")];
    expect(validate).toBeLessThan(beforeChange.mock.invocationCallOrder[0]); expect(beforeChange.mock.invocationCallOrder[0]).toBeLessThan(configure);
    expect(request).toHaveBeenCalledWith("files.configure", expect.objectContaining({ rootId: "root", directory: "/new-scripts", previousDirectory: "/scripts" }));
    expect(useFileStore().expandedKeys).toEqual(["other:keep"]);
  });
  it("does not update the root after tab closure cancellation or invalid directory validation", async () => {
    await openSettings(); await chooseNewDirectory(); beforeChange.mockResolvedValue(false); await button("保存");
    expect(request.mock.calls.some(call => call[0] === "files.configure")).toBe(false);
    beforeChange.mockClear(); request.mockRejectedValueOnce({ message: "重复目录" }); await button("保存");
    expect(beforeChange).not.toHaveBeenCalled(); expect(document.body.textContent).toContain("重复目录");
  });
  it("filters loaded names without disk scans and restores expansion and selection", async () => {
    await flushPromises();
    await wrapper.find(".el-tree-node__expand-icon").trigger("click"); await flushPromises();
    const tree = wrapper.findComponent(ElTree);
    const selected = { ...rootNode, path: "a.sql", name: "a.sql", directory: false, key: "root:a.sql" };
    tree.vm.$emit("node-click", selected); await flushPromises();
    const previous = [...useFileStore().expandedKeys]; const calls = request.mock.calls.length;
    const search = wrapper.get('input[aria-label="筛选已加载文件或文件夹"]');
    await search.setValue("A.SQL"); await flushPromises();
    expect(wrapper.findAll(".el-tree-node").filter(item => item.isVisible()).some(item => item.text().includes("a.sql"))).toBe(true);
    await search.setValue("unmatched"); await flushPromises();
    expect(wrapper.text()).toContain("已加载节点中没有匹配项");
    await search.setValue(""); await flushPromises();
    expect(useFileStore().expandedKeys).toEqual(previous);
    expect(tree.props("currentNodeKey")).toBe("root:a.sql");
    expect(request.mock.calls.length).toBe(calls);
  });
  it("saves and clears folder color without closing tabs or rebuilding the tree", async () => {
    await flushPromises(); const revision = useFileStore().revision;
    wrapper.findComponent(ElTree).vm.$emit("node-click", rootNode); await flushPromises();
    await command("color"); await flushPromises();
    const field = wrapper.findComponent({ name: "FolderColorField" });
    field.vm.$emit("update:modelValue", "#527fc7"); await flushPromises();
    await button("保存");
    expect(request).toHaveBeenCalledWith("files.setFolderColor", {rootId:"root",path:"",color:"#527fc7"});
    expect(beforeChange).not.toHaveBeenCalled(); expect(useFileStore().revision).toBe(revision);
    await command("color"); await flushPromises();
    wrapper.findComponent({ name: "FolderColorField" }).vm.$emit("update:modelValue", ""); await flushPromises();
    await button("保存");
    expect(request).toHaveBeenCalledWith("files.setFolderColor", {rootId:"root",path:"",color:""});
  });
  it("supports presets, custom suffixes, legacy values and clearing to all files without closing tabs", async () => {
    await flushPromises(); useFileStore().roots = [{ ...root, extensions: [".sql", ".custom"] }]; await openSettings();
    const select = wrapper.findComponent(ElSelect);
    expect(select.props()).toMatchObject({ multiple: true, filterable: true, allowCreate: true, clearable: true });
    expect(select.props("modelValue")).toEqual([".sql", ".custom"]);
    select.vm.$emit("update:modelValue", ["SQL", "*.sql", ".pck", ".MYTYPE"]); select.vm.$emit("change"); await flushPromises();
    expect(select.props("modelValue")).toEqual([".sql", ".pck", ".mytype"]);
    await button("保存"); expect(beforeChange).not.toHaveBeenCalled();
    expect(request).toHaveBeenCalledWith("files.configure", expect.objectContaining({ extensions: ".sql,.pck,.mytype" }));
    await openSettings(); select.vm.$emit("update:modelValue", []); select.vm.$emit("change"); await flushPromises();
    expect(document.body.textContent).toContain("当前显示：全部文件");
  });
  it("inserts scanned files without rebuilding existing tree nodes, selection or expansion", async () => {
    await flushPromises();
    await wrapper.find(".el-tree-node__expand-icon").trigger("click"); await flushPromises();
    const tree = wrapper.findComponent(ElTree), originalTree = tree.vm;
    const original = tree.vm.getNode("root:a.sql"), row = wrapper.find('[data-file-key="root:a.sql"]').element;
    await wrapper.find('[data-file-key="root:a.sql"]').trigger("click");
    const base = request.getMockImplementation()!;
    request.mockImplementation(async (type, body) => type === "files.list" ? [
      { path: "queries", name: "queries", directory: true },
      { path: "a.sql", name: "a.sql", directory: false },
      { path: "c.sql", name: "c.sql", directory: false },
    ] : base(type, body));
    await wrapper.find('[aria-label="刷新文件树"]').trigger("click"); await flushPromises();
    expect(wrapper.findComponent(ElTree).vm.$.uid).toBe(originalTree.$.uid);
    expect(tree.vm.getNode("root:a.sql")).toBe(original);
    expect(wrapper.find('[data-file-key="root:a.sql"]').element).toBe(row);
    expect(tree.vm.getCurrentKey()).toBe("root:a.sql");
    expect(tree.vm.getNode("root:").expanded).toBe(true);
    expect(wrapper.text()).toContain("c.sql");
    request.mockRejectedValueOnce(new Error("offline"));
    await wrapper.find('[aria-label="刷新文件树"]').trigger("click"); await flushPromises();
    expect(wrapper.find('[data-file-key="root:a.sql"]').element).toBe(row);
  });
  it("refreshes only the invalidated directory and sorts in place", async () => {
    await flushPromises(); await wrapper.find(".el-tree-node__expand-icon").trigger("click"); await flushPromises();
    const tree = wrapper.findComponent(ElTree), original = tree.vm.getNode("root:a.sql");
    request.mockClear(); useFileStore().invalidateDirectories([{ rootId: "root", path: "" }]); await flushPromises();
    expect(request.mock.calls.map(call => call[0])).toEqual(["files.list"]);
    headerMenu().vm.$emit("sort", "name:desc"); await flushPromises();
    expect(tree.vm.getNode("root:a.sql")).toBe(original);
    expect(tree.vm.getNode("root:").childNodes.map(node => node.data.name)).toEqual(["queries", "link", "a.sql"]);
    expect(request).toHaveBeenCalledWith("settings.update", { key: "files.sortDirection", value: "desc" });
  });
  it("recursively expands unloaded folders, skips links, and collapses from both menus", async () => {
    await flushPromises();
    request.mockImplementation(async (type, body) => type === "files.list" ? body.path === "" ? [
      { name: "nested", path: "nested", directory: true }, { name: "link", path: "link", directory: true, symlink: true },
    ] : body.path === "nested" ? [{ name: "deep", path: "nested/deep", directory: true }] : [] : []);
    await command("expand-all"); await flushPromises();
    expect(useFileStore().expandedKeys).toEqual(["root:", "root:nested", "root:nested/deep"]);
    expect(request.mock.calls.filter(call => call[0] === "files.list").map(call => call[1].path)).toEqual(["", "nested", "nested/deep"]);
    await wrapper.find('.file-tree-region').trigger('contextmenu'); await flushPromises();
    const background = headerMenu();
    background.vm.$emit("command", "collapse-all"); await flushPromises();
    expect(useFileStore().expandedKeys).toEqual([]);
    expect(wrapper.findComponent(ElTree).vm.getNode("root:").expanded).toBe(false);
  });
  it("does not reopen folders when a cancelled recursive read completes", async () => {
    await flushPromises(); let resolve!: (value: unknown[]) => void;
    request.mockImplementation(type => type === "files.list" ? new Promise(done => { resolve = done; }) : Promise.resolve([]));
    await command("expand-all"); await flushPromises();
    await command("collapse-all"); await flushPromises();
    resolve([{ name: "nested", path: "nested", directory: true }]); await flushPromises();
    expect(useFileStore().expandedKeys).toEqual([]);
    expect(wrapper.findComponent(ElTree).vm.getNode("root:").expanded).toBe(false);
  });
  it("adjusts and saves recent height with the keyboard and survives reactivation", async () => {
    await flushPromises();
    useFileStore().recent = [{ rootId: "root", path: "a.sql", name: "a.sql", identity: "/scripts/a.sql" }]; await flushPromises();
    await wrapper.find('[role="separator"]').trigger("keydown", { key: "ArrowUp" }); await flushPromises();
    expect(wrapper.find('.file-recent').attributes('style')).toContain('170px');
    expect(request).toHaveBeenCalledWith('settings.update', { key: 'layout.fileRecentHeight', value: '170' });
    const tree = wrapper.findComponent(ElTree).vm;
    await wrapper.setProps({ active: false }); await wrapper.setProps({ active: true }); await flushPromises();
    expect(wrapper.findComponent(ElTree).vm.$.uid).toBe(tree.$.uid);
  });

  it("bounds recursive directory reads to four and continues after one directory fails", async () => {
    await flushPromises(); let active = 0, maximum = 0;
    request.mockImplementation(async (type, body) => {
      if (type !== 'files.list') return [];
      active++; maximum = Math.max(maximum, active);
      await new Promise(resolve => setTimeout(resolve, 5)); active--;
      if (body.path === 'folder3') throw new Error('no permission');
      return body.path === '' ? Array.from({ length: 9 }, (_, index) => ({ name: `folder${index}`, path: `folder${index}`, directory: true })) : [];
    });
    await command("expand-all");
    for (let index = 0; index < 8; index++) { await new Promise(resolve => setTimeout(resolve, 10)); await flushPromises(); }
    expect(maximum).toBeLessThanOrEqual(4);
    expect(useFileStore().expandedKeys).toContain('root:folder8');
    expect(wrapper.text()).toContain('no permission');
  });

  it("keeps a manually loading folder collapsed after collapse all", async () => {
    await flushPromises(); let resolve!: (value: unknown[]) => void;
    request.mockImplementation(type => type === 'files.list' ? new Promise(done => { resolve = done; }) : Promise.resolve([]));
    await wrapper.find('.el-tree-node__expand-icon').trigger('click'); await flushPromises();
    await command("collapse-all"); await flushPromises();
    resolve([{ path: 'a.sql', name: 'a.sql', directory: false }]); await flushPromises();
    expect(wrapper.findComponent(ElTree).vm.getNode('root:').expanded).toBe(false);
    expect(useFileStore().expandedKeys).toEqual([]);
  });

  it("uses a compact header with sorting inside the operation menu and toggles whole folder rows once", async () => {
    await flushPromises(); expect(wrapper.text()).not.toContain('磁盘目录 · SQL 脚本');
    expect(wrapper.find('.file-manager-actions .file-sort-menu').exists()).toBe(false);
    await wrapper.find('[aria-label="文件操作菜单"]').trigger('click');
    expect(headerMenu().props('showSort')).toBe(true);
    const tree = wrapper.findComponent(ElTree), node = tree.vm.getNode('root:');
    await wrapper.find('[data-file-key="root:"]').trigger('click', { detail: 1 }); await flushPromises(); expect(node.expanded).toBe(true);
    await wrapper.find('[data-file-key="root:"]').trigger('click', { detail: 2 }); expect(node.expanded).toBe(true);
    await wrapper.find('[data-file-key="root:"]').trigger('contextmenu'); expect(node.expanded).toBe(true);
    await wrapper.find('[data-file-key="root:"]').trigger('click', { detail: 1 }); expect(node.expanded).toBe(false);
    await wrapper.find('.el-tree-node__expand-icon').trigger('click'); await flushPromises(); expect(node.expanded).toBe(true);
  });

  it("moves a file through actual tree drag events without optimistically reparenting it", async () => {
    await flushPromises(); await wrapper.find('[data-file-key="root:"]').trigger('click', { detail: 1 }); await flushPromises();
    const values = new Map<string, string>();
    const transfer = { types: [] as string[], effectAllowed: '', dropEffect: '', setData(type: string, value: string) { values.set(type, value); this.types = [...values.keys()]; }, getData: (type: string) => values.get(type) ?? '' };
    const source = wrapper.find('[data-file-key="root:a.sql"]'), target = wrapper.find('[data-file-key="root:queries"]');
    const base = request.getMockImplementation()!;
    let complete!: (task: unknown) => void;
    request.mockImplementation((type, body) => type === 'files.move' ? new Promise(resolve => { complete = resolve; }) : base(type, body));
    await source.trigger('dragstart', { dataTransfer: transfer });
    expect(useFileStore().drag?.node.path).toBe('a.sql');
    await target.trigger('dragenter', { dataTransfer: transfer }); expect(transfer.dropEffect).toBe('move');
    await target.trigger('dragover', { dataTransfer: transfer }); expect(transfer.dropEffect).toBe('move');
    await target.trigger('drop', { dataTransfer: transfer }); await flushPromises();
    expect(source.attributes('draggable')).toBe('false');
    complete({ id: 'drag-move', targetRootId: 'root', targetPath: 'queries/a.sql', status: 'running' }); await flushPromises();
    expect(source.attributes('draggable')).toBe('true');
    expect(request).toHaveBeenCalledWith('files.move', { rootId: 'root', path: 'a.sql', targetRootId: 'root', targetDirectory: 'queries' });
    expect(wrapper.find('[data-file-key="root:a.sql"]').exists()).toBe(true);
  });

  it("replaces node, header and blank menus without using stale node context", async () => {
    await flushPromises();
    await wrapper.find('.el-tree-node__expand-icon').trigger('click'); await flushPromises();
    for (const key of ['root:', 'root:a.sql', 'root:queries', 'root:a.sql']) {
      await wrapper.findAll('.el-tree-node__content').find(row => row.find(`[data-file-key="${key}"]`).exists())!.trigger('contextmenu', { clientX: 100, clientY: 200 });
      await flushPromises();
      expect(document.querySelectorAll('.file-manager-menu')).toHaveLength(1);
      expect(headerMenu().props('showSort')).toBe(false);
      expect(wrapper.findComponent(ElTree).vm.getCurrentKey()).toBe(key);
    }
    await wrapper.find('[aria-label="文件操作菜单"]').trigger('click'); await flushPromises();
    expect(document.querySelectorAll('.file-manager-menu')).toHaveLength(1);
    expect(headerMenu().props('showSort')).toBe(true);
    await wrapper.find('.file-tree-region').trigger('contextmenu'); await flushPromises();
    expect(headerMenu().props('actions').map(item => item.id)).toEqual(['expand-all', 'collapse-all', 'refresh']);
    expect(wrapper.findComponent(ElTree).vm.getCurrentKey()).toBe('root:a.sql');
    headerMenu().vm.$emit('command', 'open'); await flushPromises();
    expect(wrapper.emitted('open')).toBeUndefined();
  });
  it("dismisses the menu when hidden and removes it on unmount", async () => {
    await flushPromises();
    await wrapper.find('.file-node').trigger('contextmenu'); await flushPromises();
    await wrapper.setProps({ active: false }); await flushPromises();
    expect(document.querySelector('.file-manager-menu')).toBeNull();
    await wrapper.setProps({ active: true }); await flushPromises();
    await wrapper.find('.file-node').trigger('contextmenu'); await flushPromises();
    wrapper.unmount(); expect(document.querySelector('.file-manager-menu')).toBeNull();
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
  });

});
