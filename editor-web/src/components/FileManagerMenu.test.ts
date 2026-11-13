import { afterEach, describe, expect, it } from 'vitest';
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils';
import ElementPlus, { ElMenu, ElSubMenu } from 'element-plus';
import FileManagerMenu from './FileManagerMenu.vue';
import { FILE_SORT_FIELDS } from '../files/fileTreePresentation';

let wrapper: VueWrapper;
afterEach(() => { wrapper?.unmount(); document.body.innerHTML = ''; });
function setup() {
  wrapper = mount(FileManagerMenu, { attachTo: document.body, props: {
    visible: true, x: 2000, y: 2000, showSort: true, sortField: 'modifiedAt', sortDirection: 'desc',
    actions: [{ id: 'refresh', label: '刷新', disabled: false }, { id: 'delete', label: '删除', disabled: true }],
  }, global: { plugins: [ElementPlus] } });
}
describe('file manager menu', () => {
  it('changes each field independently from the direction and exposes one submenu', async () => {
    setup(); await flushPromises();
    expect(wrapper.findAllComponents(ElSubMenu)).toHaveLength(1);
    for (const field of FILE_SORT_FIELDS) {
      wrapper.findComponent(ElMenu).vm.$emit('select', `field:${field.value}`);
      expect(wrapper.emitted('sort')?.at(-1)).toEqual([`${field.value}:desc`]);
    }
    for (const direction of ['asc', 'desc']) {
      wrapper.findComponent(ElMenu).vm.$emit('select', `direction:${direction}`);
      expect(wrapper.emitted('sort')?.at(-1)).toEqual([`modifiedAt:${direction}`]);
    }
    wrapper.findComponent(ElMenu).vm.$emit('select', 'delete');
    expect(wrapper.emitted('command')).toBeUndefined();
    wrapper.findComponent(ElMenu).vm.$emit('select', 'refresh');
    expect(wrapper.emitted('command')).toEqual([['refresh']]);
  });
  it('fits the viewport and dismisses on outside pointer, resize, scroll and Escape', async () => {
    setup(); await flushPromises();
    const host = document.querySelector<HTMLElement>('.file-manager-menu')!;
    expect(parseFloat(host.style.left)).toBeLessThan(window.innerWidth);
    expect(parseFloat(host.style.top)).toBeLessThan(window.innerHeight);
    document.body.dispatchEvent(new Event('pointerdown', { bubbles: true }));
    window.dispatchEvent(new Event('resize'));
    document.body.dispatchEvent(new Event('scroll'));
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    expect(wrapper.emitted('close')).toEqual([[], [], [], [true]]);
    await wrapper.setProps({ visible: false });
    document.body.dispatchEvent(new Event('pointerdown', { bubbles: true }));
    expect(wrapper.emitted('close')).toHaveLength(4);
  });
});
