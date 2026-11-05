import { beforeEach, describe, expect, it } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { useSettingsStore } from './settings';
beforeEach(() => setActivePinia(createPinia()));
describe('file presentation preferences', () => {
  it('restores sort and recent height and supplies safe defaults for old settings', () => {
    const settings = useSettingsStore();
    settings.initialize({ 'files.sortField': 'createdAt', 'files.sortDirection': 'desc', 'layout.fileRecentHeight': '240.5' }, []);
    expect([settings.fileSortField, settings.fileSortDirection, settings.fileRecentHeight]).toEqual(['createdAt', 'desc', 240.5]);
    settings.initialize({ 'files.sortField': 'unknown', 'layout.fileRecentHeight': 'NaN' }, []);
    expect([settings.fileSortField, settings.fileSortDirection, settings.fileRecentHeight]).toEqual(['name', 'asc', 160]);
  });
});
