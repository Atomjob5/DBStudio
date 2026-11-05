import { describe, expect, it } from "vitest";
import { parseFileReference, pathSuffix, rebaseReference, type FileReference, type FileMoveTask } from "./workspaceFiles";

describe("file identities and directory moves", () => {
  const ref: FileReference = { rootId: "a", path: "folder/query.sql", identity: "/scripts/folder/query.sql", version: "v1", bom: false, eol: "\n" };
  const task: FileMoveTask = { id: "move", source: "/scripts/folder", target: "/other/renamed", targetRootId: "b", targetPath: "renamed", status: "complete", stage: "complete" };
  it("rebases descendants without confusing sibling prefixes", () => {
    expect(rebaseReference(ref, task)).toEqual({ ...ref, rootId: "b", path: "renamed/query.sql", identity: "/other/renamed/query.sql" });
    expect(pathSuffix("/scripts/folder2/query.sql", task.source)).toBeUndefined();
    expect(pathSuffix(task.source, task.source)).toBe("");
  });
  it("handles Windows drives, UNC paths and case-insensitive identity", () => {
    expect(pathSuffix("C:\\Scripts\\Query.SQL", "c:/scripts")).toBe("Query.SQL");
    expect(pathSuffix("\\\\server\\share\\Scripts\\query.sql", "\\\\SERVER\\SHARE\\scripts")).toBe("query.sql");
    expect(pathSuffix("/Scripts/q.sql", "/scripts")).toBeUndefined();
  });
  it("does not turn old filename-only drafts into disk references", () => {
    expect(parseFileReference("query.sql")).toBeUndefined();
    expect(parseFileReference('{"path":"query.sql"}')).toBeUndefined();
    expect(parseFileReference(JSON.stringify(ref))).toEqual(ref);
  });
});
