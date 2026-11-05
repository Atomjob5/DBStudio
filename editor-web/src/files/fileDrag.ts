import { joinDiskPath, pathSuffix, type FileEntry, type FileMoveTask, type FileRoot } from './workspaceFiles';
export const FILE_DRAG_TYPE = 'application/x-dbstudio-workspace-file';
export interface WorkspaceFileDrag { token: string; workspaceId: string; generation: number; node: FileEntry; }
export interface MoveReveal { taskId: string; rootId: string; path: string; }

/** Lexical normalization also works for Windows/UNC paths on a non-Windows client. */
export function normalizedDiskPath(value: string): string {
  const slash = value.replace(/\\/g, '/');
  const prefix = slash.startsWith('//') ? '//' : slash.startsWith('/') ? '/' : '';
  const parts: string[] = [];
  for (const part of slash.slice(prefix.length).split('/')) {
    if (!part || part === '.') continue;
    if (part === '..') { if (parts.length && !parts.at(-1)!.endsWith(':')) parts.pop(); }
    else parts.push(part);
  }
  return !prefix && parts.length === 1 && /^[a-z]:$/i.test(parts[0]) ? `${parts[0]}/` : prefix + parts.join('/');
}
export function entryDiskPath(node: FileEntry, roots: FileRoot[]): string | undefined {
  const root = roots.find(item => item.id === node.rootId);
  return root ? normalizedDiskPath(joinDiskPath(root.directory, node.path)) : undefined;
}
const suffix = (path: string, parent: string) => {
  const value = normalizedDiskPath(path), base = normalizedDiskPath(parent);
  const windows = /^[a-z]:\//i.test(value) || value.startsWith('//');
  return pathSuffix(windows ? value.toLowerCase() : value, windows ? base.toLowerCase() : base);
};
export function entryIsMoving(node: FileEntry, roots: FileRoot[], tasks: FileMoveTask[]): boolean {
  const identity = entryDiskPath(node, roots);
  return Boolean(identity && tasks.some(task => task.status !== 'complete' && [task.source, task.target].some(path =>
    suffix(identity, path) !== undefined || (node.directory && suffix(path, identity) !== undefined))));
}
export function canDragEntry(node: FileEntry, roots: FileRoot[], tasks: FileMoveTask[]): boolean {
  const root = roots.find(item => item.id === node.rootId), identity = entryDiskPath(node, roots);
  return Boolean(root?.online && identity && !node.root && !node.symlink && !entryIsMoving(node, roots, tasks)
    && !roots.some(item => suffix(item.directory, identity) === '' || (node.directory && suffix(item.directory, identity) !== undefined)));
}
export function canOpenDraggedFile(node: FileEntry, roots: FileRoot[], tasks: FileMoveTask[]): boolean {
  return !node.directory && canDragEntry(node, roots, tasks);
}
export function canMoveEntry(source: FileEntry, target: FileEntry, roots: FileRoot[], tasks: FileMoveTask[]): boolean {
  if (!canDragEntry(source, roots, tasks) || !target.directory || target.symlink || !roots.find(root => root.id === target.rootId)?.online || entryIsMoving({ ...target, directory: false }, roots, tasks)) return false;
  const from = entryDiskPath(source, roots)!, to = entryDiskPath(target, roots)!;
  if (suffix(to, from) !== undefined) return false;
  const parent = from.slice(0, from.lastIndexOf('/')) || '/';
  return suffix(to, parent) !== '';
}
export function isWorkspaceFileDrag(event: DragEvent): boolean {
  return Array.from(event.dataTransfer?.types ?? []).includes(FILE_DRAG_TYPE);
}
