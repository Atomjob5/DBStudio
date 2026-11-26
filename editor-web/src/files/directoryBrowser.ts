export interface DirectoryCrumb { name: string; path: string; }
export interface DirectoryEntry extends DirectoryCrumb { selectable: boolean; symlink?: boolean; reason?: string; }
export interface DirectoryRoots { home: string; locations: Array<DirectoryEntry & { kind: "home" | "shortcut" | "root" }>; }
export interface DirectoryListing { path: string; parent: string | null; ancestors: DirectoryCrumb[]; entries: DirectoryEntry[]; }
export interface BrowseNode extends DirectoryEntry { ancestors: DirectoryCrumb[]; leaf: boolean; }
export interface FileBrowseEntry extends DirectoryEntry { kind: "directory" | "file"; size?: number; }
export interface FileBrowseListing { path: string; parent: string | null; ancestors: DirectoryCrumb[]; entries: FileBrowseEntry[]; }
export function childNodes(listing: DirectoryListing): BrowseNode[] {
  return listing.entries.map(entry => ({ ...entry, leaf: !entry.selectable,
    ancestors: [...listing.ancestors, { name: entry.name, path: entry.path }] }));
}
