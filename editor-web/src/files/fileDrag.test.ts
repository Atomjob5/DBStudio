import { describe, expect, it } from 'vitest';
import { canDragEntry, canMoveEntry, canOpenDraggedFile, normalizedDiskPath } from './fileDrag';
import type { FileEntry, FileMoveTask, FileRoot } from './workspaceFiles';
const roots: FileRoot[] = [{ id: 'r', name: 'scripts', directory: '/scripts', online: true, extensions: [] }, { id: 's', name: 'other', directory: '/other', online: true, extensions: [] }];
const file = (path: string, values: Partial<FileEntry> = {}): FileEntry => ({ rootId: 'r', path, name: path.split('/').at(-1)!, directory: false, ...values });
const folder = (path: string, values: Partial<FileEntry> = {}) => file(path, { directory: true, ...values });
const task: FileMoveTask = { id: 't', source: '/scripts/busy.sql', target: '/other/busy.sql', targetRootId: 's', targetPath: 'busy.sql', status: 'running', stage: 'copying' };
describe('workspace file drag eligibility', () => {
  it('allows file/folder moves into folders and other roots, but never ordering between files', () => {
    expect(canMoveEntry(file('a.sql'), folder('nested'), roots, [])).toBe(true);
    expect(canMoveEntry(folder('nested'), folder('', { rootId: 's', root: true }), roots, [])).toBe(true);
    expect(canMoveEntry(file('a.sql'), file('b.sql'), roots, [])).toBe(false);
    expect(canMoveEntry(file('a.sql'), folder('', { root: true }), roots, [])).toBe(false);
    expect(canMoveEntry(folder('nested'), folder('nested/deep'), roots, [])).toBe(false);
    expect(canMoveEntry(folder('nested'), folder('nested'), roots, [])).toBe(false);
  });
  it('rejects roots, links, offline sources, busy paths and ancestors containing registered roots', () => {
    expect(canDragEntry(folder('', { root: true }), roots, [])).toBe(false);
    expect(canDragEntry(file('link', { symlink: true }), roots, [])).toBe(false);
    expect(canDragEntry(file('a.sql'), [{ ...roots[0], online: false }], [])).toBe(false);
    expect(canDragEntry(file('busy.sql'), roots, [task])).toBe(false);
    expect(canMoveEntry(file('a.sql'), folder('nested', { symlink: true }), roots, [])).toBe(false);
    expect(canDragEntry(folder('nested'), [...roots, { ...roots[1], directory: '/scripts/nested/registered' }], [])).toBe(false);
    expect(canOpenDraggedFile(folder('nested'), roots, [])).toBe(false);
    expect(canOpenDraggedFile(file('a.sql'), roots, [])).toBe(true);
  });
  it('compares physical paths across overlapping roots, Windows case and UNC roots', () => {
    const windows = [{ ...roots[0], directory: 'C:\\Scripts' }, { ...roots[1], directory: 'c:/SCRIPTS/./nested' }];
    expect(canMoveEntry(file('nested/a.sql'), folder('', { rootId: 's', root: true }), windows, [])).toBe(false);
    const unc = [{ ...roots[0], directory: '\\\\Host\\Share\\Scripts' }, { ...roots[1], directory: '//HOST/SHARE/scripts/nested' }];
    expect(canMoveEntry(file('nested/a.sql'), folder('', { rootId: 's', root: true }), unc, [])).toBe(false);
    expect(normalizedDiskPath('/scripts/a/../nested//')).toBe('/scripts/nested');
  });
});
