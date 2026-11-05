import type { FileRoot } from "./workspaceFiles";
export interface FolderColor { rootId: string; path: string; color: string }
export const FOLDER_PALETTE = ["#d69b32", "#d46b50", "#c95f83", "#9466c3", "#527fc7", "#3b99ad", "#4a9972", "#7d8998"];
export function inheritedFolderColor(root: FileRoot | undefined, path: string, colors: FolderColor[]): string | undefined {
  let current = path;
  while (current) {
    const match = colors.find(item => item.rootId === root?.id && item.path === current);
    if (match?.color) return match.color;
    current = current.split("/").slice(0, -1).join("/");
  }
  return root?.color || undefined;
}
