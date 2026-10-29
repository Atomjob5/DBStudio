<template>
  <section class="jvm-resources" aria-label="Java后端资源">
    <header class="jvm-resource-header">
      <button class="jvm-resource-toggle" type="button" :aria-expanded="expanded" aria-label="折叠或展开资源概览" @click="expanded = !expanded">
        <el-icon :class="{ expanded }"><ChevronRightIcon /></el-icon><strong>Java 后端资源</strong>
      </button>
      <span class="jvm-sampling" :class="{ stale }" role="status">{{ samplingLabel }}</span>
      <span v-if="!expanded && metrics" class="jvm-collapsed-summary">CPU {{ percent(metrics.cpuPercent) }} · 堆 {{ memoryLabel(metrics.heap.used) }}</span>
      <el-button class="jvm-gc-button" size="small" :loading="posting || metrics?.gcRunning" :disabled="!canGc" :title="gcHint" @click="requestGc">{{ gcButtonLabel }}</el-button>
    </header>
    <template v-if="expanded">
      <JvmResourceCharts v-if="metrics && visiblePage" :metrics="metrics" :history="history" />
      <div v-else class="jvm-resource-empty">{{ metrics ? '页面恢复可见后继续采样' : stale ? '资源数据暂不可用，正在重试…' : '正在采集 Java 资源…' }}</div>
      <div v-if="metrics" class="jvm-resource-details">
        <span>非堆 {{ memoryLabel(metrics.nonHeap.used) }}</span><span>JVM 线程 {{ metrics.threadCount ?? '—' }}</span>
        <span>GC {{ metrics.gcCount ?? '—' }} 次 · {{ metrics.gcTimeMs == null ? '—' : `${(metrics.gcTimeMs / 1000).toFixed(2)} s` }}</span>
        <button type="button" @click="showDetails = !showDetails" :aria-expanded="showDetails">运行环境{{ showDetails ? ' −' : ' ＋' }}</button>
      </div>
      <div v-if="showDetails && metrics" class="jvm-runtime-info">{{ metrics.javaVendor }} · Java {{ metrics.javaVersion }} · PID {{ metrics.processId }} · 运行 {{ Math.floor(metrics.uptimeMs / 60000) }} 分钟 · {{ metrics.collectors.join(' / ') }}</div>
      <div v-if="autoGcFeedback" class="jvm-gc-feedback" role="status">{{ autoGcFeedback }}</div>
      <div v-if="gcFeedback" class="jvm-gc-feedback" role="status">{{ gcFeedback }}</div>
      <div v-else-if="metrics && !metrics.gcAvailable" class="jvm-gc-feedback">{{ metrics.gcUnavailableReason }}</div>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { ElMessageBox } from "element-plus";
import { ChevronRightIcon } from "../icons";
import { rpc } from "../bridge/rpc";
import { appendJvmHistory, memoryLabel, type JvmGcRequest, type JvmHistoryPoint, type JvmMetrics } from "../jvmResources";
const JvmResourceCharts = defineAsyncComponent(() => import("./JvmResourceCharts.vue"));
const props = defineProps<{ active: boolean }>();
const metrics = shallowRef<JvmMetrics>();
const history = shallowRef<JvmHistoryPoint[]>([]);
const expanded = ref(true), showDetails = ref(false), stale = ref(false), posting = ref(false);
const visiblePage = ref(document.visibilityState !== "hidden");
const errorFeedback = ref("");
const uncertain = ref(false);
const confirming = ref(false);
const now = ref(Date.now());
let timer: number | undefined;
let countdownTimer: number | undefined;
let generation = 0;
let pending = false;
let disposed = false;
let interrupted = false;
let gcRevision = 0;
function percent(value: number | null): string { return value == null ? "—" : `${value.toFixed(1)}%`; }
const cooldownSeconds = computed(() => Math.max(0, Math.ceil(((metrics.value?.gcCooldownUntil ?? 0) - now.value) / 1000)));
const gcButtonLabel = computed(() => posting.value || metrics.value?.gcRunning ? '正在请求…'
  : cooldownSeconds.value ? `内存回收（${cooldownSeconds.value}s）` : '内存回收');
const canGc = computed(() => Boolean(metrics.value?.gcAvailable && !metrics.value.gcRunning && !posting.value && !confirming.value && !stale.value && !cooldownSeconds.value && !uncertain.value));
const gcHint = computed(() => !metrics.value?.gcAvailable ? metrics.value?.gcUnavailableReason ?? '等待资源采样'
  : '向整个 Java 进程请求一次垃圾回收');
const samplingLabel = computed(() => stale.value ? `数据已过期${metrics.value ? ` · ${new Date(metrics.value.sampledAt).toLocaleTimeString()}` : ''}`
  : !visiblePage.value ? '采样已暂停' : metrics.value ? '每秒采样' : '等待采样');
const gcFeedback = computed(() => {
  if (errorFeedback.value) return errorFeedback.value;
  const gc = metrics.value?.lastGc;
  if (!gc) return '';
  const prefix = gc.source === 'automatic' ? '自动 GC' : 'GC';
  if (gc.status === 'running') return `${gc.source === 'automatic' ? '自动' : ''}垃圾回收请求调用中，Java 进程可能短暂停顿…`;
  if (gc.status === 'failed') return `${prefix}：${gc.message ?? '垃圾回收请求调用失败'}`;
  return `${prefix} 请求调用已完成 · ${gc.durationMs ?? '—'} ms · 堆占用 ${memoryLabel(gc.before?.heap.used)} → ${memoryLabel(gc.after?.heap.used)}`;
});
const autoGcFeedback = computed(() => {
  if (!metrics.value?.autoGcPending) return '';
  if (metrics.value.autoGcPendingReason === 'busy') return '自动内存回收：等待任务空闲';
  if (metrics.value.autoGcPendingReason === 'cooldown') return '自动内存回收：等待冷却';
  return '自动内存回收：等待合并释放事件';
});
function clearCountdown(): void { if (countdownTimer !== undefined) window.clearInterval(countdownTimer); countdownTimer = undefined; }
function syncCountdown(): void {
  clearCountdown(); now.value = Date.now();
  if (disposed || !props.active || !visiblePage.value || !cooldownSeconds.value) return;
  countdownTimer = window.setInterval(() => {
    now.value = Date.now();
    if (!cooldownSeconds.value) clearCountdown();
  }, 1000);
}
watch([() => props.active, visiblePage, () => metrics.value?.gcCooldownUntil], syncCountdown, { immediate: true });
function clearTimer(): void { if (timer !== undefined) window.clearTimeout(timer); timer = undefined; }
function schedule(): void {
  clearTimer();
  if (!disposed && props.active && visiblePage.value) timer = window.setTimeout(() => { void sample(); }, 1000);
}
async function sample(): Promise<void> {
  if (pending || disposed || !props.active || !visiblePage.value) return;
  pending = true; const version = generation, revision = gcRevision;
  try {
    const result = await rpc.request<JvmMetrics>('jvm.metrics', {}, 5000);
    if (version !== generation || revision !== gcRevision || disposed || !props.active || !visiblePage.value) return;
    if (metrics.value && result.startedAt !== metrics.value.startedAt) history.value = [];
    metrics.value = result; now.value = Date.now(); stale.value = false;
    history.value = appendJvmHistory(history.value, result, interrupted); interrupted = false;
    if (uncertain.value) { uncertain.value = false; errorFeedback.value = ''; }
  } catch {
    if (version === generation && !disposed && props.active) { stale.value = true; interrupted = true; }
  } finally { pending = false; schedule(); }
}
async function requestGc(): Promise<void> {
  if (!canGc.value) return;
  const version = generation;
  confirming.value = true;
  try { await ElMessageBox.confirm('此操作作用于整个 Java 进程，可能引起暂停，无法回收仍被结果集引用的数据。是否请求垃圾回收？', '内存回收',
    { type: 'warning', confirmButtonText: '请求回收', cancelButtonText: '取消' }); } catch { return; }
  finally { confirming.value = false; }
  if (version !== generation || !props.active || !canGc.value) return;
  posting.value = true; gcRevision++; errorFeedback.value = ''; clearTimer();
  try {
    const request = await rpc.request<JvmGcRequest>('jvm.gc', {}, 5000);
    if (version === generation && metrics.value) {
      metrics.value = { ...metrics.value, lastGc: request, gcRunning: request.status === 'running' };
      uncertain.value = true;
    }
  } catch (error) {
    if (version === generation) {
      uncertain.value = true;
      errorFeedback.value = `${error instanceof Error ? error.message : '请求未确认'}；正在核对服务端状态，不会自动重试。`;
    }
  } finally { posting.value = false; if (version === generation) { clearTimer(); void sample(); } }
}
function refreshState(): void {
  generation++; clearTimer();
  if (!props.active) {
    history.value = []; metrics.value = undefined; stale.value = false; showDetails.value = false;
    expanded.value = true; errorFeedback.value = ''; uncertain.value = false;
  } else if (visiblePage.value) void sample();
}
function visibilityChanged(): void { interrupted = true; visiblePage.value = document.visibilityState !== 'hidden'; refreshState(); }
document.addEventListener('visibilitychange', visibilityChanged);
watch(() => props.active, refreshState, { immediate: true });
onBeforeUnmount(() => { disposed = true; generation++; clearTimer(); clearCountdown(); document.removeEventListener('visibilitychange', visibilityChanged); });
</script>

<style scoped>
.jvm-resources { flex: 0 0 auto; display: flex; flex-direction: column; gap: 8px; color: var(--db-text); }
.jvm-resource-header { display: flex; align-items: center; gap: 10px; min-height: 28px; flex-wrap: wrap; }
.jvm-resource-toggle { display: flex; align-items: center; gap: 5px; padding: 0; border: 0; background: none; color: inherit; cursor: pointer; font: inherit; font-size: 12px; }
.jvm-resource-toggle .expanded { transform: rotate(90deg); }
.jvm-resource-toggle strong { font-weight: 650; }
.jvm-gc-button { min-width: 144px; height: var(--task-control-height, 28px); font-variant-numeric: tabular-nums; }
.jvm-sampling { flex: 1; color: var(--db-muted); font-size: 10px; }
.jvm-sampling.stale { color: var(--el-color-warning); }
.jvm-collapsed-summary { font-size: 11px; color: var(--db-muted); }
.jvm-resource-details { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; font-size: 11px; color: var(--db-muted); }
.jvm-resource-details button { margin-left: auto; padding: 0; border: 0; background: none; color: var(--el-color-primary); cursor: pointer; font: inherit; }
.jvm-runtime-info, .jvm-gc-feedback { font-size: 10px; color: var(--db-muted); overflow-wrap: anywhere; }
.jvm-resource-empty { height: 137px; display: grid; place-items: center; font-size: 12px; color: var(--db-muted); background: var(--db-bg); border-radius: 10px; }
</style>
