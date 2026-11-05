export interface FileRoot {
  id: string; name: string; directory: string; extensions: string[]; online?: boolean; color?: string;
}
export interface FileReference {
  rootId: string; path: string; identity: string; version: string; bom: boolean; eol: string;
}
export interface FileDocument { content: string; reference: FileReference; }
export interface FileEntry {
  rootId: string; path: string; name: string; directory: boolean; symlink?: boolean; root?: boolean; modifiedAt?: number | null; createdAt?: number | null;
}
export interface FileMoveTask {
  id: string; source: string; target: string; targetRootId: string; targetPath: string;
  status: "running" | "interrupted" | "complete"; stage: string; message?: string;
}
export function pathSuffix(identity: string, ancestor: string): string | undefined {
  const windows = /^[a-z]:[\\/]/i.test(identity) || identity.startsWith("\\\\");
  const clean = (value: string) => value.replace(/\\/g, "/").replace(/\/$/, "");
  const path = clean(identity), base = clean(ancestor);
  const key = windows ? path.toLowerCase() : path, parent = windows ? base.toLowerCase() : base;
  if (key === parent) return "";
  return key.startsWith(`${parent}/`) ? path.slice(base.length + 1) : undefined;
}
export function joinDiskPath(base: string, relative: string): string {
  return relative ? `${base.replace(/[\\/]$/, "")}${base.includes("\\") ? "\\" : "/"}${relative.replace(/\//g, base.includes("\\") ? "\\" : "/")}` : base;
}
export function parseFileReference(value?: string): FileReference | undefined {
  if (!value) return;
  try {
    const ref = JSON.parse(value) as FileReference;
    return typeof ref.rootId === "string" && typeof ref.path === "string" && typeof ref.identity === "string"
      && typeof ref.version === "string" ? ref : undefined;
  } catch { return; }
}
export function rebaseReference(ref: FileReference, task: FileMoveTask): FileReference | undefined {
  const suffix = pathSuffix(ref.identity, task.source);
  if (suffix === undefined) return;
  return { ...ref, rootId: task.targetRootId, path: [task.targetPath, suffix].filter(Boolean).join("/"),
    identity: joinDiskPath(task.target, suffix) };
}
