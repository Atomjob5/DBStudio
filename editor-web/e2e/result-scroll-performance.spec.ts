import { expect, test, type Page } from "@playwright/test";
import { writeFile } from "node:fs/promises";
import { CURRENT_RELEASE, releaseNotesStorageKey } from "../src/releaseNotes";

// Opt-in benchmark: simulates a low-end CPU while dragging/wheeling a large result grid.
test.use({ viewport: { width: 1440, height: 900 }, trace: "off" });

interface FrameStats { frames: number; avg: number; p95: number; max: number; over33: number; longTasks: number; longTaskMs: number }

async function startFrameSampler(page: Page): Promise<void> {
  await page.evaluate(() => {
    const state = { intervals: [] as number[], longTasks: [] as number[], running: true, last: performance.now() };
    (window as unknown as { __frameSampler: typeof state }).__frameSampler = state;
    new PerformanceObserver(list => { for (const entry of list.getEntries()) state.longTasks.push(entry.duration); })
      .observe({ type: "longtask", buffered: false });
    const tick = (now: number) => {
      state.intervals.push(now - state.last); state.last = now;
      if (state.running) requestAnimationFrame(tick);
    };
    requestAnimationFrame(tick);
  });
}

async function stopFrameSampler(page: Page): Promise<FrameStats> {
  return page.evaluate(() => {
    const state = (window as unknown as { __frameSampler: { intervals: number[]; longTasks: number[]; running: boolean } }).__frameSampler;
    state.running = false;
    const values = state.intervals.slice(1).sort((a, b) => a - b);
    const sum = values.reduce((total, value) => total + value, 0);
    return { frames: values.length, avg: +(sum / values.length).toFixed(1),
      p95: +values[Math.floor(values.length * 0.95)].toFixed(1), max: +values.at(-1)!.toFixed(1),
      over33: values.filter(value => value > 33.4).length,
      longTasks: state.longTasks.length, longTaskMs: Math.round(state.longTasks.reduce((t, v) => t + v, 0)) };
  });
}

test("measures result grid scroll smoothness under CPU throttling", async ({ page }) => {
  test.skip(!process.env.RESULT_SCROLL_PERF_OUTPUT, "Set RESULT_SCROLL_PERF_OUTPUT to collect a report");
  test.setTimeout(180_000);
  const throttle = Number(process.env.RESULT_SCROLL_CPU_THROTTLE ?? 6);
  await page.addInitScript((key) => localStorage.setItem(key, "1"), releaseNotesStorageKey(CURRENT_RELEASE.version));
  await page.goto("/?mock=1");
  const picker = page.getByRole("main", { name: "选择工作空间" });
  const selector = page.locator(".connection-pill input");
  await expect(picker.or(selector)).toBeVisible();
  if (await picker.isVisible()) {
    await page.getByRole("button", { name: "创建第一个工作空间" }).click({ force: true });
    await page.getByPlaceholder("例如：订单系统开发").fill("滚动性能验证");
    await page.getByRole("button", { name: "创建", exact: true }).click();
  }
  await selector.click();
  const dropdown = page.locator(".el-cascader__dropdown:visible");
  for (const name of ["核心系统", "DEV", "本地开发库"]) await dropdown.getByText(name, { exact: true }).click();
  const schema = page.getByRole("dialog", { name: "选择 SQL 补全 Schema", exact: true });
  await schema.waitFor({ state: "visible", timeout: 1500 }).catch(() => undefined);
  if (await schema.isVisible()) await schema.getByRole("button", { name: "取消", exact: true }).click();
  await page.locator(".monaco-editor .view-lines").click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText("select wide_result rows_20000");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  const viewport = page.locator(".result-virtual-grid__viewport");
  await expect(page.locator(".result-cell").first()).toBeVisible();
  await page.waitForTimeout(1500);

  const session = await page.context().newCDPSession(page);
  await session.send("Emulation.setCPUThrottlingRate", { rate: throttle });
  await session.send("Profiler.enable");
  await session.send("Profiler.setSamplingInterval", { interval: 200 });
  const box = (await viewport.boundingBox())!;
  const report: Record<string, unknown> = { throttle };

  // 1) Drag the vertical scrollbar thumb downwards.
  // Headless scrollbars are not reliably hit-testable, so emulate thumb dragging:
  // one large scrollTop jump per animation frame (each jump replaces the whole window).
  await startFrameSampler(page);
  await session.send("Profiler.start");
  report.scrollTopAfterDrag = await viewport.evaluate(element => new Promise<number>(resolve => {
    const max = element.scrollHeight - element.clientHeight;
    let step = 0;
    const frame = () => {
      element.scrollTop = Math.round(max * Math.min(1, ++step / 180));
      if (step < 180) requestAnimationFrame(frame); else resolve(element.scrollTop);
    };
    requestAnimationFrame(frame);
  }));
  report.scrollbarDrag = await stopFrameSampler(page);
  report.dragHotspots = hotspots((await session.send("Profiler.stop")).profile);
  await viewport.evaluate(element => { element.scrollTop = 0; });
  await page.waitForTimeout(300);

  // 2) Continuous wheel scrolling with the pointer over cells, traced.
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  const events: Array<{ name: string; dur?: number; ph: string; tid: number; args?: unknown }> = [];
  session.on("Tracing.dataCollected", ({ value }) => events.push(...(value as unknown as typeof events)));
  const traced = new Promise(resolve => session.once("Tracing.tracingComplete", resolve));
  await session.send("Tracing.start", { categories: "devtools.timeline,disabled-by-default-devtools.timeline", transferMode: "ReportEvents" });
  await startFrameSampler(page);
  await session.send("Profiler.start");
  for (let step = 0; step < 120; step++) await page.mouse.wheel(step % 40 < 30 ? 30 : 0, 240);
  await page.waitForTimeout(500);
  report.wheel = await stopFrameSampler(page);
  report.wheelHotspots = hotspots((await session.send("Profiler.stop")).profile);
  await session.send("Tracing.end");
  await traced;
  const totals = new Map<string, number>();
  for (const event of events) {
    if (event.ph !== "X" || !event.dur) continue;
    if (!["FunctionCall", "EventDispatch", "Layout", "UpdateLayoutTree", "Paint", "PrePaint", "Layerize",
      "RunMicrotasks", "FireAnimationFrame", "HitTest", "ScrollLayer", "UpdateLayer", "CompositeLayers", "TimerFire", "ParseHTML", "MajorGC", "MinorGC"].includes(event.name)) continue;
    totals.set(event.name, (totals.get(event.name) ?? 0) + event.dur / 1000);
  }
  report.wheelTrace = Object.fromEntries([...totals.entries()].sort((a, b) => b[1] - a[1]).map(([k, v]) => [k, Math.round(v)]));
  console.log(JSON.stringify(report, null, 2));
  await writeFile(process.env.RESULT_SCROLL_PERF_OUTPUT!, JSON.stringify(report, null, 2));
});

type Profile = { nodes: Array<{ id: number; callFrame: { functionName: string; url: string; lineNumber: number } }>; samples?: number[]; timeDeltas?: number[] };
function hotspots(profile: Profile): string[] {
  const self = new Map<string, number>();
  const nodes = new Map(profile.nodes.map(node => [node.id, node]));
  const deltas = profile.timeDeltas ?? [];
  (profile.samples ?? []).forEach((id, index) => {
    const frame = nodes.get(id)!.callFrame;
    const key = `${frame.functionName || "(anonymous)"} ${frame.url.split("/").pop()?.split("?")[0]}:${frame.lineNumber + 1}`;
    self.set(key, (self.get(key) ?? 0) + (deltas[index] ?? 0) / 1000);
  });
  return [...self.entries()].sort((a, b) => b[1] - a[1]).slice(0, 30)
    .map(([name, ms]) => `${ms.toFixed(1).padStart(8)} ms  ${name}`);
}
