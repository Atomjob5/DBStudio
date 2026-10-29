export interface JvmMemory { used: number | null; committed: number | null; max: number | null }
export interface JvmSample {
  processId: string; startedAt: number; javaVersion: string; javaVendor: string; uptimeMs: number;
  cpuPercent: number | null; heap: JvmMemory; nonHeap: JvmMemory; threadCount: number | null;
  collectors: string[]; gcCount: number | null; gcTimeMs: number | null;
}
export interface JvmGcRequest {
  id: string; status: "running" | "completed" | "failed"; requestedAt: number;
  finishedAt?: number; durationMs?: number; before?: JvmSample; after?: JvmSample; message?: string;
  source?: "manual" | "automatic";
}
export interface JvmMetrics extends JvmSample {
  sampledAt: number; gcAvailable: boolean; gcUnavailableReason: string | null;
  gcRunning: boolean; gcCooldownUntil: number; lastGc: JvmGcRequest | null;
  autoGcPending?: boolean; autoGcPendingReason?: "merging" | "busy" | "cooldown" | null;
}
export interface JvmHistoryPoint {
  time: number; cpu: number | null; used: number | null; committed: number | null;
}
export function appendJvmHistory(history: JvmHistoryPoint[], sample: JvmMetrics, interrupted = false): JvmHistoryPoint[] {
  const points = history.filter(point => point.time > sample.sampledAt - 300_000 && point.time < sample.sampledAt);
  const previous = points.at(-1);
  if (previous && (interrupted || sample.sampledAt - previous.time > 2500)) {
    points.push({ time: previous.time + Math.min(1000, (sample.sampledAt - previous.time) / 2), cpu: null, used: null, committed: null });
  }
  points.push({ time: sample.sampledAt, cpu: sample.cpuPercent, used: sample.heap.used, committed: sample.heap.committed });
  return points.slice(-300);
}
export function memoryLabel(bytes: number | null | undefined): string {
  if (bytes == null || !Number.isFinite(bytes) || bytes < 0) return "—";
  return bytes >= 1024 ** 3 ? `${(bytes / 1024 ** 3).toFixed(2)} GiB` : `${(bytes / 1024 ** 2).toFixed(1)} MiB`;
}
