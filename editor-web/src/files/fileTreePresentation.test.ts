import { afterEach, describe, expect, it, vi } from 'vitest';
import { clampRecentHeight, compareFileEntries, createFileTreeMotion } from './fileTreePresentation';
import type { FileEntry } from './workspaceFiles';
const entry = (name: string, values: Partial<FileEntry> = {}): FileEntry => ({ rootId: 'root', path: name, name, directory: false, ...values });
afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); document.body.innerHTML = ''; });
describe('file tree presentation', () => {
  it('sorts naturally, keeps directories first and breaks ties by name', () => {
    const rows = [entry('q10.sql'), entry('q2.sql'), entry('z', { directory: true }), entry('a.JSON')];
    const sort = (field: Parameters<typeof compareFileEntries>[2], direction: 'asc' | 'desc') => [...rows].sort((a, b) => compareFileEntries(a, b, field, direction)).map(row => row.name);
    expect(sort('name', 'asc')).toEqual(['z', 'a.JSON', 'q2.sql', 'q10.sql']);
    expect(sort('name', 'desc')).toEqual(['z', 'q10.sql', 'q2.sql', 'a.JSON']);
    expect(sort('type', 'desc')).toEqual(['z', 'q2.sql', 'q10.sql', 'a.JSON']);
  });
  it.each(['modifiedAt', 'createdAt'] as const)('keeps missing %s last in both directions', field => {
    const rows = [entry('missing'), entry('invalid', { [field]: NaN }), entry('old', { [field]: 10 }), entry('new', { [field]: 20 })];
    expect([...rows].sort((a, b) => compareFileEntries(a, b, field, 'asc')).map(row => row.name)).toEqual(['old', 'new', 'invalid', 'missing']);
    expect([...rows].sort((a, b) => compareFileEntries(a, b, field, 'desc')).map(row => row.name)).toEqual(['new', 'old', 'invalid', 'missing']);
  });
  it('clamps recent height while reserving tree space even in a short window', () => {
    expect(clampRecentHeight(160, 600)).toBe(160);
    expect(clampRecentHeight(900, 600)).toBe(360);
    expect(clampRecentHeight(20, 600)).toBe(80);
    expect(clampRecentHeight(160, 180)).toBe(60);
  });
  it('fades c in, moves the existing d row and retains the existing DOM', async () => {
    const host = document.createElement('div'); document.body.append(host);
    host.getBoundingClientRect = () => ({ top: 0, bottom: 600 } as DOMRect);
    const animate = vi.fn().mockImplementation(() => ({ cancel: vi.fn(), finished: new Promise(() => {}) }));
    const animateDescriptor = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'animate');
    Object.defineProperty(HTMLElement.prototype, 'animate', { configurable: true, writable: true, value: animate });
    const row = (key: string, top: number) => {
      const el = document.createElement('div'); el.className = 'el-tree-node__content'; el.style.opacity = '1';
      el.innerHTML = `<span data-file-key="${key}">${key}</span>`;
      el.getBoundingClientRect = () => ({ top, bottom: top + 30, height: 30, left: 0, width: 200 } as DOMRect);
      el.checkVisibility = () => true; el.animate = animate; host.append(el); return el;
    };
    row('a', 0); row('b', 30); const d = row('d', 60);
    const motion = createFileTreeMotion(() => host);
    await motion.update(() => {
      const c = row('c', 60); host.insertBefore(c, d);
      d.getBoundingClientRect = () => ({ top: 90, bottom: 120, height: 30 } as DOMRect);
    }, async () => {});
    expect(host.querySelector('[data-file-key="d"]')?.parentElement).toBe(d);
    expect(animate).toHaveBeenCalledWith([{ opacity: 0 }, { opacity: 1 }], expect.objectContaining({ duration: 180 }));
    expect(animate).toHaveBeenCalledWith([{ transform: 'translateY(-30px)', opacity: '1' }, { transform: 'translateY(0)', opacity: 1 }], expect.anything());
    animate.mockClear();
    await motion.update(() => {}, async () => {}); expect(animate).not.toHaveBeenCalled();
    await motion.update(() => {
      host.querySelector('[data-file-key="c"]')!.parentElement!.remove();
      d.getBoundingClientRect = () => ({ top: 60, bottom: 90, height: 30 } as DOMRect);
    }, async () => {});
    expect(host.querySelector('[aria-hidden="true"]')).not.toBeNull();
    expect(host.querySelector('[aria-hidden="true"] [data-file-key]')).toBeNull();
    expect(animate).toHaveBeenCalledWith(expect.arrayContaining([{ transform: 'translateY(30px)', opacity: '1', offset: .5 }]), expect.anything());
    motion.cancel(); expect(host.querySelector('[aria-hidden="true"]')).toBeNull(); animate.mockClear();
    vi.stubGlobal('matchMedia', () => ({ matches: true }));
    await motion.update(() => { row('e', 120); }, async () => {}); expect(animate).not.toHaveBeenCalled();
    motion.cancel();
    vi.stubGlobal('matchMedia', () => ({ matches: false }));
    host.replaceChildren();
    const many = Array.from({ length: 55 }, (_, index) => row(`file${index}`, index * 6));
    await motion.update(() => {
      many.forEach((el, index) => { el.getBoundingClientRect = () => ({ top: index * 6 + 6, bottom: index * 6 + 12, height: 6 } as DOMRect); });
    }, async () => {});
    expect(animate).not.toHaveBeenCalled(); motion.cancel();
    if (animateDescriptor) Object.defineProperty(HTMLElement.prototype, 'animate', animateDescriptor);
    else Reflect.deleteProperty(HTMLElement.prototype, 'animate');
  });
});
