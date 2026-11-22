<template>
  <div class="jvm-chart-cards">
    <article v-for="kind in kinds" :key="kind" class="jvm-chart-card" :aria-label="kind === 'cpu' ? 'Java CPU历史' : 'Java堆内存历史'">
      <header><strong>{{ kind === 'cpu' ? 'CPU' : '堆内存' }}</strong>
        <span>{{ kind === 'cpu' ? '占整机可用 CPU' : '已用 / 上限' }}</span></header>
      <div class="jvm-chart-content">
        <VChart :ref="value => bind(kind, value)" :option="options(kind)" :init-options="{ renderer: 'svg' }"
          :autoresize="{ throttle: 150 }" manual-update class="jvm-chart" />
      </div>
      <div class="jvm-chart-caption">{{ kind === 'cpu' ? `${percent(metrics.cpuPercent)} · 最近 5 分钟` : `${memoryLabel(metrics.heap.used)} / ${memoryLabel(metrics.heap.max)} · 实线已用 / 虚线已提交（MiB）` }}</div>
    </article>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, shallowRef, watch } from "vue";
import VChart from "vue-echarts";
import { use } from "echarts/core";
import { GaugeChart, LineChart } from "echarts/charts";
import { GridComponent, TooltipComponent, MarkLineComponent } from "echarts/components";
import { SVGRenderer } from "echarts/renderers";
import type { EChartsCoreOption } from "echarts/core";
import { memoryLabel, type JvmHistoryPoint, type JvmMetrics } from "../jvmResources";

use([GaugeChart, LineChart, GridComponent, TooltipComponent, MarkLineComponent, SVGRenderer]);
const props = defineProps<{ metrics: JvmMetrics; history: JvmHistoryPoint[] }>();
const kinds = ["cpu", "heap"] as const;
type Kind = typeof kinds[number];
type Chart = { setOption: (option: EChartsCoreOption, settings: { replaceMerge: string[] }) => void };
const charts: Partial<Record<Kind, Chart>> = {};
function bind(kind: Kind, instance: unknown): void { if (instance) charts[kind] = instance as Chart; else delete charts[kind]; }
const colors = shallowRef({ text: "#606266", line: "#1677ff", grid: "#dcdfe6", surface: "#f0f2f5", secondary: "#9ca3af", fontFamily: "sans-serif" });
const heapPercent = computed(() => props.metrics.heap.max != null && props.metrics.heap.max > 0 && props.metrics.heap.used != null
  ? Math.min(100, 100 * props.metrics.heap.used / props.metrics.heap.max) : null);
function percent(value: number | null): string { return value == null ? "—" : `${value.toFixed(1)}%`; }
function timeLabel(value: number): string {
  const date = new Date(value);
  return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`;
}
function options(kind: Kind): EChartsCoreOption {
  const cpu = kind === "cpu";
  const value = cpu ? props.metrics.cpuPercent : heapPercent.value;
  const c = colors.value;
  const series: Record<string, unknown>[] = [];
  if (cpu || heapPercent.value != null) series.push({ id: 'gauge', type: "gauge", center: ["14%", "52%"], radius: "79%",
    startAngle: 90, endAngle: -270, min: 0, max: 100, pointer: { show: false },
    progress: { show: true, roundCap: true, width: 7 }, axisLine: { roundCap: true, lineStyle: { width: 7, color: [[1, c.surface]] } },
    axisTick: { show: false }, splitLine: { show: false }, axisLabel: { show: false }, title: { show: false },
    detail: { offsetCenter: [0, 0], fontSize: 15, fontWeight: 650, color: c.text, formatter: () => percent(value) },
    itemStyle: { color: value != null && value >= 90 ? "#ef4444" : value != null && value >= 75 ? "#e6a23c" : c.line },
    data: [{ value: value ?? 0 }] });
  const line = (name: string, field: "cpu" | "used" | "committed", secondary = false) => ({
    id: secondary ? 'committed' : 'main', name, type: "line", xAxisIndex: 0, yAxisIndex: 0, showSymbol: false, connectNulls: false,
    lineStyle: { width: secondary ? 1 : 1.5, type: secondary ? "dashed" : "solid" },
    itemStyle: { color: secondary ? c.secondary : c.line },
    areaStyle: secondary ? undefined : { opacity: .16 },
    data: props.history.map(point => [point.time, point[field] == null ? null : cpu ? point[field] : point[field]! / 1024 ** 2])
  });
  const main: Record<string, unknown> = line(cpu ? "CPU" : "已用", cpu ? "cpu" : "used");
  main.markLine = { data: [] };
  const gc = props.metrics.lastGc;
  if (!cpu && gc && props.history.length && gc.requestedAt >= props.history[0].time) main.markLine = {
    symbol: "none", silent: true, animation: false, label: { formatter: "GC 请求", fontSize: 10.5, color: c.text },
    lineStyle: { color: c.secondary, type: "dashed" }, data: [{ xAxis: gc.requestedAt }]
  };
  series.push(main);
  if (!cpu) series.push(line("已提交", "committed", true));
  const end = props.metrics.sampledAt;
  // Rich time labels use SVG's font shorthand. `10.5px inherit` is invalid CSS;
  // resolve the inherited family so the browser does not fall back to 16px.
  return { animation: false, textStyle: { color: c.text, fontFamily: c.fontFamily },
    tooltip: { trigger: "axis", confine: true, transitionDuration: 0, valueFormatter: (v: unknown) =>
      v == null ? "—" : cpu ? `${Number(v).toFixed(1)}%` : `${Number(v).toFixed(1)} MiB` },
    grid: { left: cpu || heapPercent.value != null ? "37%" : "13%", right: 8, top: 12, bottom: 20 },
    xAxis: { type: "time", min: end - 300_000, max: end, splitNumber: 2,
      axisLabel: { fontSize: 10.5, fontWeight: 400, lineHeight: 14, margin: 5, hideOverlap: true, color: c.text, formatter: timeLabel,
        rich: { primary: { fontSize: 10.5, fontWeight: 400, lineHeight: 14 } } },
      axisLine: { lineStyle: { color: c.grid } }, axisTick: { show: false } },
    yAxis: { type: "value", min: 0, max: cpu ? 100 : props.metrics.heap.max ? props.metrics.heap.max / 1024 ** 2 : null,
      splitNumber: 2, axisLabel: { fontSize: 10.5, fontWeight: 400, lineHeight: 14, color: c.text, formatter: cpu ? "{value}%" : "{value}" },
      splitLine: { lineStyle: { color: c.grid, opacity: .45 } } }, series };
}
function update(): void { for (const kind of kinds) charts[kind]?.setOption(options(kind), { replaceMerge: ['series'] }); }
function theme(): void {
  const style = getComputedStyle(document.documentElement);
  colors.value = { text: style.getPropertyValue("--db-text-secondary").trim() || "#606266",
    line: style.getPropertyValue("--el-color-primary").trim() || "#1677ff",
    grid: style.getPropertyValue("--db-border-soft").trim() || "#dcdfe6",
    surface: style.getPropertyValue("--db-border").trim() || "#e5e7eb", secondary: "#9ca3af", fontFamily: style.fontFamily || 'sans-serif' };
  update();
}
const observer = new MutationObserver(theme);
onMounted(() => { theme(); observer.observe(document.documentElement, { attributes: true, attributeFilter: ["class", "style", "data-theme"] }); });
onBeforeUnmount(() => { observer.disconnect(); });
watch(() => props.metrics, update, { flush: "post" });
</script>

<style scoped>
.jvm-chart-cards { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); gap: 10px; }
.jvm-chart-card { border: 1px solid var(--task-card-border, var(--db-border-soft)); border-radius: var(--task-card-radius, 10px); min-width: 0; padding: 8px 10px 5px; background: var(--task-card-bg, var(--db-surface)); }
.jvm-chart-card header { display: flex; align-items: baseline; justify-content: space-between; gap: 4px; color: var(--db-text); font-size: 12px; }
.jvm-chart-card header strong { font-weight: 650; }
.jvm-chart-card header span, .jvm-chart-caption { font-size: 10.5px; color: var(--db-muted); font-variant-numeric: tabular-nums; }
.jvm-chart { height: 94px; width: 100%; }
.jvm-chart-caption { text-align: center; min-height: 15px; line-height: 15px; margin-top: 2px; }
@media (max-width: 600px) { .jvm-chart-cards { grid-template-columns: 1fr; } }
</style>
