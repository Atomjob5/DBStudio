import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import ElementPlus, { ElCheckbox } from "element-plus";
import LocalFileBrowserDialog from "./LocalFileBrowserDialog.vue";
import type { RpcClient } from "../bridge/rpc";
import type { FileBrowseListing } from "../files/directoryBrowser";

const locations = [
  { name: "主目录", path: "/home", selectable: true, kind: "home" },
  { name: "慢目录", path: "/slow", selectable: true, kind: "shortcut" },
  { name: "快目录", path: "/fast", selectable: true, kind: "root" },
  { name: "离线磁盘", path: "/offline", selectable: false, reason: "磁盘已断开", kind: "root" }
];

function listing(path: string, extensions: string[] = [], showHidden = false): FileBrowseListing {
  const ancestors = path === "/"
    ? [{ name: "/", path: "/" }]
    : [{ name: "/", path: "/" }, { name: path.slice(1), path }];
  if (path === "/home") {
    const entries = [
      { name: "sub", path: "/home/sub", kind: "directory" as const, selectable: true },
      { name: "app.sqlite", path: "/home/app.sqlite", kind: "file" as const, selectable: true, size: 2048 },
      ...(extensions.length === 0
        ? [{ name: "notes.txt", path: "/home/notes.txt", kind: "file" as const, selectable: true, size: 128 }]
        : []),
      ...(showHidden
        ? [{ name: ".secret.db", path: "/home/.secret.db", kind: "file" as const, selectable: true, size: 512 }]
        : []),
      { name: "link.db", path: "/home/link.db", kind: "file" as const, selectable: false, symlink: true, reason: "符号链接不支持选择", size: 1024 }
    ];
    return { path, parent: "/", ancestors, entries };
  }
  if (path === "/home/sub") {
    return {
      path,
      parent: "/home",
      ancestors: [...ancestors.slice(0, 1), { name: "home", path: "/home" }, { name: "sub", path: "/home/sub" }],
      entries: [{ name: "nested.db", path: "/home/sub/nested.db", kind: "file", selectable: true, size: 4096 }]
    };
  }
  return { path, parent: path === "/" ? null : "/", ancestors, entries: [] };
}

describe("local file browser dialog", () => {
  let wrapper: VueWrapper;
  const request = vi.fn();

  const baseRequest = async (type: string, body: Record<string, unknown> = {}) => {
    if (type === "files.directoryRoots") return { home: "/home", locations };
    return listing(String(body.path), (body.extensions as string[] | undefined) ?? [], Boolean(body.showHidden));
  };

  beforeEach(() => {
    request.mockReset().mockImplementation(baseRequest);
  });

  afterEach(() => {
    wrapper?.unmount();
    document.body.innerHTML = "";
  });

  async function open(initialPath = ""): Promise<void> {
    wrapper = mount(LocalFileBrowserDialog, {
      attachTo: document.body,
      props: {
        modelValue: true,
        initialPath,
        rpc: { request, activeWorkspaceId: "workspace" } as unknown as RpcClient
      },
      global: { plugins: [ElementPlus] }
    });
    await flushPromises();
  }

  function findRow(name: string): HTMLButtonElement {
    const button = Array.from(document.querySelectorAll<HTMLButtonElement>("button.file-row"))
      .find((item) => item.querySelector(".file-name")?.textContent?.trim() === name);
    expect(button, `row ${name}`).toBeDefined();
    return button!;
  }

  async function clickButton(label: string): Promise<void> {
    const button = Array.from(document.querySelectorAll<HTMLButtonElement>("button"))
      .find((item) => item.textContent?.trim() === label);
    expect(button, `button ${label}`).toBeDefined();
    button!.click();
    await flushPromises();
  }

  const selectedPath = () => document.querySelector('[aria-label="待选择文件"]')?.textContent;

  it("loads home directory with sqlite extension filter and enters subdirectories", async () => {
    await open();
    expect(request).toHaveBeenCalledWith("files.browseFiles", {
      path: "/home",
      showHidden: false,
      extensions: [".db", ".sqlite", ".sqlite3", ".s3db"]
    });
    expect(document.body.textContent).toContain("app.sqlite");
    expect(document.body.textContent).not.toContain("notes.txt");
    expect(selectedPath()).toBe("尚未选择文件");

    const confirmBtn = Array.from(document.querySelectorAll<HTMLButtonElement>("button"))
      .find((item) => item.textContent?.trim() === "选择此文件")!;
    expect(confirmBtn.disabled).toBe(true);

    findRow("sub").click();
    await flushPromises();
    expect(document.body.textContent).toContain("nested.db");
    findRow("nested.db").click();
    await flushPromises();
    expect(selectedPath()).toBe("/home/sub/nested.db");
    expect(confirmBtn.disabled).toBe(false);

    confirmBtn.click();
    await flushPromises();
    expect(wrapper.emitted("selected")?.[0]).toEqual(["/home/sub/nested.db"]);
  });

  it("toggles extension filter and hidden files, keeps symlinks unselectable, and supports double-click confirm", async () => {
    await open();
    expect(findRow("link.db").disabled).toBe(true);

    const checkboxes = wrapper.findAllComponents(ElCheckbox);
    expect(checkboxes).toHaveLength(2);
    checkboxes[0].vm.$emit("update:modelValue", false);
    checkboxes[0].vm.$emit("change", false);
    await flushPromises();
    expect(request).toHaveBeenLastCalledWith("files.browseFiles", {
      path: "/home",
      showHidden: false,
      extensions: []
    });
    expect(document.body.textContent).toContain("notes.txt");

    checkboxes[1].vm.$emit("update:modelValue", true);
    checkboxes[1].vm.$emit("change", true);
    await flushPromises();
    expect(document.body.textContent).toContain(".secret.db");

    findRow("notes.txt").dispatchEvent(new MouseEvent("dblclick", { bubbles: true }));
    await flushPromises();
    expect(wrapper.emitted("selected")?.[0]).toEqual(["/home/notes.txt"]);
  });

  it("pre-selects an existing file from initialPath and falls back when unavailable", async () => {
    await open("/home/app.sqlite");
    expect(request).toHaveBeenCalledWith("files.browseFiles", {
      path: "/home",
      showHidden: false,
      extensions: [".db", ".sqlite", ".sqlite3", ".s3db"]
    });
    expect(selectedPath()).toBe("/home/app.sqlite");

    wrapper.unmount();
    request.mockImplementation(async (type, body) => {
      if (body?.path === "/missing" || body?.path === "/missing/db.sqlite") {
        throw { message: "目录不存在" };
      }
      return baseRequest(type, body);
    });
    await open("/missing/db.sqlite");
    expect(document.body.textContent).toContain("原路径所在目录不可用");
    expect(document.body.textContent).toContain("app.sqlite");
  });

  it("ignores stale navigation replies and keeps cancel side-effect-free", async () => {
    let completeSlow!: (result: FileBrowseListing) => void;
    request.mockImplementation((type, body) => {
      if (body?.path === "/slow") {
        return new Promise<FileBrowseListing>((resolve) => {
          completeSlow = resolve;
        });
      }
      return baseRequest(type, body);
    });
    await open();
    await clickButton("慢目录");
    await clickButton("快目录");
    completeSlow(listing("/slow"));
    await flushPromises();
    expect(document.querySelector('[aria-label="当前位置"]')?.textContent).toContain("fast");

    await clickButton("取消");
    expect(wrapper.emitted("selected")).toBeUndefined();
  });
});
