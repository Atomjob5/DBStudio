import { expect, test } from "@playwright/test";
import { readFile, writeFile } from "node:fs/promises";
import { CURRENT_RELEASE, releaseNotesStorageKey } from "../src/releaseNotes";

test.use({ viewport: { width: 1280, height: 720 } });

// Opt in on a quiet host; process CPU is unsuitable for an ordinary CI assertion.
test("measures connection spectrum idle CPU and sustained playback", async ({ page, browser }) => {
  test.skip(!process.env.SPECTRUM_PERF_OUTPUT, "Set SPECTRUM_PERF_OUTPUT to collect a report");
  const soakMinutes = Number(process.env.SPECTRUM_SOAK_MINUTES ?? 0);
  test.setTimeout((soakMinutes + 5) * 60_000);
  page.on("pageerror", (error) => console.log("PAGE ERROR", error.message));
  page.on("console", (entry) => { if (entry.type() === "error") console.log("CONSOLE ERROR", entry.text()); });
  page.setDefaultTimeout(15_000);
  await page.addInitScript((key) => localStorage.setItem(key, "1"), releaseNotesStorageKey(CURRENT_RELEASE.version));
  console.log("Opening performance workspace");
  await page.goto(`${process.env.SPECTRUM_PERF_ORIGIN ?? "http://127.0.0.1:4173"}/?mock=1`);
  await page.getByRole("button", { name: "创建第一个工作空间" }).click();
  await page.getByPlaceholder("例如：订单系统开发").fill("流光性能验证");
  await page.getByRole("button", { name: "创建", exact: true }).click();
  await expect(page.locator(".connection-pill input")).toBeVisible({ timeout: 15_000 });
  console.log("Binding mock connection");
  await page.locator(".connection-pill input").click();
  const dropdown = page.locator(".el-cascader__dropdown:visible");
  for (const name of ["核心系统", "DEV", "本地开发库"]) await dropdown.getByText(name, { exact: true }).click();
  const schema = page.getByRole("dialog", { name: "选择 SQL 补全 Schema", exact: true });
  await schema.waitFor({ state: "visible", timeout: 1500 }).catch(() => undefined);
  if (await schema.isVisible()) await schema.getByRole("button", { name: "取消", exact: true }).click();
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await page.locator(".app-toolbar").click({ position: { x: 1000, y: 10 } });
  await page.mouse.move(700, 500);
  // Let initial editor/layout/tooltip work settle before measuring the idle animation.
  await page.waitForTimeout(60_000);
  console.log("Starting idle samples");
  const browserSession = await browser.newBrowserCDPSession();
  const session = await page.context().newCDPSession(page);
  await session.send("Performance.enable");
  let layers: Array<{ layerId: string; backendNodeId?: number }> = [];
  session.on("LayerTree.layerTreeDidChange", (event) => { layers = event.layers ?? []; });
  await session.send("LayerTree.enable");
  await page.waitForTimeout(200);
  const { root } = await session.send("DOM.getDocument");
  const { nodeId } = await session.send("DOM.querySelector", { nodeId: root.nodeId, selector: ".connection-spectrum__gradient" });
  if (nodeId) {
    const { node } = await session.send("DOM.describeNode", { nodeId });
    for (const layer of layers.filter((item) => item.backendNodeId === node.backendNodeId)) {
      console.log("Gradient compositing", await session.send("LayerTree.compositingReasons", { layerId: layer.layerId }));
    }
  }
  await session.send("LayerTree.disable");
  const cpu = async () => (await browserSession.send("SystemInfo.getProcessInfo")).processInfo;
  const rounds: Array<Record<string, number>> = [];
  for (let round = 0; round < 3 + soakMinutes * 2; round++) {
    if (round >= 3 && (round - 3) % 10 === 0) {
      await page.getByRole("button", { name: "切换界面主题" }).click();
      await page.getByRole("button", { name: "新建查询", exact: true }).click();
      await schema.waitFor({ state: "visible", timeout: 1500 }).catch(() => undefined);
      if (await schema.isVisible()) await schema.getByRole("button", { name: "取消", exact: true }).click();
      await page.locator(".editor-tabs .el-tabs__item").first().click();
      await page.locator(".editor-tabs .el-tabs__item .is-icon-close").last().click();
      const background = await page.context().newPage();
      await background.goto("about:blank");
      await background.bringToFront();
      await page.waitForTimeout(1000);
      await page.bringToFront();
      await background.close();
      await page.locator(".app-toolbar").click({ position: { x: 1000, y: 10 } });
      await page.mouse.move(700, 500);
    }
    const before = await cpu();
    const start = Date.now();
    // Measure CPU without tracing: per-frame trace collection itself consumes renderer CPU.
    await page.waitForTimeout(30_000);
    const after = await cpu();
    const seconds = (Date.now() - start) / 1000;
    let paints: number | undefined;
    const traceSeconds = 3;
    if (round < 3 || (round - 3) % 10 === 0) {
      await session.send("Tracing.start", { categories: "devtools.timeline", transferMode: "ReturnAsStream" });
      await page.waitForTimeout(traceSeconds * 1000);
      const completed = new Promise<string>((resolve) => session.once("Tracing.tracingComplete", (event) => resolve(event.stream!)));
      await session.send("Tracing.end");
      const stream = await completed;
      let trace = "";
      while (true) {
        const chunk = await session.send("IO.read", { handle: stream });
        trace += chunk.data;
        if (chunk.eof) break;
      }
      await session.send("IO.close", { handle: stream });
      const events = (JSON.parse(trace) as { traceEvents: Array<{ name: string }> }).traceEvents;
      paints = events.filter((event) => event.name === "Paint").length;
    }
    const usage = (type: string) => after.filter((p) => p.type === type).reduce((total, p) => {
      const prior = before.find((old) => old.id === p.id);
      return total + (prior ? p.cpuTime - prior.cpuTime : 0);
    }, 0) / seconds * 100;
    const result = { round, seconds, rendererCpu: usage("renderer"), gpuCpu: usage("GPU"),
      ...(paints === undefined ? {} : { paints, traceSeconds }),
      heapBytes: (await session.send("Performance.getMetrics")).metrics.find((metric) => metric.name === "JSHeapUsedSize")?.value ?? 0 };
    rounds.push(result);
    console.log(JSON.stringify(result));
    await writeFile(process.env.SPECTRUM_PERF_OUTPUT!, JSON.stringify({ rounds }, null, 2));
    if (round === 2 && process.env.SPECTRUM_PERF_BASELINE) {
      const baseline = JSON.parse(await readFile(process.env.SPECTRUM_PERF_BASELINE, "utf8")) as { rounds: typeof rounds };
      const mean = (values: typeof rounds) => values.slice(0, 3).reduce((sum, value) => sum + value.rendererCpu!, 0) / 3;
      console.log("Idle renderer CPU reduction", (1 - mean(rounds) / mean(baseline.rounds)) * 100);
      // Keep collecting the soak even if a noisy host misses the CPU target.
      expect.soft(mean(rounds)).toBeLessThan(mean(baseline.rounds) * 0.2);
      expect(rounds.slice(0, 3).every((round) => round.paints! < 10)).toBe(true);
    }
  }
});
