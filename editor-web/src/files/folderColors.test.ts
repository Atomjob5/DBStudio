import { describe, expect, it } from "vitest";
import { inheritedFolderColor } from "./folderColors";
import { FILE_TYPE_ICONS, fileTypeVisual } from "./fileTypeIcons";
import { FILE_EXTENSION_OPTIONS } from "./fileExtensions";
const root = { id:"root", name:"目录", directory:"/scripts", extensions:[], color:"#123456" };
describe("file appearance", () => {
  it("inherits the nearest override and isolates overlapping root configurations", () => {
    const colors = [{rootId:"root",path:"a",color:"#abcdef"}, {rootId:"root",path:"a/b",color:"#654321"}, {rootId:"other",path:"x",color:"#ffffff"}];
    expect(inheritedFolderColor(root,"a/b/c",colors)).toBe("#654321");
    expect(inheritedFolderColor(root,"a/c",colors)).toBe("#abcdef");
    expect(inheritedFolderColor(root,"ab/c",colors)).toBe("#123456");
    expect(inheritedFolderColor({...root,color:""},"x",colors)).toBeUndefined();
    expect(inheritedFolderColor(undefined,"",colors)).toBeUndefined();
  });
  it("provides unique vector geometry and theme colors for all built-in types", () => {
    expect(Object.keys(FILE_TYPE_ICONS).sort()).toEqual(FILE_EXTENSION_OPTIONS.map(item=>item.value).sort());
    expect(new Set(Object.values(FILE_TYPE_ICONS).map(item=>item.icon.name)).size).toBe(13);
    for (const item of FILE_EXTENSION_OPTIONS) {
      expect(fileTypeVisual(`name${item.value.toUpperCase()}`).icon).toBe(FILE_TYPE_ICONS[item.value].icon);
      expect(fileTypeVisual(item.value).light).toMatch(/^#[a-f0-9]{6}$/i);
    }
    expect(fileTypeVisual("unknown.ext").icon.name).toBe("FileIcon");
    expect(fileTypeVisual("no-extension").icon.name).toBe("FileIcon");
    expect(fileTypeVisual("renamed.json").icon).not.toBe(fileTypeVisual("original.sql").icon);
  });
});
