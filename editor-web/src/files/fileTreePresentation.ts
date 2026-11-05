import type { FileEntry } from './workspaceFiles';

export type FileSortField = 'name' | 'modifiedAt' | 'createdAt' | 'type';
export type FileSortDirection = 'asc' | 'desc';
export const FILE_SORT_FIELDS: Array<{ value: FileSortField; label: string }> = [
  { value: 'name', label: '名称' }, { value: 'modifiedAt', label: '修改时间' },
  { value: 'createdAt', label: '创建时间' }, { value: 'type', label: '文件类型' },
];
const collator = new Intl.Collator('zh-CN', { numeric: true, sensitivity: 'base' });
const extension = (name: string) => { const index = name.lastIndexOf('.'); return index > 0 ? name.slice(index + 1).toLowerCase() : ''; };
export function compareFileEntries(a: FileEntry, b: FileEntry, field: FileSortField, direction: FileSortDirection): number {
  if (a.directory !== b.directory) return a.directory ? -1 : 1;
  const name = () => collator.compare(a.name, b.name) || a.name.localeCompare(b.name) || a.path.localeCompare(b.path);
  const sign = direction === 'asc' ? 1 : -1;
  if (field === 'name') return name() * sign;
  if (field === 'type') return collator.compare(extension(a.name), extension(b.name)) * sign || name();
  const x = a[field], y = b[field];
  const validX = typeof x === 'number' && Number.isFinite(x), validY = typeof y === 'number' && Number.isFinite(y);
  if (validX !== validY) return validX ? -1 : 1;
  return (validX && validY ? (x - y) * sign : 0) || name();
}
export function recentHeightBounds(available: number): { min: number; max: number } {
  const max = Math.max(0, Math.min(available * .6, available - 120));
  return { min: Math.min(80, max), max };
}
export function clampRecentHeight(height: number, available: number): number {
  const { min, max } = recentHeightBounds(available);
  return Math.max(min, Math.min(max, height));
}

/** Animates only the visible row contents, never the nested tree containers. */
export function createFileTreeMotion(region: () => HTMLElement | undefined) {
  const animations = new Map<HTMLElement, Animation>();
  const ghosts = new Set<HTMLElement>();
  let generation = 0;
  type Row = { element: HTMLElement; rect: DOMRect; opacity: string; clone: HTMLElement };
  function rows(): Map<string, Row> {
    const host = region(), result = new Map<string, Row>();
    if (!host) return result;
    const bounds = host.getBoundingClientRect();
    for (const label of Array.from(host.querySelectorAll<HTMLElement>('[data-file-key]'))) {
      const element = label.closest<HTMLElement>('.el-tree-node__content');
      if (!element) continue;
      const rect = element.getBoundingClientRect();
      if (rect.height && rect.bottom > bounds.top && rect.top < bounds.bottom && element.checkVisibility?.() !== false) {
        result.set(label.dataset.fileKey!, { element, rect, opacity: getComputedStyle(element).opacity, clone: element.cloneNode(true) as HTMLElement });
      }
    }
    return result;
  }
  function cancel(): void {
    generation++;
    for (const animation of animations.values()) animation.cancel();
    animations.clear();
    for (const ghost of ghosts) ghost.remove();
    ghosts.clear();
  }
  function play(element: HTMLElement, frames: Keyframe[], easing: string): void {
    if (!element.animate) return;
    const animation = element.animate(frames, { duration: 180, easing });
    animations.set(element, animation);
    void animation.finished.then(() => {
      if (animations.get(element) === animation) animations.delete(element);
    }).catch(() => {});
  }
  async function update(mutate: () => void, tick: () => Promise<unknown>, enabled = true): Promise<void> {
    const host = region();
    const before = enabled && host ? rows() : new Map<string, Row>();
    cancel(); const current = generation;
    mutate(); await tick();
    if (!enabled || current !== generation || !host || !before.size || window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return;
    const after = rows();
    const changed = [...after].filter(([key, row]) => !before.has(key) || Math.abs(before.get(key)!.rect.top - row.rect.top) > .5 || Number(before.get(key)!.opacity) < 1);
    const removed = [...before].filter(([key]) => !after.has(key));
    if (changed.length + removed.length > 50) return;
    const easing = getComputedStyle(host).getPropertyValue('--ease-smooth-out').trim() || 'ease-out';
    for (const [key, row] of changed) {
      const previous = before.get(key);
      const start: Keyframe = previous ? { transform: `translateY(${previous.rect.top - row.rect.top}px)`, opacity: previous.opacity } : { opacity: 0 };
      // Finish a removal fade before the remaining rows close its visual gap.
      play(row.element, [start, ...(removed.length ? [{ ...start, offset: .5 }] : []), ...(previous ? [{ transform: 'translateY(0)', opacity: 1 }] : [{ opacity: 1 }])], easing);
    }
    for (const [, row] of removed) {
      // Fixed overlays cannot change the tree's measured height or scroll position.
      const ghost = row.clone;
      ghost.setAttribute('aria-hidden', 'true'); ghost.inert = true;
      ghost.querySelectorAll('[data-file-key]').forEach(label => label.removeAttribute('data-file-key'));
      ghost.querySelectorAll('[id]').forEach(label => label.removeAttribute('id'));
      ghost.style.cssText += `;position:fixed;pointer-events:none;left:${row.rect.left}px;top:${row.rect.top}px;width:${row.rect.width}px;height:${row.rect.height}px;z-index:10;`;
      host.append(ghost); ghosts.add(ghost);
      play(ghost, [{ opacity: row.opacity }, { opacity: 0, offset: .5 }, { opacity: 0 }], easing);
      const animation = animations.get(ghost);
      if (animation) void animation.finished.catch(() => {}).finally(() => { ghost.remove(); ghosts.delete(ghost); });
      else { ghost.remove(); ghosts.delete(ghost); }
    }
  }
  return { update, cancel };
}
