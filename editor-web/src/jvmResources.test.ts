import { describe, expect, it } from 'vitest';
import { appendJvmHistory, memoryLabel, type JvmMetrics } from './jvmResources';

export const sample: JvmMetrics = {
  processId: '123', startedAt: 1, javaVersion: '1.8.0', javaVendor: 'Test', uptimeMs: 5000, cpuPercent: 12.5,
  heap: { used: 128 * 1024 ** 2, committed: 256 * 1024 ** 2, max: 1024 ** 3 },
  nonHeap: { used: 40 * 1024 ** 2, committed: 50 * 1024 ** 2, max: null }, threadCount: 20,
  collectors: ['G1'], gcCount: 2, gcTimeMs: 5, sampledAt: 1000, gcAvailable: true, gcUnavailableReason: null,
  gcRunning: false, gcCooldownUntil: 0, lastGc: null
};
describe('JVM resource history', () => {
  it('bounds history by both time and count and inserts gaps without inventing zeroes', () => {
    let history = appendJvmHistory([], sample);
    history = appendJvmHistory(history, { ...sample, sampledAt: 5000, cpuPercent: null });
    expect(history[1]).toEqual({ time: 2000, cpu: null, used: null, committed: null });
    for (let i = 6; i <= 600; i++) history = appendJvmHistory(history, { ...sample, sampledAt: i * 1000 });
    expect(history).toHaveLength(300);
    expect(history[0].time).toBe(301000);
    history = appendJvmHistory(history, { ...sample, sampledAt: 1_000_000 });
    expect(history).toHaveLength(1);
  });
  it('formats unavailable memory separately from zero and chooses explicit units', () => {
    expect(memoryLabel(null)).toBe('—'); expect(memoryLabel(-1)).toBe('—');
    expect(memoryLabel(0)).toBe('0.0 MiB'); expect(memoryLabel(1024 ** 3)).toBe('1.00 GiB');
  });
});
