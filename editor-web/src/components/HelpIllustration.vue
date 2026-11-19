<template>
  <svg ref="stage" role="img" :aria-label="topic.title + '操作示意'" viewBox="0 0 200 128"
       class="help-demo" :data-scene="demo.kind" :class="{ playing: inView && pageVisible && active }" :style="pointerPath">
    <title>{{ topic.title }}操作示意</title>
    <g class="cycle">
      <g v-if="demo.kind === 'workspace'">
        <g class="workspace-list">
          <rect class="panel" x="17" y="15" width="165" height="96" rx="9"/>
          <text x="27" y="34">选择工作空间</text>
          <rect class="shade" x="25" y="42" width="149" height="28" rx="5"/>
          <path class="workspace-glyph" d="M32 49h14v13H32z M32 53h14 M37 53v9"/>
          <text x="52" y="60">订单系统开发</text><text x="157" y="60">›</text>
          <rect class="shade" x="25" y="77" width="149" height="23" rx="4"/>
          <path class="line" d="M34 88h56"/>
        </g>
        <g class="workspace-open"><rect class="panel" x="10" y="15" width="180" height="98" rx="8"/>
          <rect class="shade" x="15" y="21" width="170" height="18" rx="3"/>
          <circle class="mark" cx="24" cy="30" r="3"/><text x="32" y="34">订单系统开发</text>
          <rect class="shade" x="15" y="44" width="38" height="62" rx="3"/>
          <path class="line" d="M21 53h22 M21 62h15 M21 71h20"/>
          <text x="62" y="57">查询 1</text><path class="rule" d="M58 63h121"/>
          <path class="line" d="M64 75h53 M64 86h82"/>
        </g>
      </g>
      <!-- Two panes share a divider. The editor moves into the space it releases. -->
      <g v-else-if="demo.kind === 'split'">
        <rect class="panel" x="8" y="15" width="184" height="98" rx="9"/>
        <g class="sidebar-width"><rect class="shade" x="12" y="20" width="70" height="88" rx="5"/>
          <path class="line" d="M20 34h44 M20 47h34 M20 60h39"/></g>
        <g class="divider"><path class="edge" d="M84 20v88"/><path class="line" d="M97 34h47 M97 46h66 M97 58h37"/></g>
      </g>

      <g v-else-if="demo.kind === 'columns'">
        <rect class="panel" x="8" y="20" width="184" height="89" rx="7"/>
        <g v-for="(col, i) in grid" :key="col[0]" :transform="'translate(' + (15 + i * 84) + ' 0)'">
          <g :class="i ? 'column-drag' : 'column-yield'">
            <rect v-if="i" class="drag-surface" x="0" y="25" width="82" height="73" rx="4"/>
            <rect :class="i ? 'selected' : 'shade'" x="0" y="26" width="82" height="21" rx="4"/>
            <text x="7" y="40">{{ col[0] }}</text><text x="7" y="65">{{ col[1] }}</text><text x="7" y="88">{{ col[2] }}</text><path class="rule" d="M2 73h78"/>
          </g>
        </g>

      </g>

      <g v-else-if="demo.kind === 'inspect'">
        <rect class="panel" x="6" y="17" width="185" height="87" rx="7"/>
        <text class="code" x="14" y="39">SELECT * FROM</text><text class="code" x="103" y="39">orders</text>
        <path class="line" d="M16 54h65 M16 65h40"/>
        <g class="early"><path class="edge" d="M103 42h37"/><rect class="shade" x="151" y="26" width="31" height="18" rx="4"/><text x="166" y="39" text-anchor="middle">{{ modifier }}</text></g>
        <g class="reveal"><rect class="float" x="73" y="50" width="116" height="60" rx="6"/>
          <text x="82" y="67">orders · 字段</text><path class="rule" d="M80 73h100"/><text class="code" x="82" y="91">order_id  BIGINT</text></g>
      </g>

      <g v-else-if="demo.kind === 'insert'">
        <rect class="panel" x="7" y="12" width="186" height="102" rx="7"/>
        <text class="code" x="14" y="30">INSERT INTO orders(amount)</text>
        <text class="code before" x="14" y="48">VALUES (80)</text>
        <text class="code reveal" x="14" y="48">VALUES (120)</text>
        <g class="opening"><path class="edge" d="M14 33h38"/><text x="58" y="46">{{ modifier }} + 点击</text></g>
        <g class="transient"><rect class="float" x="30" y="43" width="156" height="66" rx="5"/>
          <text x="38" y="58">INSERT 按字段编辑</text><text x="38" y="79">amount</text>
          <rect class="selected" x="96" y="64" width="58" height="19" rx="3"/>
          <text class="edit-old" x="103" y="78">80</text><text class="edit-new" x="103" y="78">120</text>
          <text x="109" y="101">应用到 SQL</text></g>
      </g>
      <g v-else-if="demo.kind === 'plan'">
        <rect class="panel" x="8" y="12" width="184" height="101" rx="7"/>
        <rect class="shade" x="15" y="19" width="66" height="22" rx="4"/>
        <text x="21" y="34">执行</text><path class="rule" d="M59 20v20"/><text x="65" y="34">▾</text>
        <g class="opening"><rect class="float" x="47" y="41" width="124" height="29" rx="4"/><text x="58" y="59">查看执行计划</text></g>
        <g class="plan-result"><text x="21" y="59">执行计划 1</text><path class="edge" d="M18 64h65"/>
          <text x="21" y="82">⊞ Nested loop</text>
          <text class="reveal" x="38" y="100">└ Index lookup</text></g>
      </g>
      <g v-else-if="demo.kind === 'binding'">
        <rect class="panel" x="8" y="16" width="184" height="95" rx="7"/>
        <text x="18" y="37">快捷键 · 主工具栏</text><path class="rule" d="M18 45h164"/>
        <text x="18" y="69">执行当前语句</text><rect class="shade" x="102" y="50" width="81" height="28" rx="5"/>
        <text class="until-click" x="133" y="68">F8</text><text class="transient" x="106" y="68">请按下快捷键…</text>
        <text class="reveal" x="130" y="68">F9</text><text class="transient" x="119" y="96">按下 F9</text>
      </g>
      <g v-else-if="demo.kind === 'diagnostic'">
        <rect class="panel" x="8" y="16" width="184" height="95" rx="7"/>
        <text class="code" x="18" y="47">SELECT (1 + 2</text>
        <path class="edge early" d="M62 51l2 -2 2 2 2 -2"/>
        <g class="reveal"><rect class="float" x="46" y="59" width="103" height="29" rx="5"/>
          <text x="56" y="78">括号不匹配</text></g>
      </g>

      <g v-else-if="gridScenes.includes(demo.kind)">
        <rect class="panel" x="9" y="16" width="181" height="96" rx="7"/>
        <rect class="shade" x="14" y="21" width="170" height="19" rx="3"/>
        <path class="rule" d="M98 22v79 M14 63h170 M14 85h170"/>
        <rect v-if="demo.kind === 'paste'" class="selected early" x="15" y="43" width="81" height="19" rx="2"/>
        <rect v-else-if="demo.kind === 'sql'" class="selected early" x="15" y="43" width="81" height="41" rx="3"/>
        <rect v-else class="selected selection-grow" x="15" y="43" width="167" height="41" rx="3"/>
        <rect v-if="demo.kind === 'paste'" class="selected reveal" x="15" y="43" width="167" height="41" rx="3"/>
        <g v-for="(col, i) in grid" :key="col[0]" :transform="'translate(' + (22 + i * 85) + ' 0)'">
          <text y="35">{{ col[0] }}</text><g :class="{ reveal: demo.kind === 'paste' }"><text y="57">{{ col[1] }}</text><text y="79">{{ col[2] }}</text></g>
        </g>
        <text v-if="demo.kind === 'paste'" x="18" y="103">编辑模式</text>
        <g v-if="demo.kind === 'paste'" class="opening"><rect class="float" x="39" y="36" width="135" height="33" rx="5"/>
          <text x="46" y="57">右键 · 按分隔符粘贴…</text></g>
        <g v-if="demo.kind === 'paste'" class="transient paste-preview">
          <rect class="float" x="73" y="14" width="119" height="83" rx="7"/>
          <text x="83" y="31">粘贴选项</text><g class="preview-rows"><text class="code" x="83" y="48">1001, 120</text><text class="code" x="83" y="62">1002, 80</text></g><text x="98" y="84">预览</text>
          <rect class="selected" x="143" y="69" width="41" height="21" rx="5"/><text x="153" y="84">确认</text>
        </g>
        <g v-if="demo.kind === 'sql'">
          <g class="transient"><rect class="float" x="53" y="47" width="138" height="49" rx="6"/>
            <text x="64" y="64">复制</text><rect class="selected" x="58" y="69" width="127" height="20" rx="4"/>
            <text x="64" y="83">复制为 SELECT 语句</text></g>
          <g class="reveal"><rect class="float" x="21" y="59" width="170" height="62" rx="6"/>
            <text class="code" x="29" y="76">SELECT * FROM orders</text><text class="code" x="29" y="92">WHERE order_id IN</text><text class="code" x="29" y="108">  (1001, 1002)</text></g>
        </g>
      </g>

      <g v-else-if="demo.kind === 'refresh'">
        <rect class="panel" x="10" y="18" width="179" height="91" rx="7"/>
        <path class="line" d="M20 32h60 M20 45h96 M20 57h77"/><rect class="shade" x="14" y="79" width="170" height="25" rx="4"/>
        <path class="refresh-icon" d="M47 87a7 7 0 1 0 2 7 M47 82v6h-6"/>
        <g class="transient"><rect class="float" x="41" y="17" width="92" height="65" rx="5"/>
          <text x="52" y="34">5 秒</text><rect class="selected" x="46" y="39" width="81" height="18" rx="3"/>
          <text x="52" y="52">10 秒</text><text x="52" y="73">30 秒</text></g>
        <text class="opening" x="93" y="95">右键设置周期</text>
        <text class="reveal" x="59" y="96">周期 · 10 秒</text>
      </g>

      <g v-else-if="demo.kind === 'charts'">
        <rect class="panel" x="10" y="17" width="180" height="29" rx="6"/>
        <text x="21" y="36">Java 后端资源</text><text x="168" y="36">⌄</text>
        <g class="early"><rect class="panel" x="10" y="49" width="180" height="64" rx="6"/>
          <text x="18" y="72">CPU</text><text x="18" y="98">堆</text>
          <path class="trace" pathLength="1" d="M52 72l21 -3 17 1 19 -12 18 10 20 -6 21 4"/>
          <path class="trace" pathLength="1" d="M52 100l20 -3 18 -4 20 -4 14 9 24 -4 20 -5"/>
          <circle class="mark reveal" cx="168" cy="66" r="3"/><circle class="mark reveal" cx="168" cy="89" r="3"/>
        </g>
      </g>

      <g v-else-if="'surface' in demo">
        <rect class="panel" x="10" y="16" width="180" height="96" rx="8"/>
        <template v-if="demo.kind === 'move'">
          <path class="line" d="M24 35h66"/><rect class="shade" x="36" y="70" width="139" height="34" rx="4"/>
          <text x="44" y="84">▾ {{ demo.target }}</text>
          <text class="file-move" x="29" y="56">{{ demo.surface }}</text>
        </template>
        <template v-else-if="demo.kind === 'suggest'">
          <text class="code before" x="20" y="45">{{ demo.surface }}▏</text>
          <g class="transient"><rect class="float" x="32" y="49" width="142" height="30" rx="4"/><text x="41" y="69">{{ demo.target }}</text></g>
          <text class="code reveal" x="20" y="45">{{ demo.result }}▏</text>
        </template>
        <template v-else-if="demo.kind === 'editor'">
          <rect class="shade" x="16" y="22" width="168" height="23" rx="4"/><text x="25" y="38">{{ demo.target }}</text>
          <text class="code before" x="22" y="70">{{ demo.surface }}</text>
          <text v-for="(line,i) in demo.result.split('↵')" :key="line" class="code reveal" x="22" :y="69+i*15">{{ line }}</text>
          <path class="line" d="M23 96h75"/>
        </template>
        <template v-else>
          <text x="21" y="36">{{ demo.surface }}</text><path class="rule" d="M20 44h160"/>
          <template v-if="demo.kind === 'menu' || demo.kind === 'context'">
            <text x="158" y="34">{{ demo.kind === "context" ? "右键" : "▾" }}</text><path class="line" d="M22 57h68 M22 70h96"/>
            <g class="transient"><rect class="float" x="56" y="39" width="130" height="44" rx="5"/>
              <rect class="selected" x="60" y="47" width="122" height="26" rx="4"/><text x="65" y="64">{{ demo.target }}</text></g>
          </template>
          <template v-else-if="demo.kind === 'toggle'">
            <text x="20" y="65">{{ demo.target }}</text><rect class="shade" x="142" y="50" width="34" height="18" rx="9"/>
            <rect class="selected reveal" x="142" y="50" width="34" height="18" rx="9"/>
            <circle class="knob" cx="151" cy="59" r="6"/>
          </template>
          <template v-else-if="demo.kind === 'tree'">
            <path class="rule" d="M22 48v14h9 M37 69v20h11"/>
            <path class="tree-chevron" d="M32 56l5 5-5 5"/><text x="43" y="65">{{ demo.target }}</text>
          </template>
          <template v-else>
            <rect :class="demo.kind === 'status' ? 'pill' : 'shade'" x="20" y="49" width="155" height="25" rx="5"/>
            <text x="29" y="66">{{ demo.target }}</text>
            <text v-if="demo.kind === 'setting' || demo.kind === 'detail'" x="159" y="66">›</text>
          </template>
          <g class="reveal"><rect class="selected" :x="demo.kind === 'tree' ? 47 : 20" y="80" :width="demo.kind === 'tree' ? 131 : 158" height="22" rx="4"/>
            <text :x="demo.kind === 'tree' ? 55 : 27" y="95">{{ demo.result }}</text></g>
        </template>
      </g>
      <g class="pointer"><circle class="contact" r="6"/></g>
    </g>
  </svg>
</template>
<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from "vue";
import type { HelpTopic } from "../helpCatalog";

const props = defineProps<{ topic: HelpTopic; active: boolean }>();
const demo = computed(() => props.topic.demo);
const grid = [["order_id", "1001", "1002"], ["amount", "120", "80"]];
const gridScenes = ["select", "paste", "sql"];
const modifier = /Mac|iPhone|iPad/.test(navigator.platform) ? "⌘" : "Ctrl";
// Pointer and moving controls share the same contact (26%) and release (62%) times.
const points: Record<HelpTopic["demo"]["kind"], [number, number, number, number]> = {
  insert: [36, 29, 146, 98], plan: [68, 29, 28, 79], diagnostic: [120, 50, 66, 47], binding: [143, 65, 143, 65],
  workspace: [142, 58, 142, 58], split: [84, 69, 48, 69], columns: [137, 37, 53, 37], inspect: [120, 36, 120, 36],
  sql: [47, 59, 141, 79], paste: [46, 52, 165, 80], refresh: [44, 89, 86, 49],
  charts: [168, 33, 168, 33], select: [26, 49, 175, 80], move: [68, 53, 95, 94],
  context: [49, 32, 145, 60], suggest: [40, 46, 99, 67], menu: [169, 31, 148, 60], tree: [36, 62, 36, 62], editor: [110, 36, 110, 36],
  toggle: [157, 59, 157, 59], status: [126, 62, 126, 62], detail: [146, 62, 146, 62],
  setting: [151, 62, 151, 62],
};
const pointerPath = computed(() => {
  const [x, y, endX, endY] = points[demo.value.kind];
  return { "--touch": `translate(${x}px,${y}px)`, "--release": `translate(${endX}px,${endY}px)`,
    "--approach": `translate(${x+9}px,${y+15}px)` };
});
const stage = ref<SVGSVGElement>();
const inView = ref(false);
const pageVisible = ref(!document.hidden);
let observer: IntersectionObserver | undefined;
function syncVisibility() { pageVisible.value = !document.hidden; }
onMounted(() => {
  observer = new IntersectionObserver(([entry]) => { inView.value = entry.isIntersecting; });
  observer.observe(stage.value!);
  document.addEventListener("visibilitychange", syncVisibility);
});
onBeforeUnmount(() => {
  observer?.disconnect();
  document.removeEventListener("visibilitychange", syncVisibility);
});
</script>
<style scoped>
.help-demo {
  --sheet: #f6f6f7; --shade: #dedee1; --line: #b9b9bf; --ink: #45454b;
  --raised: #fff; --accent: #476c8a; --selection: #cedde8; --dot: #585863;
  display: block; width: 100%; height: auto; max-width: 13rem; overflow: visible;
}
html[data-theme="dark"] .help-demo {
  --sheet: #252528; --shade: #3b3b40; --line: #55555c; --ink: #dddddf;
  --raised: #35353a; --accent: #a9c8e0; --selection: #404f60; --dot: #e8e8ec;
}
text { fill: var(--ink); font: 600 11px -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif; }
.code { font: 10.5px ui-monospace, Menlo, monospace; }
.panel, .float, .pill { fill: var(--sheet); stroke: var(--line); stroke-width: .8; }
.float { fill: var(--raised); }
.workspace-glyph { fill: none; stroke: var(--ink); stroke-width: 1.3; }
.shade { fill: var(--shade); }
.selected { fill: var(--selection); }
.line, .rule, .edge, .trace, .refresh-icon { fill: none; stroke-linecap: round; }
.line { stroke: var(--line); stroke-width: 3; }
.rule { stroke: var(--line); stroke-width: .7; }
.edge, .trace { stroke: var(--accent); stroke-width: 1.8; }
.refresh-icon { stroke: var(--ink); stroke-width: 1.6; }
.mark { fill: var(--accent); }
.contact { fill: var(--dot); stroke: var(--raised); stroke-width: 1.4; }
.knob { fill: var(--ink); }
.help-demo * { animation-duration: 4s; animation-timing-function: ease-in-out; animation-iteration-count: infinite; }
.help-demo:not(.playing) * { animation-play-state: paused; }
.cycle { animation-name: cycle; }
.pointer { animation-name: gesture; }
.tree-chevron { stroke: var(--ink); stroke-width: 1.5; fill: none; transform-origin: 34px 61px; --shift: rotate(90deg); animation-name: move; }
.help-demo:is([data-scene="detail"], [data-scene="editor"], [data-scene="setting"], [data-scene="tree"], [data-scene="inspect"]) .reveal { animation-name: early; }
.help-demo[data-scene="editor"] .before { animation-name: swap-out; }
.help-demo[data-scene="status"] .pill { animation-name: button-press; }
@keyframes button-press { 0%, 23%, 62%, 100% { fill: var(--sheet); } 29%, 54% { fill: var(--selection); } }
.workspace-list { animation-name: swap-out; }
.workspace-open { transform-origin: 142px 58px; animation-name: open-space; }
@keyframes swap-out { 0%, 29% { opacity: 1; } 48%, 100% { opacity: 0; } }
@keyframes open-space { 0%, 30% { transform: scale(.86); opacity: 0; } 54%, 100% { transform: none; opacity: 1; } }
.contact { animation-name: press; }
.opening { animation-name: opening; }
.until-click { animation-name: until-click; }
.edit-old { animation-name: original-value; }
.edit-new, .plan-result { animation-name: next-stage; }
.paste-preview { animation-name: preview-stage !important; }
.help-demo[data-scene="diagnostic"] .contact { animation-name: none; }
.help-demo:is([data-scene="insert"],[data-scene="plan"],[data-scene="paste"]) .pointer { animation-name: three-stops; }
.help-demo[data-scene="insert"] { --via: translate(126px,75px); }
.help-demo[data-scene="plan"] { --via: translate(103px,55px); }
.help-demo[data-scene="paste"] { --via: translate(105px,54px); --intermediate: translate(110px,80px); }
@keyframes three-stops {
  0%, 8% { transform: var(--approach); opacity: 0; }
  19%, 23% { transform: var(--touch); opacity: .94; }
  37%, 42% { transform: var(--via); opacity: .94; }
  50% { transform: var(--intermediate, var(--via)); opacity: .94; }
  60%, 65% { transform: var(--release); opacity: .94; }
  73%, 100% { transform: var(--release); opacity: 0; }
}
.preview-rows { animation-name: preview-data; }
@keyframes preview-data { 0%, 50% { opacity: 0; } 54%, 100% { opacity: 1; } }
@keyframes opening { 0%, 18%, 44%, 100% { opacity: 0; } 24%, 39% { opacity: 1; } }
@keyframes until-click { 0%, 24% { opacity: 1; } 30%, 100% { opacity: 0; } }
@keyframes next-stage { 0%, 40% { opacity: 0; } 46%, 100% { opacity: 1; } }
@keyframes original-value { 0%, 40% { opacity: 1; } 46%, 100% { opacity: 0; } }
@keyframes preview-stage { 0%, 39%, 69%, 100% { opacity: 0; } 45%, 62% { opacity: 1; } }
.reveal { animation-name: reveal; }
.before { animation-name: before; }
.early { animation-name: early; }
.transient { animation-name: transient; }
.divider { --shift: translateX(-36px); animation-name: move; }
.sidebar-width { --shift: scaleX(.5); transform-origin: 12px 64px; animation-name: move; }
.help-demo[data-scene="columns"] { --lift: -4px; }
.column-drag { --shift: translateX(-84px); animation-name: lift-column; }
.drag-surface { fill: var(--sheet); stroke: var(--line); stroke-width: .8; animation-name: lifted-surface; }
.column-yield { --shift: translateX(84px); animation-name: move; }
.file-move { --shift: translate(27px,41px); animation-name: move; }
.knob { --shift: translateX(16px); animation-name: move; }
.selection-grow { transform-origin: 15px 43px; animation-name: select-area; }
.trace { stroke-dasharray: 1; animation-name: plot; }
@keyframes cycle { 0%, 3%, 100% { opacity: 0; } 10%, 92% { opacity: 1; } }
@keyframes gesture {
  0%, 11% { transform: var(--approach); opacity: 0; }
  23% { transform: var(--touch); opacity: .94; }
  30% { transform: var(--touch) translateY(var(--lift, 0px)); opacity: .94; }
  62% { transform: var(--release) translateY(var(--lift, 0px)); opacity: .94; }
  68% { transform: var(--release); opacity: .94; }
  74%, 100% { transform: var(--release); opacity: 0; }
}
@keyframes press { 0%, 21%, 32%, 59%, 68%, 100% { transform: scale(1); } 26%, 63% { transform: scale(.72); } }
@keyframes move { 0%, 30% { transform: none; } 62%, 100% { transform: var(--shift); } }
@keyframes reveal { 0%, 60% { opacity: 0; } 68%, 100% { opacity: 1; } }
@keyframes before { 0%, 59% { opacity: 1; } 66%, 100% { opacity: 0; } }
@keyframes early { 0%, 23% { opacity: 0; } 32%, 100% { opacity: 1; } }
@keyframes transient { 0%, 25%, 69%, 100% { opacity: 0; } 34%, 62% { opacity: 1; } }
@keyframes lift-column {
  0%, 23% { transform: none; }
  30% { transform: translateY(-4px); }
  62% { transform: translate(-84px,-4px); }
  68%, 100% { transform: var(--shift); }
}
@keyframes lifted-surface { 0%, 21%, 70%, 100% { opacity: 0; } 29%, 63% { opacity: 1; } }
@keyframes select-area { 0%, 30% { transform: scale(.45,.42); } 62%, 100% { transform: scale(1); } }
@keyframes plot { 0%, 32% { stroke-dashoffset: 1; } 67%, 100% { stroke-dashoffset: 0; } }
@media (prefers-reduced-motion: reduce) {
  .help-demo * { animation: none !important; }
  .opening, .until-click, .edit-old, .drag-surface, .workspace-list, .pointer, .transient, .before { opacity: 0; }
  .divider, .sidebar-width, .column-drag, .column-yield, .file-move, .knob, .tree-chevron { transform: var(--shift); }
}
</style>
