import { describe, expect, it } from 'vitest';
import { mount } from '@vue/test-utils';
import JvmResourceCharts from './JvmResourceCharts.vue';
import type { JvmMetrics } from '../jvmResources';

const metrics: JvmMetrics = {
  processId: '1', startedAt: 1, javaVersion: '21', javaVendor: 'Test', uptimeMs: 1,
  cpuPercent: null, heap: { used: 100, committed: 200, max: null }, nonHeap: { used: null, committed: null, max: null },
  threadCount: 1, collectors: [], gcCount: null, gcTimeMs: null, sampledAt: 5000,
  gcAvailable: false, gcUnavailableReason: 'unavailable', gcRunning: false, gcCooldownUntil: 0, lastGc: null
};
describe('JVM resource charts', () => {
  it('uses static SVG charts and omits the heap gauge when no valid denominator exists', () => {
    const wrapper = mount(JvmResourceCharts, { props: { metrics, history: [
      { time: 1000, cpu: 10, used: 100, committed: 200 },
      { time: 2000, cpu: null, used: null, committed: null },
      { time: 5000, cpu: null, used: 100, committed: 200 }
    ] }, global: { stubs: { Echarts: { name: 'ChartStub', props: ['option', 'initOptions', 'manualUpdate'],
      methods: { setOption() {} }, template: '<div />' } } } });
    const charts = wrapper.findAllComponents({ name: 'ChartStub' });
    expect(charts).toHaveLength(2);
    for (const chart of charts) {
      expect(chart.props('manualUpdate')).toBe('');
      expect(chart.props('initOptions')).toEqual({ renderer: 'svg' });
      expect(chart.props('option').animation).toBe(false);
      expect(chart.props('option').textStyle.fontFamily).not.toBe('inherit');
      const xAxis = chart.props('option').xAxis;
      expect(xAxis.axisLabel).toMatchObject({ fontSize: 10.5, fontWeight: 400, lineHeight: 14 });
      expect(xAxis.axisLabel.rich.primary).toMatchObject({ fontSize: 10.5, fontWeight: 400, lineHeight: 14 });
      expect(xAxis.axisLabel.formatter(new Date(2026, 9, 29, 10, 59).getTime())).toBe('10:59');
      expect(xAxis.axisLabel.formatter(new Date(2026, 9, 29, 11, 0).getTime())).toBe('11:00');
      expect(chart.props('option').yAxis.axisLabel).toMatchObject({ fontSize: 10.5, fontWeight: 400, lineHeight: 14 });
    }
    const heap = charts[1].props('option');
    expect(heap.series.every((s: { type: string }) => s.type === 'line')).toBe(true);
    expect(heap.series[0].connectNulls).toBe(false);
    expect(heap.series[0].data[1]).toEqual([2000, null]);
    wrapper.unmount();
  });
});
