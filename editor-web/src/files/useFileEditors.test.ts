import { beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { defineComponent, ref } from "vue";
import { mount, flushPromises } from "@vue/test-utils";
import { useEditorStore } from "../stores/editor";
import { useFileStore } from "../stores/files";
import { useFileEditors } from "./useFileEditors";
import type { EditorTab } from "../types";
import type { RpcClient } from "../bridge/rpc";
import type FileEditorDialogs from "../components/FileEditorDialogs.vue";
import type { FileReference } from "./workspaceFiles";
import { resetNotifications } from "../notifications";

vi.mock("element-plus", () => ({ ElMessageBox: { confirm: vi.fn() } }));
const reference: FileReference = { rootId: "root", path: "a.sql", identity: "/scripts/a.sql", version: "v1", bom: false, eol: "\n" };
function tab(values: Partial<EditorTab> = {}): EditorTab {
  return { id: "editor", title: "a.sql", content: "select 1", fileReference: { ...reference }, dirty: false,
    transactionDirty: false, busy: false, executionPhase: "idle", transactionOperation: "idle", connectionState: "unbound", ...values };
}
function setup(request: ReturnType<typeof vi.fn>, chooseConflict = vi.fn(), chooseTarget = vi.fn()) {
  const editors = useEditorStore(), files = useFileStore();
  files.roots = [{ id: "root", name: "scripts", directory: "/scripts", extensions: [], online: true }];
  const rpc = { request, activeWorkspaceId: "workspace", transportState: "ready" } as unknown as RpcClient;
  const persist = vi.fn().mockResolvedValue(true), report = vi.fn(), newEditor = vi.fn().mockResolvedValue(tab({ id: "new" }));
  let api!: ReturnType<typeof useFileEditors>;
  const wrapper = mount(defineComponent({ setup() {
    api = useFileEditors({ rpc, dialogs: ref({ chooseConflict, chooseTarget } as unknown as InstanceType<typeof FileEditorDialogs>),
      getContent: t => t.content, setContent: (t, content) => { t.content = content; }, newEditor, persist, report });
    return () => null;
  } }));
  return { api, editors, files, wrapper, persist, report, newEditor };
}
describe("workspace file editor integration", () => {
  beforeEach(() => { setActivePinia(createPinia()); resetNotifications(); vi.clearAllMocks(); });
  it("locates an already open physical file through another root", async () => {
    const request = vi.fn().mockResolvedValue({ content: "select 1", reference: { ...reference, rootId: "overlap" } });
    const state = setup(request); state.editors.add(tab());
    await state.api.open({ rootId: "overlap", path: "a.sql", name: "a.sql", directory: false });
    expect(state.newEditor).not.toHaveBeenCalled(); expect(state.editors.activeId).toBe("editor"); state.wrapper.unmount();
  });
  it("keeps local edits on conflict cancellation", async () => {
    const request = vi.fn().mockRejectedValue({ code: "FILE_CONFLICT" });
    const state = setup(request, vi.fn().mockResolvedValue("cancel")); state.editors.add(tab({ dirty: true, content: "local" }));
    expect(await state.api.save(state.editors.active!)).toBe(false);
    expect(state.editors.active?.content).toBe("local"); expect(state.editors.active?.dirty).toBe(true);
    expect(state.editors.active?.fileConflict).toBe(true); state.wrapper.unmount();
  });
  it("reloads external changes only when the editor has no local edits", async () => {
    const request = vi.fn().mockResolvedValue({ content: "disk", reference: { ...reference, version: "v2" } });
    const state = setup(request); state.editors.add(tab()); await flushPromises(); await state.api.checkActive();
    expect(state.editors.active?.content).toBe("disk"); expect(state.editors.active?.dirty).toBe(false);
    state.editors.patch("editor", { content: "local", dirty: true });
    request.mockResolvedValue({ content: "new disk", reference: { ...reference, version: "v3" } });
    await state.api.checkActive(); expect(state.editors.active?.content).toBe("local"); expect(state.editors.active?.fileConflict).toBe(true); state.wrapper.unmount();
  });
  it("retains transaction sessions and buffers after deletion", () => {
    const state = setup(vi.fn()); state.editors.add(tab({ transactionDirty: true, content: "local", dirty: true }));
    state.api.deleted("/scripts"); expect(state.editors.active?.fileMissing).toBe(true);
    expect(state.editors.active?.transactionDirty).toBe(true); expect(state.editors.active?.content).toBe("local"); state.wrapper.unmount();
  });
  it("blocks saving files inside interrupted directory moves", async () => {
    const state = setup(vi.fn()); state.editors.add(tab({ dirty: true }));
    state.files.tasks = [{ id: "move", source: "/scripts", target: "/other", targetRootId: "other", targetPath: "", status: "interrupted", stage: "copying" }];
    expect(await state.api.save(state.editors.active!)).toBe(false); state.wrapper.unmount();
  });
  it("saves in place and invalidates only its parent directory", async () => {
    const request = vi.fn().mockImplementation(async type => type === "files.save" ? { content: "local", reference: { ...reference, version: "v2" } } : {});
    const state = setup(request); state.editors.add(tab({ dirty: true })); await flushPromises(); request.mockClear();
    expect(await state.api.save(state.editors.active!)).toBe(true);
    expect(state.files.directoryChanges).toEqual(["root:"]);
    expect(request.mock.calls.map(call => call[0])).toEqual(["files.save"]);
    state.wrapper.unmount();
  });

});
