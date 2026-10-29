import { afterEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import ElementPlus, { ElMessageBox } from 'element-plus';
import JvmResourcePanel from './JvmResourcePanel.vue';
import { rpc } from '../bridge/rpc';
import type { JvmMetrics } from '../jvmResources';

const sample: JvmMetrics = {
  processId: '123', startedAt: 1, javaVersion: '1.8.0', javaVendor: 'Test', uptimeMs: 5000, cpuPercent: 12.5,
  heap: { used: 128 * 1024 ** 2, committed: 256 * 1024 ** 2, max: 1024 ** 3 },
  nonHeap: { used: 40 * 1024 ** 2, committed: 50 * 1024 ** 2, max: null }, threadCount: 20,
  collectors: ['G1'], gcCount: 2, gcTimeMs: 5, sampledAt: 1000, gcAvailable: true, gcUnavailableReason: null,
  gcRunning: false, gcCooldownUntil: 0, lastGc: null
};
const mounted: ReturnType<typeof mount>[] = [];
function panel(active = true) {
  const wrapper = mount(JvmResourcePanel, { props: { active }, global: { plugins: [ElementPlus],
    stubs: { JvmResourceCharts: { props: ['history', 'metrics'], template: '<div data-chart>chart</div>' } } } });
  mounted.push(wrapper); return wrapper;
}
afterEach(() => { mounted.splice(0).forEach(w => w.unmount()); vi.restoreAllMocks(); vi.useRealTimers(); });

describe('JVM resource panel', () => {
  it('polls only while open, pauses hidden pages and drops late responses without overlapping', async () => {
    vi.useFakeTimers();
    let resolve!: (value: JvmMetrics) => void;
    const request = vi.spyOn(rpc, 'request').mockImplementation(() => new Promise(r => { resolve = r as typeof resolve; }));
    const wrapper = panel();
    await vi.advanceTimersByTimeAsync(6000);
    expect(request).toHaveBeenCalledTimes(1);
    await wrapper.setProps({ active: false }); resolve(sample); await flushPromises();
    expect(wrapper.text()).not.toContain('JVM 线程 20');
    request.mockResolvedValue({ ...sample });
    await wrapper.setProps({ active: true }); await flushPromises();
    expect(wrapper.text()).toContain('JVM 线程 20');
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden');
    document.dispatchEvent(new Event('visibilitychange'));
    const calls = request.mock.calls.length;
    await vi.advanceTimersByTimeAsync(4000); expect(request).toHaveBeenCalledTimes(calls);
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    document.dispatchEvent(new Event('visibilitychange')); await flushPromises();
    expect(request).toHaveBeenCalledTimes(calls + 1);
  });

  it('keeps the latest values on failure and resumes without a stream connection', async () => {
    vi.useFakeTimers();
    const request = vi.spyOn(rpc, 'request').mockResolvedValue(sample);
    const wrapper = panel(); await flushPromises();
    request.mockRejectedValue(new Error('offline'));
    await vi.advanceTimersByTimeAsync(1000); await flushPromises();
    expect(wrapper.text()).toContain('数据已过期'); expect(wrapper.text()).toContain('JVM 线程 20');
    request.mockResolvedValue({ ...sample, sampledAt: 4000 });
    await vi.advanceTimersByTimeAsync(1000); await flushPromises();
    expect(wrapper.text()).toContain('每秒采样');
    expect(wrapper.findComponent({ name: 'JvmResourceCharts' }).exists() || wrapper.find('[data-chart]').exists()).toBe(true);
  });

  it('disposes charts while folded and clears all history across twenty close/open cycles', async () => {
    vi.spyOn(rpc, 'request').mockImplementation(async () => ({ ...sample, sampledAt: Date.now() }) as never);
    const wrapper = panel(); await flushPromises();
    await wrapper.get('[aria-label="折叠或展开资源概览"]').trigger('click');
    expect(wrapper.find('[data-chart]').exists()).toBe(false);
    expect(wrapper.text()).toContain('CPU 12.5%');
    for (let i = 0; i < 20; i++) {
      await wrapper.setProps({ active: false }); await wrapper.setProps({ active: true }); await flushPromises();
      expect(wrapper.findAll('[data-chart]')).toHaveLength(1);
      // The exposed render state must not carry samples from a previously closed panel.
      expect((wrapper.vm as unknown as { history: unknown[] }).history).toHaveLength(1);
    }
  });

  it('confirms GC, shows increased memory honestly and enforces cooldown', async () => {
    const gc = { id: 'request', status: 'completed' as const, requestedAt: Date.now(), durationMs: 2,
      before: sample, after: { ...sample, heap: { ...sample.heap, used: 150 * 1024 ** 2 } } };
    vi.spyOn(rpc, 'request').mockImplementation(async type => type === 'jvm.gc' ? gc as never
      : { ...sample, gcCooldownUntil: 0 } as never);
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never);
    const wrapper = panel(); await flushPromises();
    vi.mocked(rpc.request).mockImplementation(async type => type === 'jvm.gc' ? gc as never
      : { ...sample, lastGc: gc, gcCooldownUntil: Date.now() + 30_000 } as never);
    await wrapper.get('button.el-button').trigger('click'); await flushPromises();
    expect(confirm).toHaveBeenCalledTimes(1);
    expect(wrapper.text()).toContain('GC 请求调用已完成');
    expect(wrapper.text()).toContain('128.0 MiB → 150.0 MiB');
    expect(wrapper.get('button.el-button').attributes('disabled')).toBeDefined();
  });

  it('never posts after cancellation or when explicit GC is disabled', async () => {
    const request = vi.spyOn(rpc, 'request').mockResolvedValue(sample);
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel');
    const wrapper = panel(); await flushPromises();
    await wrapper.get('button.el-button').trigger('click'); await flushPromises();
    expect(request.mock.calls.filter(c => c[0] === 'jvm.gc')).toHaveLength(0);
    request.mockResolvedValue({ ...sample, gcAvailable: false, gcUnavailableReason: '已禁用显式 GC' });
    await wrapper.setProps({ active: false }); await wrapper.setProps({ active: true }); await flushPromises();
    expect(wrapper.get('button.el-button').attributes('disabled')).toBeDefined();
    expect(wrapper.text()).toContain('已禁用显式 GC'); expect(confirm).toHaveBeenCalledTimes(1);
  });

  it('checks server state after an uncertain POST without submitting again', async () => {
    vi.useFakeTimers();
    let submitted = false;
    const request = vi.spyOn(rpc, 'request').mockImplementation(async type => {
      if (type === 'jvm.gc') { submitted = true; throw new Error('timeout'); }
      return { ...sample, gcRunning: submitted, lastGc: submitted
        ? { id: 'accepted', status: 'running', requestedAt: Date.now() } : null } as never;
    });
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never);
    const wrapper = panel(); await flushPromises();
    await wrapper.get('button.el-button').trigger('click'); await flushPromises();
    await vi.advanceTimersByTimeAsync(3000); await flushPromises();
    expect(request.mock.calls.filter(c => c[0] === 'jvm.gc')).toHaveLength(1);
    expect(wrapper.text()).toContain('垃圾回收请求调用中');
    expect(wrapper.get('button.el-button').attributes('disabled')).toBeDefined();
  });

  it('ticks the cooldown inside the button independently of slow samples, including while folded', async () => {
    vi.useFakeTimers(); vi.setSystemTime(100_000);
    const deadline = Date.now() + 30_000;
    const request = vi.spyOn(rpc, 'request').mockResolvedValue({ ...sample, gcCooldownUntil: deadline,
      lastGc: { id: 'other-window', status: 'completed', requestedAt: 90_000, durationMs: 2, before: sample, after: sample } });
    const wrapper = panel(); await flushPromises();
    const button = () => wrapper.get('button.el-button');
    expect(button().text()).toBe('内存回收（30s）');
    expect(button().attributes('title')).not.toContain('冷却');
    expect(wrapper.find('.jvm-gc-feedback').text()).not.toContain('冷却');
    let resolve!: (value: JvmMetrics) => void;
    request.mockImplementation(() => new Promise(r => { resolve = r as typeof resolve; }));
    await vi.advanceTimersByTimeAsync(3000);
    expect(request).toHaveBeenCalledTimes(2);
    expect(button().text()).toBe('内存回收（27s）');
    await wrapper.get('[aria-label="折叠或展开资源概览"]').trigger('click');
    await vi.advanceTimersByTimeAsync(2000);
    expect(button().text()).toBe('内存回收（25s）');
    await wrapper.setProps({ active: false });
    expect(vi.getTimerCount()).toBe(0);
    resolve(sample); await flushPromises();
    await vi.advanceTimersByTimeAsync(35_000);
    request.mockResolvedValue({ ...sample, gcCooldownUntil: deadline });
    await wrapper.setProps({ active: true }); await flushPromises();
    expect(button().text()).toBe('内存回收');
  });

  it('recomputes after hidden pages and does not enable GC when stale data counts down to zero', async () => {
    vi.useFakeTimers(); vi.setSystemTime(100_000);
    const request = vi.spyOn(rpc, 'request').mockResolvedValue({ ...sample, gcCooldownUntil: 105_000 });
    const wrapper = panel(); await flushPromises();
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden');
    document.dispatchEvent(new Event('visibilitychange')); await flushPromises();
    expect(vi.getTimerCount()).toBe(0);
    await vi.advanceTimersByTimeAsync(3000);
    expect(wrapper.get('button.el-button').text()).toBe('内存回收（5s）');
    request.mockRejectedValue(new Error('offline'));
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    document.dispatchEvent(new Event('visibilitychange')); await flushPromises();
    expect(wrapper.get('button.el-button').text()).toBe('内存回收（2s）');
    await vi.advanceTimersByTimeAsync(2000); await flushPromises();
    expect(wrapper.get('button.el-button').text()).toBe('内存回收');
    expect(wrapper.get('button.el-button').attributes('disabled')).toBeDefined();
    expect(wrapper.text()).toContain('数据已过期');
  });
});
