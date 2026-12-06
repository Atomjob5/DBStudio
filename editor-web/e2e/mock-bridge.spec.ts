import { expect, test, type Page, type Locator } from "@playwright/test";
import { readFileSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { gridClipboardHtml } from "../src/resultPaste";

const CURRENT_APP_VERSION = (JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8")) as { version: string }).version;
const VERSION_LAST_SEEN_KEY = "dbstudio.release-notes.last-seen-version";
const completionRequestCounts = new WeakMap<Page, number>();

async function installCompletionSnapshotRoute(page: Page): Promise<void> {
  completionRequestCounts.set(page, 0);
  await page.route("**/api/v1/workspaces/*/metadata/completion-snapshot", async (route) => {
    completionRequestCounts.set(page, (completionRequestCounts.get(page) ?? 0) + 1);
    const tableNames = ["customer", "order_item", "product", "sales_order", "sales_order_item"];
    const columns: Record<string, string[]> = {
      sales_order: ["order_id", "customer_id", "created_at"],
      sales_order_item: ["order_id", "product_id", "quantity"]
    };
    await route.fulfill({
      contentType: "application/json",
      body: JSON.stringify({
        formatVersion: 1,
        providerId: "mysql",
        sourceProfileId: "profile-dev",
        generatedAt: new Date().toISOString(),
        defaultNamespaceKey: "catalog:eastwealthcrawler",
        selectedNamespaceKeys: ["catalog:eastwealthcrawler"],
        namespaces: [{
          key: "catalog:eastwealthcrawler",
          catalog: "eastwealthcrawler",
          schema: "",
          label: "eastwealthcrawler",
          objects: tableNames.map((name) => ({
            name,
            kind: "table",
            remarks: "",
            columns: (columns[name] ?? []).map((column) => ({
              name: column,
              typeName: "VARCHAR",
              remarks: ""
            }))
          }))
        }]
      })
    });
  });
}

async function ensureMockWorkspace(page: Page): Promise<void> {
  const picker = page.getByRole("main", { name: "选择工作空间" });
  const selector = page.locator(".connection-pill input");
  await expect(picker.or(selector)).toBeVisible();
  if (!(await picker.isVisible())) return;
  await page.getByRole("button", { name: "创建第一个工作空间" }).click({ force: true });
  await page.getByPlaceholder("例如：订单系统开发").fill("Playwright 工作空间");
  await page.getByRole("button", { name: "创建", exact: true }).click();
  await expect(selector).toBeVisible();
}

async function connectMock(page: Page): Promise<void> {
  const selector = page.locator(".connection-pill input");
  await expect(selector).toBeVisible();
  await selector.click();
  const dropdown = page.locator(".el-cascader__dropdown:visible");
  await dropdown.getByText("核心系统", { exact: true }).click();
  await dropdown.getByText("DEV", { exact: true }).click();
  await dropdown.getByText("本地开发库", { exact: true }).click();
  await expect(selector).toHaveValue("DEV / 本地开发库");
  await initializeCompletionSchemaDialog(page);
}

async function initializeCompletionSchemaDialog(page: Page): Promise<void> {
  const schemaDialog = page.getByRole("dialog", { name: "选择 SQL 补全 Schema", exact: true });
  await schemaDialog.waitFor({ state: "visible", timeout: 1_000 }).catch(() => undefined);
  if (await schemaDialog.isVisible()) {
    await schemaDialog.getByRole("button", { name: "开始缓存", exact: true }).click();
    await expect(schemaDialog).toBeHidden();
  }
}

async function dismissCompletionSchemaDialog(page: Page): Promise<void> {
  const schemaDialog = page.getByRole("dialog", { name: "选择 SQL 补全 Schema", exact: true });
  await schemaDialog.waitFor({ state: "visible", timeout: 1_000 }).catch(() => undefined);
  if (await schemaDialog.isVisible()) {
    await schemaDialog.getByRole("button", { name: "取消", exact: true }).click();
    await expect(schemaDialog).toBeHidden();
  }
}

async function stageForUpdateDraft(page: Page, value: string): Promise<void> {
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText("select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  await page.locator(".result-cell").filter({ hasText: /^Apple Studio 1 ✨$/ }).first().dblclick();
  const cellEditor = page.getByRole("textbox", { name: "编辑结果值", exact: true });
  await cellEditor.fill(value);
  await cellEditor.press("Enter");
  await expect(page.locator(".result-cell-pending").filter({ hasText: value })).toBeVisible();
}

async function replaceSql(page: Page, sql: string): Promise<void> {
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText(sql);
}

async function expectCompletionUpdated(page: Page): Promise<void> {
  await page.getByRole("button", { name: "系统状态和通知", exact: true }).click();
  const list = page.getByLabel("所有系统状态和通知");
  await expect(list).toContainText("补全已更新");
  await page.getByRole("button", { name: "关闭通知中心", exact: true }).click();
  await expect(list).toBeHidden();
}

async function resultTypography(page: Page) {
  return page.locator(".table-host").evaluate((host) => {
    const cell = getComputedStyle(host.querySelector(".result-cell")!);
    const title = getComputedStyle(host.querySelector(".result-column-title")!);
    return {
      cellFamily: cell.fontFamily,
      cellSize: cell.fontSize,
      cellWeight: cell.fontWeight,
      cellVariant: cell.fontVariantNumeric,
      cellHeight: cell.height,
      cellLineHeight: cell.lineHeight,
      cellOverflow: cell.overflow,
      cellTextOverflow: cell.textOverflow,
      cellWhiteSpace: cell.whiteSpace,
      titleFamily: title.fontFamily,
      titleSize: title.fontSize,
      titleWeight: title.fontWeight
    };
  });
}

test.beforeEach(async ({ page }, testInfo) => {
  await installCompletionSnapshotRoute(page);
  const upgradeNoticeTest = testInfo.title.includes("shows a non-blocking upgrade prompt");
  if (upgradeNoticeTest) {
    await page.addInitScript((storageKey) => {
      if (!localStorage.getItem(storageKey)) localStorage.setItem(storageKey, "1.1.1");
    }, VERSION_LAST_SEEN_KEY);
  }
  await page.goto("/?mock=1");
  if (!upgradeNoticeTest) await ensureMockWorkspace(page);
});

test("uses semantic action icons and larger workspace navigation in both themes", async ({ page }, testInfo) => {
  test.setTimeout(90_000);
  await connectMock(page);
  const nav = page.getByRole("navigation", { name: "工作区工具导航" });
  for (const [label, icon] of [["数据库对象", "database-objects"], ["连接管理", "connection-manager"]]) {
    const button = nav.getByRole("button", { name: label, exact: true });
    await expect(button.locator("svg")).toHaveAttribute("data-icon", icon);
    const glyph = await button.locator("svg").boundingBox();
    const target = await button.boundingBox();
    expect(glyph?.width).toBe(22);
    expect(glyph?.height).toBe(22);
    expect(target?.width).toBe(32);
    expect(target?.height).toBe(32);
    expect(Math.abs(glyph!.x + 11 - (target!.x + 16))).toBeLessThan(1);
  }
  await expect(page.getByRole("button", { name: "转换大写", exact: true }).locator("svg")).toHaveAttribute("data-icon", "sql-uppercase");
  await expect(page.getByRole("button", { name: "全部注释", exact: true }).locator("svg")).toHaveAttribute("data-icon", "block-comment");
  await expect(page.getByRole("button", { name: "执行", exact: true }).locator("svg")).toHaveAttribute("data-icon", "execute-sql");
  await replaceSql(page, "select * from sample");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "跳转列", exact: true }).locator("svg")).toHaveAttribute("data-icon", "jump-column");
  await page.locator(".connection-pill-wrap").hover();
  await page.mouse.move(720, 420);
  await expect(page.locator('[role="tooltip"]:visible')).toHaveCount(0);
  await page.screenshot({ path: testInfo.outputPath("icon-workbench-light.png") });
  await page.getByRole("button", { name: "切换界面主题", exact: true }).click();
  await expect(page.locator("html")).toHaveClass(/dark/);
  await page.mouse.move(720, 420);
  await expect(page.locator('[role="tooltip"]:visible')).toHaveCount(0);
  await page.screenshot({ path: testInfo.outputPath("icon-workbench-dark.png") });
});

test("five clicks jump to either end of the result strip with directional or reduced-motion feedback", async ({ page }) => {
  await connectMock(page);
  await page.addStyleTag({ content: ".result-tabs { max-width: 130px !important; }" });
  await page.getByRole("button", { name: "执行", exact: true }).click();
  const tabs = page.locator(".result-tabs");
  const items = tabs.getByRole("tab");
  for (let n = 2; n <= 3; n++) {
    await page.locator(".execute-control .el-dropdown__caret-button").click();
    await page.getByRole("menuitem", { name: "在新结果集执行当前语句", exact: true }).click();
    await expect(items).toHaveCount(n);
  }
  const prev = tabs.locator(".el-tabs__nav-prev");
  const next = tabs.locator(".el-tabs__nav-next");
  for (const backwards of [true, false]) {
    const arrow = backwards ? prev : next;
    const current = backwards ? items.last() : items.first();
    const destination = backwards ? items.first() : items.last();
    await arrow.click({ clickCount: 4 });
    await expect(current).toHaveAttribute("aria-selected", "true");
    await expect(arrow).toHaveClass(/is-disabled/);
    await arrow.click();
    const icon = arrow.locator(".el-icon");
    const transforms = await icon.evaluate(el => {
      const effect = el.getAnimations()[0]?.effect as KeyframeEffect;
      return effect?.getKeyframes().map(frame => frame.transform);
    });
    expect(transforms).toContain(`translateX(${backwards ? -4 : 4}px) scale(1.08)`);
    await expect(destination).toHaveAttribute("aria-selected", "true");
    await expect(destination).toBeInViewport();
    await expect.poll(() => icon.evaluate(el => el.getAnimations().length)).toBe(0);
    await expect(icon).toHaveCSS("transform", "none");
  }
  await page.emulateMedia({ reducedMotion: "reduce" });
  await next.click({ clickCount: 5 });
  const frames = await next.locator(".el-icon").evaluate(el =>
    (el.getAnimations()[0]?.effect as KeyframeEffect)?.getKeyframes());
  expect(frames?.[0].color).toBeTruthy();
  expect(frames?.every(frame => frame.transform === undefined)).toBe(true);
  await expect(items.last()).toHaveAttribute("aria-selected", "true");
});

test("shows execution plans as independent result tabs", async ({ page, context }, testInfo) => {
  test.setTimeout(120_000);
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  await connectMock(page);
  await page.locator(".monaco-editor .view-lines").click();
  await page.keyboard.insertText("select * from sample");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.locator(".result-tabs").getByRole("tab", { name: "结果 1", exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "执行", exact: true })).toBeEnabled();
  await page.locator(".execute-control .el-dropdown__caret-button").click();
  await page.getByRole("menuitem", { name: "查看执行计划" }).click();
  await expect(page.locator(".result-tabs").getByRole("tab", { name: "执行计划 2", exact: true })).toBeVisible();
  await expect(page.getByRole("table", { name: "计划算子" })).toBeVisible();
  await expect(page.getByRole("button", { name: "下一页数据", exact: true })).toBeHidden();
  await expect(page.getByText("估算计划 · mysql", { exact: true })).toHaveCount(0);
  await page.getByRole("button", { name: "切换到原始文本", exact: true }).click();
  await expect(page.locator(".plan-text")).toContainText("query_block");
  await expect(page.locator(".plan-text")).toHaveCSS("user-select", "text");
  await page.locator(".plan-text").selectText();
  await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toContain("query_block");
  await page.getByRole("button", { name: "切换到树形表格", exact: true }).click();
  await expect(page.getByRole("button", { name: "展开全部", exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "折叠全部", exact: true })).toBeVisible();
  const planActions = page.getByRole("group", { name: "计划展开操作", exact: true });
  await expect.poll(() => planActions.evaluate((element) => ({
    animation: getComputedStyle(element).animationName,
    width: Math.round(element.getBoundingClientRect().width)
  }))).toEqual({ animation: "none", width: 58 });
  await page.screenshot({ path: testInfo.outputPath("execution-plan.png") });
  await page.locator(".result-tabs").getByRole("tab", { name: "结果 1", exact: true }).click();
  await expect(page.getByRole("table", { name: "计划算子" })).toBeHidden();
  await expect(page.getByRole("button", { name: "下一页数据", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.locator(".result-tabs").getByRole("tab")).toHaveCount(1);
});

test("shows a non-blocking upgrade prompt after upgrading and jumps to Help Center for that version", async ({ page }) => {
  test.setTimeout(45_000);
  const banner = page.locator('.app-toast-card[data-notification-id="system:upgrade"]');
  await expect(banner).toHaveCount(0);
  await expect(page.locator('.app-toast-card[data-notification-id="system:transport"]')).toHaveCount(0);
  await ensureMockWorkspace(page);

  await expect(banner).toBeVisible();
  await expect(banner).toContainText(`已更新至 v${CURRENT_APP_VERSION}`);
  await expect(page.getByLabel("更多操作", { exact: true })).toHaveClass(/has-upgrade-dot/);

  await banner.getByRole("button", { name: "查看新增功能", exact: true }).click();
  const helpDialog = page.getByRole("dialog", { name: "帮助中心" });
  await expect(helpDialog).toBeVisible();
  await expect(helpDialog.getByRole("combobox", { name: "筛选功能版本" })).toHaveValue(`v${CURRENT_APP_VERSION}`);
  await expect(banner).toBeHidden();
  await expect.poll(() => page.evaluate((storageKey) => localStorage.getItem(storageKey), VERSION_LAST_SEEN_KEY))
    .toBe(CURRENT_APP_VERSION);

  await page.keyboard.press("Escape");
  await expect(helpDialog).toBeHidden();
  await page.reload();
  await ensureMockWorkspace(page);
  await expect(banner).toHaveCount(0);
});

test("keeps the activity bar flush, restores a collapsed panel and renders a compact connection selector", async ({ page }) => {
  const activityBar = page.locator(".activity-bar");
  await expect(page.locator(".connection-manager")).toBeVisible();
  const activityStyle = await activityBar.evaluate((element) => {
    const bounds = element.getBoundingClientRect();
    const style = getComputedStyle(element);
    return { left: Math.round(bounds.left), topLeft: style.borderTopLeftRadius, bottomLeft: style.borderBottomLeftRadius };
  });
  expect(activityStyle).toEqual({ left: 0, topLeft: "0px", bottomLeft: "0px" });
  await expect(page.getByRole("button", { name: "节点操作", exact: true })).toHaveCount(0);

  await page.locator(".connection-manager").getByText("核心系统", { exact: true }).click({ button: "right" });
  await expect(page.getByRole("menuitem", { name: "新增环境", exact: true })).toBeVisible();
  await page.keyboard.press("Escape");

  const connectionActivity = page.getByRole("button", { name: "连接管理", exact: true });
  const collapse = page.locator(".workbench > .el-splitter-bar .el-splitter-bar__collapse-icon").first();
  await collapse.click();
  await expect(connectionActivity).toHaveAttribute("aria-pressed", "false");
  await connectionActivity.click();
  await expect(connectionActivity).toHaveAttribute("aria-pressed", "true");
  expect((await page.locator(".connection-manager").boundingBox())?.width ?? 0).toBeGreaterThan(200);

  await expect(page.locator(".connection-prefix")).toHaveCount(0);
  await expect(page.locator(".connection-indicator")).toHaveCount(0);
  const pillParts = await page.locator(".connection-pill-wrap").evaluate((element) => {
    const pill = element.getBoundingClientRect();
    const cascader = element.querySelector(".connection-pill")?.getBoundingClientRect();
    return cascader ? {
      pillLeft: pill.left, pillRight: pill.right, pillWidth: pill.width,
      cascaderLeft: cascader.left, cascaderRight: cascader.right, cascaderWidth: cascader.width
    } : null;
  });
  expect(pillParts).not.toBeNull();
  expect(pillParts!.cascaderLeft).toBeCloseTo(pillParts!.pillLeft, 1);
  expect(pillParts!.cascaderRight).toBeCloseTo(pillParts!.pillRight, 1);
  expect(pillParts!.cascaderWidth).toBeCloseTo(pillParts!.pillWidth, 1);
});

test("keeps result status actions evenly spaced", async ({ page }) => {
  const labels = ["切换定时刷新", "下一页数据", "获取全部数据"];
  const centers = await Promise.all(labels.map(async (label) => {
    const bounds = await page.getByRole("button", { name: label, exact: true }).boundingBox();
    expect(bounds).not.toBeNull();
    return bounds!.x + bounds!.width / 2;
  }));
  expect(Math.abs((centers[1] - centers[0]) - (centers[2] - centers[1]))).toBeLessThanOrEqual(1);
});

test("previews connection workbook imports in a responsive confirmation dialog", async ({ page }, testInfo) => {
  await page.locator('button[aria-label="新增或批量管理数据库链接"]').click();
  await page.getByRole("menuitem", { name: "批量导入链接" }).click();
  const dialog = page.getByRole("dialog", { name: "批量导入数据库链接" });
  await expect(dialog).toBeVisible();
  await expect(dialog.getByRole("button", { name: "下载导入模板" })).toBeHidden();
  await dialog.getByText("如何获取配置文件", { exact: true }).click();
  await expect(dialog.getByRole("button", { name: "下载导入模板" })).toBeVisible();
  await dialog.locator('input[type="file"]').setInputFiles({
    name: "connections.xlsx",
    mimeType: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    buffer: Buffer.from("mock workbook")
  });
  await expect(dialog.getByText("已选择文件", { exact: true })).toBeVisible();
  await expect(dialog.getByText(/connections\.xlsx/)).toBeVisible();
  await dialog.getByRole("button", { name: "导入并预览" }).click();
  await expect(dialog.getByText("导入示例系统", { exact: true })).toBeVisible();
  await expect(dialog.getByText("新增连接", { exact: true })).toBeVisible();
  await expect(dialog.getByLabel("导入链接密码")).toHaveCount(0);
  await expect(dialog.locator("thead th")).toHaveCount(4);
  const bounds = await dialog.boundingBox();
  expect(bounds).not.toBeNull();
  expect(bounds!.x).toBeGreaterThanOrEqual(0);
  expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(1440);
  await page.screenshot({ path: testInfo.outputPath("icon-connection-import.png") });

  await dialog.getByRole("button", { name: "详情", exact: true }).click();
  await expect(page.getByRole("dialog")).toHaveCount(1);
  await expect(dialog.getByPlaceholder("输入密码")).toHaveCount(0);
  await dialog.getByRole("button", { name: "修改密码", exact: true }).click();
  await expect(dialog.getByPlaceholder("输入密码")).toBeVisible();
  await expect(dialog.getByText("使用系统密钥库记住密码", { exact: true })).toBeVisible();
});

test("clones a database connection immediately from its context menu", async ({ page }) => {
  const manager = page.locator(".connection-manager");
  await manager.getByText("本地开发库", { exact: true }).click({ button: "right" });
  await expect(page.getByRole("menuitem", { name: "克隆链接", exact: true })).toBeVisible();
  await page.getByRole("menuitem", { name: "克隆链接", exact: true }).click();

  await expect(manager.getByText("本地开发库 - 副本", { exact: true })).toBeVisible();
  await expect(page.getByText("已克隆为“本地开发库 - 副本”", { exact: true })).toBeVisible();
});

test("connects and renders a streamed query result with the development bridge", async ({ page }) => {
  await connectMock(page);
  await expect(page.locator('.connection-pill input')).toHaveValue("DEV / 本地开发库");
  await expect(page.locator(".connection-pill-wrap")).toHaveClass(/suspended/);
  await expect(page.locator(".connection-spectrum")).toHaveCount(0);
  await page.locator(".connection-pill-wrap").hover();
  await expect(page.getByText("核心系统 / DEV / 本地开发库", { exact: true })).toBeVisible();
  await page.setViewportSize({ width: 1024, height: 640 });
  const selectorLayout = await page.locator(".connection-pill").evaluate((element) => {
    const input = element.querySelector("input")?.getBoundingClientRect();
    const suffix = element.querySelector(".el-input__suffix")?.getBoundingClientRect();
    return input && suffix ? { inputLeft: input.left, inputRight: input.right, suffixLeft: suffix.left, suffixRight: suffix.right } : null;
  });
  expect(selectorLayout).not.toBeNull();
  expect(selectorLayout!.inputLeft).toBeLessThan(selectorLayout!.inputRight);
  expect(selectorLayout!.inputRight).toBeLessThanOrEqual(selectorLayout!.suffixLeft);
  expect(selectorLayout!.suffixRight).toBeLessThanOrEqual(1024);
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await expect(page.getByRole("cell", { name: "Apple Studio 1 ✨", exact: true })).toBeVisible();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "light");
  await expect(page.locator(".connection-pill-wrap")).toHaveClass(/connected/);
  const spectrum = await page.locator(".connection-pill-wrap").evaluate((element) => {
    const style = getComputedStyle(element.querySelector(".connection-spectrum__edge")!);
    const moving = getComputedStyle(element.querySelector(".connection-spectrum__gradient")!);
    const inner = getComputedStyle(element.querySelector(".connection-spectrum__inner")!);
    const innerPaint = getComputedStyle(element.querySelector(".connection-spectrum__inner")!, "::before");
    const wrapper = getComputedStyle(element);
    return {
      animationName: moving.animationName,
      animationDuration: moving.animationDuration,
      movingFilter: moving.filter,
      willChange: moving.willChange,
      opacity: style.opacity,
      edgeWidth: style.paddingTop,
      colors: moving.backgroundImage,
      innerAnimationName: inner.animationName,
      innerOpacity: inner.opacity,
      innerFilter: inner.filter,
      innerWidth: inner.paddingTop,
      innerColors: innerPaint.backgroundImage,
      separator: wrapper.boxShadow,
      green: getComputedStyle(document.documentElement).getPropertyValue("--db-spectrum-green").trim(),
      cyan: getComputedStyle(document.documentElement).getPropertyValue("--db-spectrum-cyan").trim(),
      blue: getComputedStyle(document.documentElement).getPropertyValue("--db-spectrum-blue").trim(),
      orange: getComputedStyle(document.documentElement).getPropertyValue("--db-spectrum-orange").trim()
    };
  });
  expect(spectrum.animationName).toContain("connection-spectrum-translate");
  expect(spectrum.movingFilter).toBe("none");
  expect(spectrum.willChange).toBe("transform");
  expect(spectrum.animationDuration).toBe("5.6s");
  const firstTransform = await page.locator(".connection-spectrum__gradient").evaluate((element) => getComputedStyle(element).transform);
  await expect.poll(() => page.locator(".connection-spectrum__gradient").evaluate((element) => getComputedStyle(element).transform))
    .not.toBe(firstTransform);
  expect(Number(spectrum.opacity)).toBe(1);
  expect(spectrum.edgeWidth).toBe("1px");
  expect(spectrum.colors).toContain("rgb(255, 138, 0)");
  expect(spectrum.innerAnimationName).toBe("none");
  expect(Number(spectrum.innerOpacity)).toBeCloseTo(0.64, 2);
  expect(spectrum.innerFilter).toBe("none");
  expect(spectrum.innerWidth).toBe("1px");
  expect(spectrum.innerColors).toContain("rgb(255, 159, 10)");
  expect(spectrum.separator).not.toBe("none");
  expect(spectrum).toMatchObject({ green: "#00a63e", cyan: "#00a7c4", blue: "#006eff", orange: "#ff8a00" });
  await expect(page.locator(".connection-pill-wrap")).toHaveScreenshot("connection-spectrum-light-1440.png");
  await page.setViewportSize({ width: 1024, height: 640 });
  await expect(page.locator(".connection-pill-wrap")).toHaveScreenshot("connection-spectrum-light-1024.png");
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.locator(".connection-pill-wrap").hover();
  expect(Number(await page.locator(".connection-pill-wrap").evaluate((element) => getComputedStyle(element.querySelector(".connection-spectrum__edge")!).opacity))).toBe(1);
  // Headless Chromium keeps tabs visible; deliver the same visibility event deterministically.
  await page.evaluate(() => {
    Object.defineProperty(document, "hidden", { configurable: true, get: () => true });
    document.dispatchEvent(new Event("visibilitychange"));
  });
  await expect(page.locator(".connection-spectrum")).toHaveClass(/is-page-hidden/);
  await expect(page.locator(".connection-spectrum__gradient")).toHaveCSS("animation-play-state", "paused");
  await page.evaluate(() => {
    Reflect.deleteProperty(document, "hidden");
    document.dispatchEvent(new Event("visibilitychange"));
  });
  await expect(page.locator(".connection-spectrum")).not.toHaveClass(/is-page-hidden/);
  await page.locator(".connection-pill input").focus();
  const focusedSpectrum = await page.locator(".connection-pill-wrap").evaluate((element) => {
    const style = getComputedStyle(element.querySelector(".connection-spectrum__edge")!);
    const moving = getComputedStyle(element.querySelector(".connection-spectrum__gradient")!);
    const inner = getComputedStyle(element.querySelector(".connection-spectrum__inner")!);
    return { playState: moving.animationPlayState, opacity: style.opacity,
      willChange: moving.willChange, innerOpacity: inner.opacity };
  });
  expect(focusedSpectrum.playState).toBe("paused");
  expect(Number(focusedSpectrum.opacity)).toBeCloseTo(0.38, 2);
  expect(focusedSpectrum.willChange).toBe("auto");
  expect(Number(focusedSpectrum.innerOpacity)).toBeCloseTo(0.22, 2);
  await page.keyboard.press("Escape");

  await page.getByRole("button", { name: "切换界面主题" }).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  const darkSpectrum = await page.locator(".connection-pill-wrap").evaluate((element) => ({
    green: getComputedStyle(document.documentElement).getPropertyValue("--db-spectrum-green").trim(),
    cyan: getComputedStyle(document.documentElement).getPropertyValue("--db-spectrum-cyan").trim(),
    blue: getComputedStyle(document.documentElement).getPropertyValue("--db-spectrum-blue").trim(),
    opacity: getComputedStyle(document.documentElement).getPropertyValue("--db-spectrum-opacity").trim(),
    edgeWidth: getComputedStyle(element.querySelector(".connection-spectrum__edge")!).paddingTop,
    edge: getComputedStyle(element.querySelector(".connection-spectrum__gradient")!).backgroundImage,
    innerContent: getComputedStyle(element.querySelector(".connection-spectrum__inner")!, "::before").content
  }));
  expect(darkSpectrum).toMatchObject({ green: "#30d158", cyan: "#64d2ff", blue: "#0a84ff", opacity: "0.76" });
  expect(darkSpectrum.edgeWidth).toBe("1.5px");
  expect(darkSpectrum.edge).toContain("linear-gradient");
  expect(darkSpectrum.innerContent).toBe("none");
  await expect(page.locator(".connection-pill-wrap")).toHaveScreenshot("connection-spectrum-dark-1440.png");
});

test("notifies when a background editor execution completes and returns on click", async ({ page }) => {
  await connectMock(page);
  await replaceSql(page, "select /*notify_delay*/ 1");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "新建查询", exact: true }).click();

  const notification = page.locator(".app-toast-card").filter({ hasText: "[查询 1]执行成功" });
  await expect(notification).toBeVisible();
  await expect(notification).toContainText("耗时 38ms，点击查看");
  await notification.click();
  await expect(page.locator(".editor-tabs .el-tabs__item.is-active .editor-tab-title")).toHaveText("查询 1");
  await expect(notification).toBeHidden();
});

test("opens frosted notification center drawer grouped by time, marks all read, and dismisses entries manually", async ({ page }) => {
  await connectMock(page);
  const trigger = page.getByRole("button", { name: "系统状态和通知", exact: true });
  await expect(trigger).not.toContainText("链接正常");
  await expect(trigger).not.toContainText("自动提交");
  await replaceSql(page, "select /*notify_delay*/ 1");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "新建查询", exact: true }).click();

  const toast = page.locator(".app-toast-card").filter({ hasText: "[查询 1]执行成功" });
  await expect(toast).toBeVisible();

  await expect(trigger.locator(".notification-badge")).toHaveText("1");
  await expect(trigger).not.toContainText("链接已暂停");
  await trigger.click();

  // Floating toast stack hides while drawer is open
  await expect(page.locator(".app-notification-stack")).toHaveCount(0);

  const drawer = page.locator(".notification-center-drawer");
  await expect(drawer).toBeVisible();
  const backdrop = await drawer.evaluate((el) => {
    const style = getComputedStyle(el);
    return style.backdropFilter || (style as unknown as { webkitBackdropFilter?: string }).webkitBackdropFilter || "";
  });
  expect(backdrop).toContain("blur(");

  const recentGroup = drawer.getByRole("region", { name: "刚刚" });
  await expect(recentGroup).toContainText("[查询 1]执行成功");
  await expect(recentGroup).not.toContainText("链接已暂停");
  await expect(recentGroup).not.toContainText("链接正常");

  await drawer.getByRole("button", { name: "全部已读", exact: true }).click();
  await expect(trigger.locator(".notification-badge")).toHaveCount(0);
  await expect(drawer.locator(".notification-card__unread-dot")).toHaveCount(0);

  const executionCard = drawer.locator(".notification-card").filter({ hasText: "[查询 1]执行成功" });
  await executionCard.getByRole("button", { name: "关闭通知", exact: true }).click();
  await expect(executionCard).toHaveCount(0);
});

test("manages global JDBC slots, execution history, probing, abort and cleanup", async ({ page }) => {
  await connectMock(page);
  await replaceSql(page, "select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  await page.locator('button[aria-label="更多操作"]').click();
  const menuItems = page.getByRole("menuitem");
  await expect(menuItems.filter({ hasText: "任务管理器" })).toBeVisible();
  const labels = await menuItems.allTextContents();
  const historyIndex = labels.findIndex((value) => value.includes("查询历史"));
  const taskIndex = labels.findIndex((value) => value.includes("任务管理器"));
  const settingsIndex = labels.findIndex((value) => value.includes("设置"));
  expect(taskIndex).toBeGreaterThan(historyIndex);
  expect(taskIndex).toBeLessThan(settingsIndex);
  await menuItems.filter({ hasText: "任务管理器" }).click();

  const drawer = page.getByRole("dialog", { name: "任务管理器", exact: true });
  await expect(drawer).toBeVisible();
  expect((await drawer.boundingBox())?.width).toBeCloseTo(760, 0);
  await expect(drawer.locator(".jdbc-slot-row")).toHaveCount(10);
  await expect(drawer).toContainText("10 个线程");
  const idleRow = drawer.locator(".jdbc-slot-row.state-idle").filter({ hasText: "本地开发库" }).first();
  await idleRow.getByRole("button", { name: /探活/ }).click();
  await expect(idleRow).toContainText("探活 8 ms");

  const transactionRow = drawer.locator(".jdbc-slot-row.state-transaction");
  await expect(transactionRow).toContainText("未提交事务");
  await transactionRow.getByRole("button", { name: /展开线程/ }).click();
  await expect(transactionRow).toContainText("当前查询");
  await transactionRow.getByRole("button", { name: /查看SQL/ }).click();
  const sqlDialog = page.getByRole("dialog", { name: "完整 SQL", exact: true });
  await expect(sqlDialog.getByLabel("完整SQL内容")).toContainText("select id, name from sample for update");
  await page.keyboard.press("Escape");
  await transactionRow.getByRole("button", { name: /强制断开/ }).click();
  const confirmation = page.getByRole("dialog", { name: "强制断开 JDBC 连接", exact: true });
  await expect(confirmation).toContainText("全部未提交修改");
  await confirmation.getByRole("button", { name: "强制断开", exact: true }).click();
  await expect(page.getByText("JDBC 连接已强制断开", { exact: true })).toBeVisible();
  await expect(drawer.locator(".jdbc-slot-row.state-disconnected")).toHaveCount(1);

  await drawer.getByRole("button", { name: "清理过期数据", exact: true }).click();
  const cleanup = page.getByRole("dialog", { name: "清理过期数据", exact: true });
  await cleanup.getByRole("button", { name: "清理", exact: true }).click();
  await expect(drawer.locator(".jdbc-slot-row.state-disconnected")).toHaveCount(0);

  await page.keyboard.press("Escape");
  await expect(drawer).toBeHidden();
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
});

test("pinned column jump preserves editor focus after repeated SQL execution", async ({ page }) => {
  await connectMock(page);
  await replaceSql(page, "select wide_result");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "跳转列", exact: true }).click();
  const search = page.getByRole("textbox", { name: "搜索跳转列" });
  await expect(search).toBeFocused();
  await page.getByRole("button", { name: "固定跳转列面板", exact: true }).click();
  await expect(page.getByRole("button", { name: "固定跳转列面板", exact: true })).toHaveAttribute("aria-pressed", "true");
  for (const sql of ["select id, name from sample", "select wide_result"]) {
    await replaceSql(page, sql);
    await expect(page.getByRole("textbox", { name: "Editor content", exact: true })).toBeFocused();
    const previousResult = await page.locator('.result-tabs [role="tab"]').getAttribute("id");
    await page.keyboard.press("F8");
    await expect(page.locator('.result-tabs [role="tab"]')).not.toHaveAttribute("id", previousResult!);
    await expect(search).toBeVisible();
    await expect(page.getByRole("textbox", { name: "Editor content", exact: true })).toBeFocused();
  }
  await page.getByRole("button", { name: "关闭跳转列面板", exact: true }).click();
  await page.getByRole("button", { name: "跳转列", exact: true }).click();
  await expect(search).toBeFocused();
});

test("column jump preserves search and scroll position in both themes and locates single record fields", async ({ page }, testInfo) => {
  await connectMock(page);
  await replaceSql(page, "select wide_result");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  const scroller = page.locator(".result-virtual-grid__viewport");
  await scroller.evaluate(el => { el.scrollTop = 640; });
  await page.getByRole("button", { name: "跳转列", exact: true }).click();
  const panel = page.getByRole("complementary", { name: "跳转列面板" });
  const search = panel.getByRole("textbox", { name: "搜索跳转列" });
  await expect(search).toBeFocused();
  await search.fill("column_2");
  await panel.locator('[data-column-index="24"]').click();
  await expect(search).toHaveValue("column_2");
  await expect(page.locator(".result-column-jump-highlight")).toContainText("column_25");
  expect(await scroller.evaluate(el => el.scrollTop)).toBe(640);
  expect(await scroller.evaluate(el => el.scrollLeft)).toBeGreaterThan(0);
  const tableBounds = await page.locator(".table-host").boundingBox();
  const panelBounds = await panel.boundingBox();
  expect(panelBounds!.width).toBe(280);
  expect(panelBounds!.x).toBeCloseTo(tableBounds!.x + tableBounds!.width, 0);
  await page.screenshot({ path: testInfo.outputPath("column-jump-light.png") });
  await page.getByRole("button", { name: "切换界面主题", exact: true }).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  await search.press("ArrowDown");
  await search.press("Enter");
  await expect(search).toHaveValue("column_2");
  await expect(search).toBeFocused();
  await page.screenshot({ path: testInfo.outputPath("column-jump-dark.png") });
  await panel.getByRole("button", { name: "固定跳转列面板", exact: true }).click();
  await expect(panel.getByRole("button", { name: "固定跳转列面板", exact: true })).toHaveAttribute("aria-pressed", "true");
  await panel.getByRole("button", { name: "关闭跳转列面板", exact: true }).click();
  await page.getByRole("button", { name: "跳转列", exact: true }).click();
  await expect(search).toHaveValue("column_2");
  await page.locator('.result-cell[data-grid-row="20"][data-grid-column="25"]').click();
  await page.getByRole("button", { name: "单个记录查看", exact: true }).click();
  await expect(page.locator(".record-view--grid")).toHaveCount(0);
  await search.fill("column_30");
  await search.press("Enter");
  await expect(page.locator(".result-field-jump-highlight")).toContainText("column_30");
  await expect(search).toHaveValue("column_30");
  expect(await scroller.evaluate(el => el.scrollTop)).toBeGreaterThan(0);
  await page.screenshot({ path: testInfo.outputPath("column-jump-single-record.png") });
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await expect(panel).toBeVisible();
  await expect(search).toHaveValue("");
});

for (const filtered of [false, true]) {
  test(`restores result viewport across result and editor switches${filtered ? " after field filtering" : ""}`, async ({ page }) => {
    test.setTimeout(90_000);
    await connectMock(page);
    const grid = page.locator(".record-view--grid .result-virtual-grid");
    const viewport = grid.locator(".result-virtual-grid__viewport");
    const resultTab = (index: number) => page.locator(".result-tabs").getByRole("tab", { name: `结果 ${index}`, exact: true });
    const editorTab = (index: number) => page.locator(".editor-tabs .editor-tab-title")
      .filter({ hasText: new RegExp(`^查询 ${index}$`) });
    const filterFields = async (start: number) => {
      if (!filtered) return;
      await page.locator(".result-actions .el-select").click();
      const dropdown = page.locator(".el-select__popper:visible");
      for (let index = start; index < start + 24; index++) {
        await dropdown.locator(".column-option > span").filter({ hasText: new RegExp(`^column_${index}$`) }).click();
      }
      await page.keyboard.press("Escape");
      await expect(grid).toHaveAttribute("aria-colcount", "25");
    };
    const selectedFields = async () => {
      await page.locator(".result-actions .el-select").click();
      const dropdown = page.locator(".el-select__popper:visible");
      await expect(dropdown).toBeVisible();
      const selectedOptions = dropdown.locator(".el-select-dropdown__item.is-selected .column-option > span");
      await expect(selectedOptions).toHaveCount(24);
      const selected = await selectedOptions.allTextContents();
      await page.keyboard.press("Escape");
      return selected;
    };
    const snapshot = () => grid.evaluate(element => {
      const viewport = element.querySelector<HTMLElement>(".result-virtual-grid__viewport")!;
      const bounds = viewport.getBoundingClientRect();
      const first = [...viewport.querySelectorAll<HTMLElement>(".result-cell")].find(cell => {
        const rect = cell.getBoundingClientRect();
        return rect.left >= bounds.left + 34 - 0.5 && rect.right <= bounds.right + 0.5
          && rect.top >= bounds.top - 0.5 && rect.bottom <= bounds.bottom + 0.5;
      });
      const header = first && element.querySelector<HTMLElement>(`.result-virtual-grid__header-cell[data-grid-column="${first.dataset.gridColumn}"]`);
      const cellLeft = first && first.getBoundingClientRect().left - parseFloat(getComputedStyle(first).marginLeft);
      const alignmentOffset = header && cellLeft !== undefined ? header.getBoundingClientRect().left - cellLeft : undefined;
      return { left: viewport.scrollLeft, top: viewport.scrollTop, row: first?.dataset.gridRow,
        column: first?.dataset.gridColumn, value: first?.textContent?.trim(),
        aligned: alignmentOffset !== undefined && Math.abs(alignmentOffset) < 1 };
    });
    const executeWide = async () => {
      await replaceSql(page, "select wide_result");
      await page.getByRole("button", { name: "执行", exact: true }).click();
      await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
    };

    await executeWide();
    await filterFields(2);
    const firstFields = filtered ? await selectedFields() : [];
    const columnTenOffset = await grid.locator('.result-virtual-grid__header-cell[data-grid-column="9"]')
      .evaluate(element => parseFloat((element as HTMLElement).style.left));
    await viewport.evaluate((element, left) => { element.scrollLeft = left; element.scrollTop = 288; }, columnTenOffset);
    await expect(grid).toHaveAttribute("aria-busy", "false");
    await expect.poll(async () => (await snapshot()).value).toBe(filtered ? "R10 C11" : "R10 C10");
    await expect.poll(async () => (await snapshot()).aligned).toBe(true);
    const first = await snapshot();
    expect(first, JSON.stringify(first)).toMatchObject({ aligned: true });

    await page.locator(".execute-control .el-dropdown__caret-button").click();
    await page.getByRole("menuitem", { name: "在新结果集执行当前语句", exact: true }).click();
    await expect(resultTab(2)).toHaveClass(/is-active/);
    await filterFields(3);
    const secondFields = filtered ? await selectedFields() : [];
    await viewport.evaluate(element => { element.scrollLeft = 450; element.scrollTop = 640; });
    await expect(grid).toHaveAttribute("aria-busy", "false");
    await expect.poll(async () => (await snapshot()).aligned).toBe(true);
    const second = await snapshot();
    await resultTab(1).click();
    await expect.poll(snapshot).toEqual(first);
    if (filtered) expect(await selectedFields()).toEqual(firstFields);
    await resultTab(2).click();
    await expect.poll(snapshot).toEqual(second);

    await page.getByRole("button", { name: "新建查询", exact: true }).click();
    await expect(grid).toHaveCount(0);
    await executeWide();
    await filterFields(4);
    const otherFields = filtered ? await selectedFields() : [];
    await viewport.evaluate(element => { element.scrollLeft = 800; element.scrollTop = 960; });
    await expect(grid).toHaveAttribute("aria-busy", "false");
    await expect.poll(async () => (await snapshot()).aligned).toBe(true);
    const other = await snapshot();
    for (let round = 0; round < 2; round++) {
      await editorTab(1).click();
      await expect(resultTab(2)).toHaveClass(/is-active/);
      await expect.poll(snapshot).toEqual(second);
      if (filtered) expect(await selectedFields()).toEqual(secondFields);
      await resultTab(1).click();
      await expect.poll(snapshot).toEqual(first);
      if (filtered) expect(await selectedFields()).toEqual(firstFields);
      await resultTab(2).click();
      await editorTab(2).click();
      await expect.poll(snapshot).toEqual(other);
      if (filtered) expect(await selectedFields()).toEqual(otherFields);
    }
  });
}

test("uses the unified 200 by 30 virtual result grid with native wheel scrolling", async ({ page }) => {
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.type("select /*wide_result*/ 1");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await expect(page.locator(".result-virtual-grid")).toBeVisible();
  const legacyTypography = await resultTypography(page);
  expect(legacyTypography).toMatchObject({
    cellSize: "12px",
    cellWeight: "400",
    cellVariant: "tabular-nums",
    cellHeight: "27px",
    cellLineHeight: "27px",
    cellOverflow: "hidden",
    cellTextOverflow: "ellipsis",
    cellWhiteSpace: "nowrap",
    titleSize: "12px",
    titleWeight: "600"
  });
  expect(legacyTypography.cellFamily).toContain("-apple-system");
  expect(legacyTypography.titleFamily).toBe(legacyTypography.cellFamily);
  const resultScroller = page.locator(".result-virtual-grid__viewport");
  await page.locator(".result-cell").filter({ hasText: /^1$/ }).first().click();
  await expect(page.locator(".result-cell.focused")).toHaveText("1");
  await page.keyboard.press("ArrowRight");
  await expect(page.locator(".result-cell.focused")).toHaveText("R1 C2");
  await page.keyboard.press("Shift+ArrowDown");
  await expect(page.locator(".result-cell.selected")).toHaveCount(2);
  await expect(page.locator(".result-cell.focused")).toHaveText("R2 C2");
  await page.keyboard.press("ArrowDown");
  for (let index = 0; index < 20; index++) await page.keyboard.press("ArrowDown");
  for (let index = 0; index < 15; index++) await page.keyboard.press("ArrowRight");
  await expect(page.locator(".result-cell.focused")).toHaveText("R23 C17");
  const legacyFocusVisibility = await page.locator(".result-cell.focused").evaluate((element) => {
    const bounds = element.getBoundingClientRect();
    const viewport = element.closest(".result-virtual-grid__viewport")!.getBoundingClientRect();
    return bounds.top >= viewport.top && bounds.bottom <= viewport.bottom
      && bounds.left >= viewport.left + 34 && bounds.right <= viewport.right;
  });
  expect(legacyFocusVisibility).toBe(true);
  for (let index = 0; index < 22; index++) await page.keyboard.press("ArrowUp");
  for (let index = 0; index < 16; index++) await page.keyboard.press("ArrowLeft");
  await expect(page.locator(".result-cell.focused")).toHaveText("1");
  await resultScroller.hover();
  await page.mouse.wheel(0, 320);
  await page.mouse.wheel(480, 0);
  await page.waitForTimeout(50);

  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  const settings = page.getByRole("dialog", { name: "设置", exact: true });
  await expect(settings.getByText("预渲染缓冲(屏宽)", { exact: true })).toBeVisible();
  await expect(settings.getByRole("spinbutton", { name: "预渲染缓冲", exact: true })).toHaveValue("1.0");
  await settings.getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect(settings).toBeHidden();

  const grid = page.locator(".result-virtual-grid__viewport");
  await expect(grid).toBeVisible();
  await expect(page.locator(".result-virtual-grid")).toHaveCount(1);
  const optimizedTypography = await resultTypography(page);
  expect(optimizedTypography).toEqual(legacyTypography);
  await expect.poll(() => grid.evaluate((element) => ({
    top: Math.round(element.scrollTop), left: Math.round(element.scrollLeft)
  }))).toEqual({ top: 320, left: 480 });
  const navigationTarget = await grid.evaluate((element) => {
    const viewport = element.getBoundingClientRect();
    const cell = [...element.querySelectorAll<HTMLElement>(".result-virtual-grid__cell")].find((item) => {
      const bounds = item.getBoundingClientRect();
      return bounds.top >= viewport.top && bounds.bottom <= viewport.bottom
        && bounds.left >= viewport.left + 34 && bounds.right <= viewport.right;
    });
    if (!cell) throw new Error("No virtual cell is fully visible for keyboard navigation");
    return { row: cell.dataset.gridRow!, column: cell.dataset.gridColumn! };
  });
  await grid.locator(`[data-grid-row="${navigationTarget.row}"][data-grid-column="${navigationTarget.column}"]`).click();
  await page.keyboard.press("ArrowRight");
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("Shift+ArrowRight");
  await expect(page.locator(".result-virtual-grid .result-cell.focused")).toHaveCount(1);
  await expect(page.locator(".result-virtual-grid .result-cell.selected")).toHaveCount(2);
  for (let index = 0; index < 18; index++) await page.keyboard.press("ArrowDown");
  for (let index = 0; index < 10; index++) await page.keyboard.press("ArrowRight");
  await expect.poll(() => page.locator(".result-virtual-grid .result-cell.focused").evaluate((element) => {
      const bounds = element.getBoundingClientRect();
      const viewport = element.closest(".result-virtual-grid__viewport")!.getBoundingClientRect();
      return bounds.top >= viewport.top && bounds.bottom <= viewport.bottom
        && bounds.left >= viewport.left + 34 && bounds.right <= viewport.right;
    })).toBe(true);
  await grid.evaluate((element) => {
    element.scrollTop = 1600;
    element.scrollLeft = 1200;
    element.dispatchEvent(new Event("scroll"));
  });
  await page.waitForTimeout(50);
  const rendered = await grid.evaluate((element) => {
    const root = element.parentElement!;
    const headers = [...root.querySelectorAll<HTMLElement>(".result-virtual-grid__header-cell")];
    const widths = headers.map((header) => header.getBoundingClientRect().width);
    return {
      rows: element.querySelectorAll(".result-virtual-grid__row").length,
      headers: headers.length,
      cells: element.querySelectorAll(".result-virtual-grid__cell").length,
      renderedWidth: widths.reduce((sum, width) => sum + width, 0),
      maximumColumnWidth: Math.max(0, ...widths),
      bodyHeight: element.clientHeight,
      bodyWidth: Math.max(0, element.clientWidth - 34),
      top: element.scrollTop
    };
  });
  expect(rendered.rows).toBeLessThanOrEqual(Math.ceil(rendered.bodyHeight * 3 / 32) + 2);
  expect(rendered.renderedWidth).toBeLessThanOrEqual(
    rendered.bodyWidth * 3 + rendered.maximumColumnWidth * 2 + 1);
  expect(rendered.cells).toBe(rendered.rows * rendered.headers);

  const optimizedGrid = page.locator(".result-virtual-grid");
  await grid.evaluate(async (element) => {
    const maximumLeft = Math.max(0, element.scrollWidth - element.clientWidth);
    element.scrollLeft = 0;
    element.dispatchEvent(new Event("scroll"));
    await Promise.resolve();
    element.scrollLeft = maximumLeft;
    element.dispatchEvent(new Event("scroll"));
    await new Promise<void>((resolve) => requestAnimationFrame(() => resolve()));
  });
  await expect(optimizedGrid).not.toHaveClass(/is-seeking/);
  const jumpState = await grid.evaluate((element) => {
    const viewport = element.getBoundingClientRect();
    const visibleCells = [...element.querySelectorAll<HTMLElement>(".result-virtual-grid__cell")]
      .filter((cell) => {
        const bounds = cell.getBoundingClientRect();
        return bounds.bottom > viewport.top && bounds.top < viewport.bottom
          && bounds.right > viewport.left + 34 && bounds.left < viewport.right;
      });
    return {
      visibleCells: visibleCells.length,
      placeholders: visibleCells.filter((cell) => cell.querySelector(".result-virtual-grid__seek-bar")).length,
      populated: visibleCells.filter((cell) => (cell.textContent ?? "").trim().length > 0).length,
      targetColumnVisible: visibleCells.some((cell) => cell.dataset.gridColumn === "29")
    };
  });
  expect(jumpState.visibleCells).toBeGreaterThan(0);
  expect(jumpState.placeholders).toBe(0);
  expect(jumpState.populated).toBe(jumpState.visibleCells);
  expect(jumpState.targetColumnVisible).toBe(true);
  await expect(optimizedGrid).not.toHaveClass(/is-seeking/);
  await expect.poll(() => grid.evaluate((element) => [...element.querySelectorAll<HTMLElement>(
    '.result-virtual-grid__cell[data-grid-column="29"]')]
    .some((cell) => (cell.textContent ?? "").trim().length > 0))).toBe(true);

  const cdp = await page.context().newCDPSession(page);
  await cdp.send("Emulation.setCPUThrottlingRate", { rate: 4 });
  const jumpCoverage = await grid.evaluate(async (element) => {
    const maximumTop = Math.max(0, element.scrollHeight - element.clientHeight);
    const maximumLeft = Math.max(0, element.scrollWidth - element.clientWidth);
    const targets = [[0.15, 0.1], [0.85, 0.75], [0.35, 0.95], [0.7, 0.25]];
    const samples: number[] = [];
    for (const [topRatio, leftRatio] of targets) {
      element.scrollTop = maximumTop * topRatio;
      element.scrollLeft = maximumLeft * leftRatio;
      element.dispatchEvent(new Event("scroll"));
      await Promise.resolve();
      await new Promise<void>((resolve) => requestAnimationFrame(() => resolve()));
      const viewport = element.getBoundingClientRect();
      samples.push([...element.querySelectorAll(".result-virtual-grid__cell")]
        .filter(cell => (cell.textContent ?? "").trim().length > 0)
        .map((cell) => cell.getBoundingClientRect())
        .filter((bounds) => bounds.bottom > viewport.top && bounds.top < viewport.bottom
          && bounds.right > viewport.left + 34 && bounds.left < viewport.right).length);
    }
    return samples;
  });
  await cdp.send("Emulation.setCPUThrottlingRate", { rate: 1 });
  expect(jumpCoverage.every((visibleCells) => visibleCells > 0)).toBe(true);
  await expect(optimizedGrid.locator(".result-virtual-grid__seek-bar")).toHaveCount(0);
  await expect(optimizedGrid).not.toHaveClass(/is-seeking/);
  const alignment = await grid.evaluate((element) => {
    const root = element.parentElement!;
    const viewport = element.getBoundingClientRect();
    const header = root.querySelector(".result-virtual-grid__header")!.getBoundingClientRect();
    const headerCell = root.querySelector(".result-virtual-grid__header-cell")!.getBoundingClientRect();
    const cell = element.querySelector(".result-virtual-grid__cell")!.getBoundingClientRect();
    const gutterElement = element.querySelector<HTMLElement>(
      ".result-virtual-grid__row .result-virtual-grid__gutter")!;
    const gutter = gutterElement.getBoundingClientRect();
    return {
      headerBottom: Math.round(header.bottom),
      viewportTop: Math.round(viewport.top),
      headerCellLeft: Math.round(headerCell.left),
      cellLeft: Math.round(cell.left),
      gutterLeft: Math.round(gutter.left),
      viewportLeft: Math.round(viewport.left),
      gutterBackground: getComputedStyle(gutterElement).backgroundColor
    };
  });
  expect(alignment.headerBottom).toBe(alignment.viewportTop);
  expect(alignment.gutterLeft).toBe(alignment.viewportLeft);
  expect(alignment.cellLeft - alignment.headerCellLeft).toBe(3);
  expect(alignment.gutterBackground).not.toMatch(/rgba\([^)]*,\s*0?\.\d+\)/);
  expect(alignment.gutterBackground).not.toContain(" / ");

  const selectedBeforeScrollbarDrag = await optimizedGrid.locator(".result-cell.selected").count();
  const scrollbarDragPoints = await grid.evaluate((element) => {
    const bounds = element.getBoundingClientRect();
    return {
      verticalStart: { x: bounds.right - 3, y: bounds.top + bounds.height / 2 },
      horizontalStart: { x: bounds.left + bounds.width / 2, y: bounds.bottom - 3 },
      body: { x: bounds.left + 80, y: bounds.top + 48 }
    };
  });
  await page.mouse.move(scrollbarDragPoints.verticalStart.x, scrollbarDragPoints.verticalStart.y);
  await page.mouse.down();
  await page.mouse.move(scrollbarDragPoints.body.x, scrollbarDragPoints.body.y);
  await page.mouse.up();
  await page.mouse.move(scrollbarDragPoints.horizontalStart.x, scrollbarDragPoints.horizontalStart.y);
  await page.mouse.down();
  await page.mouse.move(scrollbarDragPoints.body.x, scrollbarDragPoints.body.y);
  await page.mouse.up();
  await expect(optimizedGrid).not.toHaveClass(/is-scrollbar-dragging/);
  await expect(optimizedGrid.locator(".result-cell.selected")).toHaveCount(selectedBeforeScrollbarDrag);

  const optimizedMenuPoint = await grid.evaluate((element) => {
    const viewport = element.getBoundingClientRect();
    const cell = [...element.querySelectorAll(".result-virtual-grid__cell")]
      .map((item) => item.getBoundingClientRect())
      .find((bounds) => bounds.left >= viewport.left + 34 && bounds.right <= viewport.right
        && bounds.top >= viewport.top && bounds.bottom <= viewport.bottom);
    if (!cell) throw new Error("No optimized result cell is fully visible");
    return { x: cell.left + cell.width / 2, y: cell.top + cell.height / 2 };
  });
  await page.mouse.click(optimizedMenuPoint.x, optimizedMenuPoint.y, { button: "right" });
  const optimizedMenuBounds = await page.locator(".result-data-context-menu").boundingBox();
  if (!optimizedMenuBounds) throw new Error("Optimized result context menu is not measurable");
  expect(Math.abs(optimizedMenuBounds.x - optimizedMenuPoint.x)).toBeLessThanOrEqual(2);
  expect(Math.abs(optimizedMenuBounds.y - optimizedMenuPoint.y)).toBeLessThanOrEqual(2);
  await page.keyboard.press("Escape");
  await expect(page.locator(".result-data-context-menu")).toBeHidden();

  const fieldSelector = page.locator(".result-actions .el-select");
  await fieldSelector.click();
  const fieldDropdown = page.locator(".el-select__popper:visible");
  await expect(fieldDropdown).toBeVisible();
  const selectorBounds = await fieldSelector.boundingBox();
  const dropdownBounds = await fieldDropdown.boundingBox();
  if (!selectorBounds || !dropdownBounds) throw new Error("Field selector dropdown is not measurable");
  expect(Math.abs(dropdownBounds.width - selectorBounds.width)).toBeLessThanOrEqual(2);
  const longDetail = fieldDropdown.locator(".column-option small").first();
  await expect(longDetail).toHaveAttribute("title",
    "用于验证字段筛选宽度约束的超长中文注释 Long field remark that must never expand the selector dropdown");
  expect(await longDetail.evaluate((element) => {
    const style = getComputedStyle(element);
    return {
      clipped: element.scrollWidth > element.clientWidth,
      overflow: style.overflow,
      textOverflow: style.textOverflow,
      whiteSpace: style.whiteSpace
    };
  })).toEqual({ clipped: true, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" });
  await page.getByRole("option", { name: /column_1/ }).first().click();
  await page.keyboard.press("Escape");
  await expect(optimizedGrid.locator(".result-column-title")).toHaveCount(1);
  await expect(optimizedGrid.locator(".result-column-title")).toHaveText("column_1");
  await expect(optimizedGrid.locator(".result-virtual-grid__header")).toBeVisible();
  await expect.poll(() => grid.evaluate((element) => element.scrollLeft)).toBe(0);

  await page.setViewportSize({ width: 1024, height: 640 });
  await fieldSelector.click();
  const compactSelectorBounds = await fieldSelector.boundingBox();
  const compactDropdownBounds = await fieldDropdown.boundingBox();
  if (!compactSelectorBounds || !compactDropdownBounds) {
    throw new Error("Compact field selector dropdown is not measurable");
  }
  expect(Math.abs(compactDropdownBounds.width - compactSelectorBounds.width)).toBeLessThanOrEqual(2);
  expect(compactDropdownBounds.x + compactDropdownBounds.width).toBeLessThanOrEqual(1024);
  await page.getByRole("option", { name: /column_1/ }).first().click();
  await page.keyboard.press("Escape");
  await page.setViewportSize({ width: 1440, height: 900 });
  await expect(optimizedGrid.locator(".result-column-title").first()).toHaveText("column_1");

  const virtualFilterButton = page.getByRole("button", { name: "筛选 column_1", exact: true });
  const virtualFilterPopover = page.locator(".result-filter-popover:visible").filter({ hasText: "筛选 column_1" });
  await virtualFilterButton.click();
  await virtualFilterPopover.locator(".el-select").first().click();
  await page.getByRole("option", { name: "大于", exact: true }).click();
  await page.waitForTimeout(250);
  await expect(virtualFilterPopover).toBeVisible();
  await expect(virtualFilterPopover.getByRole("textbox", { name: "筛选值", exact: true })).toBeVisible();
  await page.getByRole("textbox", { name: "筛选值", exact: true }).fill("199");
  await page.getByRole("button", { name: "应用", exact: true }).click();
  await expect(virtualFilterPopover).toHaveCount(0);
  await expect(page.getByText("显示 1 / 已加载 200 行 · 38 ms", { exact: true })).toBeVisible();
  await expect(optimizedGrid.locator(".result-virtual-grid__header")).toBeVisible();
  await expect(optimizedGrid.locator(".result-column-title").first()).toHaveText("column_1");
  await expect.poll(() => grid.evaluate((element) => element.scrollTop)).toBe(0);

  await virtualFilterButton.click();
  await virtualFilterPopover.getByRole("button", { name: "清除", exact: true }).click();
  await expect(virtualFilterPopover).toHaveCount(0);
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  const nativeScrollStart = await grid.evaluate((element) => element.scrollTop);
  await grid.hover();
  await page.mouse.wheel(0, 96);
  await expect.poll(() => grid.evaluate((element) => element.scrollTop)).toBeGreaterThan(nativeScrollStart);
  const optimizedPosition = await grid.evaluate((element) => ({
    top: element.scrollTop, left: element.scrollLeft
  }));

  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  const reopenedSettings = page.getByRole("dialog", { name: "设置", exact: true });
  await expect(reopenedSettings.getByText("预渲染缓冲(屏宽)", { exact: true })).toBeVisible();
  await reopenedSettings.getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect(page.locator(".result-virtual-grid")).toBeVisible();

  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  const finalSettings = page.getByRole("dialog", { name: "设置", exact: true });
  await expect(finalSettings.getByText("预渲染缓冲(屏宽)", { exact: true })).toBeVisible();
  await finalSettings.getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect.poll(() => page.locator(".result-virtual-grid__viewport").evaluate((element) => ({
    top: Math.round(element.scrollTop), left: Math.round(element.scrollLeft)
  }))).toEqual({ top: Math.round(optimizedPosition.top), left: Math.round(optimizedPosition.left) });
});

test("shares completion cache across editors and refreshes it only from the object explorer", async ({ page }) => {
  await connectMock(page);
  await expectCompletionUpdated(page);
  const completionRequests = () => completionRequestCounts.get(page) ?? 0;
  await expect.poll(completionRequests).toBe(1);

  await page.getByRole("button", { name: "新建查询", exact: true }).click();
  await expect(page.locator(".editor-tabs .el-tabs__item")).toHaveCount(2);
  await expect.poll(completionRequests).toBe(1);

  await page.getByRole("button", { name: "更多操作", exact: true }).click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  await expect(page.getByTestId("completion-cache-stats")).toContainText("1个环境");
  await page.getByRole("button", { name: "清理全部补全缓存", exact: true }).click();
  const clearDialog = page.getByRole("dialog", { name: "清理补全缓存", exact: true });
  await expect(clearDialog.getByText("对象树、数据库连接和查询结果不会受到影响", { exact: false })).toBeVisible();
  await clearDialog.getByRole("button", { name: "清理", exact: true }).click();
  await expect(clearDialog).toBeHidden();
  await expect(page.getByTestId("completion-cache-stats")).toContainText("约 0 B · 0个环境");
  await page.waitForTimeout(150);
  await expect.poll(completionRequests).toBe(1);
  await page.getByRole("dialog", { name: "设置", exact: true }).getByRole("button", { name: "Close this dialog", exact: true }).click();

  await page.mouse.move(720, 420);
  await page.getByRole("button", { name: "数据库对象", exact: true })
    .evaluate((element) => (element as HTMLButtonElement).click());
  await expect(page.getByRole("button", { name: "刷新对象树", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "刷新对象树", exact: true }).click();
  const refreshDialog = page.getByRole("dialog", { name: "刷新 SQL 补全缓存", exact: true });
  await expect(refreshDialog).toBeVisible();
  await refreshDialog.getByText("eastwealthcrawler", { exact: true }).click();
  await refreshDialog.getByRole("button", { name: "开始缓存", exact: true }).click();
  await expect.poll(completionRequests).toBe(2);
  await expectCompletionUpdated(page);
});

test("edits a FOR UPDATE result in two stages before committing", async ({ page }) => {
  test.setTimeout(60_000);
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText("select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  const transactionShell = page.locator(".transaction-actions-shell");
  await expect.poll(() => transactionShell.evaluate(element => getComputedStyle(element).animationName)).toBe("none");
  for (const [width, theme] of [[1440, "light"], [1440, "dark"], [1024, "dark"], [1024, "light"]] as const) {
    await page.setViewportSize({ width, height: 900 });
    if (await page.locator("html").getAttribute("data-theme") !== theme) {
      await page.getByRole("button", { name: "切换界面主题", exact: true }).click();
    }
    const geometry = await page.getByRole("group", { name: "事务操作", exact: true }).evaluate(group => {
      const shell = group.parentElement!.getBoundingClientRect();
      const buttons = [...group.querySelectorAll("button")].map(button => {
        const rect = button.getBoundingClientRect();
        return { x: rect.x, y: rect.y, right: rect.right, width: rect.width, height: rect.height,
          visibleWidth: Math.min(rect.right, shell.right) - Math.max(rect.left, shell.left),
          radius: getComputedStyle(button).borderRadius };
      });
      return { width: shell.width, buttons, gap: buttons[1].x - buttons[0].right };
    });
    expect(geometry.width).toBe(70);
    expect(geometry.gap).toBe(6);
    expect(geometry.buttons).toHaveLength(2);
    expect(geometry.buttons[0].y).toBe(geometry.buttons[1].y);
    for (const button of geometry.buttons) {
      expect(button).toMatchObject({ width: 32, height: 34, visibleWidth: 32, radius: "10px" });
    }
  }
  await page.setViewportSize({ width: 1440, height: 900 });

  const unlock = page.getByRole("button", { name: "切换结果编辑模式", exact: true });
  const post = page.getByRole("button", { name: "应用更改", exact: true });
  await expect(unlock).toBeEnabled();
  await expect(post).toHaveCount(0);
  await unlock.click();
  await expect(unlock).toHaveAttribute("aria-pressed", "true");
  await expect(post).toBeDisabled();
  await expect(page.getByRole("button", { name: "新增行", exact: true })).toBeEnabled();
  const editOperations = page.getByRole("group", { name: "结果编辑操作", exact: true });
  await expect.poll(() => editOperations.evaluate((element) => getComputedStyle(element).animationName))
    .toBe("none");
  const editActionPositions = await Promise.all([
    "应用更改", "撤销结果草稿", "新增行", "删除行", "变更清单", "切换结果编辑模式"
  ].map(async (label) => (await page.getByRole("button", { name: label, exact: true }).boundingBox())?.x));
  expect(editActionPositions.every((value) => value !== undefined)).toBe(true);
  expect(editActionPositions).toEqual([...editActionPositions].sort((left, right) => Number(left) - Number(right)));
  await expect(page.locator(".result-header")).toHaveScreenshot("result-edit-actions-expanded-light.png");

  await page.locator(".result-cell").filter({ hasText: /^Apple Studio 1 ✨$/ }).first().dblclick();
  const cellEditor = page.getByRole("textbox", { name: "编辑结果值", exact: true });
  await expect(cellEditor).toBeVisible();
  await cellEditor.fill("Edited locally");
  await cellEditor.press("Enter");
  await expect(page.locator(".result-cell-pending").filter({ hasText: "Edited locally" })).toBeVisible();
  await page.keyboard.press("ArrowLeft");
  await expect(page.locator(".result-cell.focused")).toHaveText("1");
  await page.keyboard.press("Enter");
  await expect(cellEditor).toBeVisible();
  await expect(cellEditor).toHaveValue("1");
  await cellEditor.press("Enter");
  await expect(post).toBeEnabled();

  await unlock.click();
  await expect(page.getByText("仍有未应用的修改，请先应用或撤销后再退出编辑模式", { exact: true })).toBeVisible();
  await expect(unlock).toHaveAttribute("aria-pressed", "true");

  await page.getByRole("button", { name: "变更清单", exact: true }).click();
  const changes = page.getByRole("dialog", { name: "结果变更清单", exact: true });
  await expect(changes).toContainText("UPDATE `demo`.`sample` SET `name` = ? WHERE `id` = ?");
  await changes.getByRole("button", { name: "关闭", exact: true }).click();

  await post.click();
  await expect(page.locator(".result-cell-posted").filter({ hasText: "Edited locally" })).toBeVisible();
  await expect(post).toBeDisabled();
  await unlock.click();
  await expect(unlock).toHaveAttribute("aria-pressed", "false");
  await expect(page.getByRole("group", { name: "结果编辑操作", exact: true })).toHaveCount(0);
  await page.getByRole("button", { name: "提交事务", exact: true }).click();
  await expect(page.locator(".result-cell-pending, .result-cell-posted")).toHaveCount(0);
  await expect(unlock).toBeDisabled();
});

test("delays the result edit mode tooltip before showing it", async ({ page }) => {
  test.setTimeout(45_000);
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await replaceSql(page, "select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  const unlock = page.getByRole("button", { name: "切换结果编辑模式", exact: true });
  const tooltip = page.getByRole("tooltip").filter({ hasText: "进入结果编辑模式" });
  await expect(unlock).toBeEnabled();
  await unlock.hover();
  await page.waitForTimeout(700);
  await expect(tooltip).toHaveCount(0);
  await page.waitForTimeout(450);
  await expect(tooltip).toBeVisible();

  await page.mouse.move(10, 10);
  await expect(tooltip).toBeHidden({ timeout: 300 });
});

test("clones all selected result rows as local insert drafts", async ({ page }) => {
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await replaceSql(page, "select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();

  const rowNumbers = page.locator(".result-row-number:not(.result-row-number-header)");
  const first = await rowNumbers.nth(0).boundingBox();
  const second = await rowNumbers.nth(1).boundingBox();
  if (!first || !second) throw new Error("Result row numbers are not measurable");
  await page.mouse.move(first.x + first.width / 2, first.y + first.height / 2);
  await page.mouse.down();
  await page.mouse.move(second.x + second.width / 2, second.y + second.height / 2, { steps: 3 });
  await page.mouse.up();
  await rowNumbers.nth(1).click({ button: "right" });
  const clone = page.getByRole("menuitem", { name: "克隆", exact: true });
  await expect(clone).toBeEnabled();
  await clone.click();

  await expect(page.getByText("202 行 · 38 ms", { exact: true })).toBeVisible();
  await expect(page.locator(".execution-status")).toHaveText("已选中 2 行");
  await page.getByRole("button", { name: "变更清单", exact: true }).click();
  const changes = page.getByRole("dialog", { name: "结果变更清单", exact: true });
  await expect(changes.getByText("克隆新增", { exact: true })).toHaveCount(2);
  await expect(changes).toContainText("INSERT INTO `demo`.`sample`");
  await changes.getByRole("button", { name: "关闭", exact: true }).click();

  await page.getByRole("button", { name: "撤销结果草稿", exact: true }).click();
  await expect(page.getByText("201 行 · 38 ms", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "撤销结果草稿", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
});

async function seedValuePreviews(page: Page, values: Array<string | null>): Promise<void> {
  await expect(page.locator(".editor-tab-title").first()).toBeVisible();
  await page.evaluate(async values => {
    const queryPath = "/src/stores/query.ts";
    const editorPath = "/src/stores/editor.ts";
    const store = (await import(queryPath)).useQueryStore();
    const editorId = (await import(editorPath)).useEditorStore().activeId;
    store.start(editorId, "reading-preview");
    store.addResult(editorId, { resultIndex: 0, sql: "select id, name from sample", type: "QUERY",
      columns: ["id", "name"], columnDetails: ["id", "name"].map(name => ({
        label: name, name, typeName: "VARCHAR", jdbcType: 12, remarks: "", catalog: "", schema: "", table: "sample"
      })), rows: values.map((value, rowIndex) => [String(rowIndex + 1), value]),
      updateCount: -1, truncated: false, complete: true, durationMs: 1 });
    store.complete(editorId, { durationMs: 1 });
  }, values);
}

test("large text reading preserves native copy, font state and both result preview entries", async ({ page, context }) => {
  test.setTimeout(60_000);
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  const value = "ABC123456789XY中文，abcdefghi  123456789012\n第二行🙂\tA1B2C3D4";
  await seedValuePreviews(page, [value, '{"id":"ABC123456789XY"}', "", null]);
  const cell = (row: number) => page.locator(`.record-view--grid .result-cell[data-grid-row="${row}"][data-grid-column="1"]`);
  const dialog = page.locator(".result-value-dialog");
  const content = dialog.locator(".result-value-reading");
  await cell(0).dblclick();
  await expect(dialog.getByRole("tab")).toHaveText(["文本", "老年模式"]);
  await expect(dialog.locator(".result-value-content")).toHaveText(value);
  await dialog.getByRole("tab", { name: "文本", exact: true }).focus();
  await page.keyboard.press("ArrowRight");
  await expect(dialog.getByRole("tab", { name: "老年模式", exact: true })).toHaveAttribute("aria-selected", "true");
  await expect(content).toBeVisible();

  const groups = content.locator(".result-value-reading-group");
  const first = (await groups.nth(0).boundingBox())!;
  const third = (await groups.nth(2).boundingBox())!;
  await page.mouse.move(first.x + 1, first.y + first.height / 2);
  await page.mouse.down();
  await page.mouse.move(third.x + third.width - 1, third.y + third.height / 2, { steps: 12 });
  await page.mouse.up();
  await expect.poll(() => page.evaluate(() => window.getSelection()?.toString())).toBe("ABC123456789XY");
  await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe("ABC123456789XY");

  await content.evaluate(element => {
    const range = document.createRange(); range.selectNodeContents(element);
    const selection = window.getSelection()!; selection.removeAllRanges(); selection.addRange(range);
  });
  await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(value);
  const increase = dialog.getByRole("button", { name: "放大字号", exact: true });
  await increase.focus();
  await page.keyboard.press("Enter");
  await expect(content).toHaveCSS("font-size", "32px");
  await dialog.getByRole("tab", { name: "文本", exact: true }).click();
  await dialog.getByRole("tab", { name: "老年模式", exact: true }).click();
  await expect(content).toHaveCSS("font-size", "32px");
  await page.keyboard.press("Escape");
  await expect(dialog).toBeHidden();
  await cell(0).dblclick();
  await expect(dialog.getByRole("tab", { name: "文本", exact: true })).toHaveAttribute("aria-selected", "true");
  await dialog.getByRole("tab", { name: "老年模式", exact: true }).click();
  await expect(content).toHaveCSS("font-size", "30px");
  await page.keyboard.press("Escape");

  await cell(0).click();
  await page.getByRole("button", { name: "单个记录查看", exact: true }).click();
  await page.locator('.record-view--detail .result-cell[data-grid-row="1"][data-grid-column="1"]').dblclick();
  await dialog.getByRole("tab", { name: "老年模式", exact: true }).click();
  expect(await content.textContent()).toBe(value);
  await page.keyboard.press("Escape");
  await page.getByRole("button", { name: "返回结果表格", exact: true }).click();
  await cell(1).dblclick();
  await expect(dialog.getByRole("tab")).toHaveText(["文本", "老年模式", "JSON"]);
  await page.setViewportSize({ width: 320, height: 700 });
  const jsonTab = await dialog.getByRole("tab", { name: "JSON", exact: true }).boundingBox();
  const closeButton = await dialog.locator(".el-dialog__headerbtn").boundingBox();
  expect(jsonTab!.x + jsonTab!.width).toBeLessThanOrEqual(closeButton!.x);
  await dialog.getByRole("tab", { name: "JSON", exact: true }).click();
  await expect(dialog.locator(".result-value-json")).toHaveText('{\n  "id": "ABC123456789XY"\n}');
  await page.keyboard.press("Escape");
  await page.setViewportSize({ width: 1440, height: 900 });
  await cell(2).dblclick();
  await dialog.getByRole("tab", { name: "老年模式", exact: true }).click();
  await expect(content).toBeEmpty();
  await page.keyboard.press("Escape");
  await cell(3).dblclick();
  await expect(dialog.getByRole("tab")).toHaveCount(0);
  await expect(dialog.locator(".result-value-content")).toHaveText("NULL");
});

for (const theme of ["light", "dark"] as const) {
  test(`large text reading wraps intact groups at maximum font size in narrow ${theme} windows`, async ({ page }, testInfo) => {
    test.setTimeout(60_000);
    const value = "ABC123456789XY中文，abcdefghi  123456789012\n第二行🙂\tA1B2C3D4\n".repeat(30);
    await seedValuePreviews(page, [value]);
    if (theme === "dark") await page.getByRole("button", { name: "切换界面主题", exact: true }).click();
    await expect(page.locator("html")).toHaveAttribute("data-theme", theme);
    await page.locator('.record-view--grid .result-cell[data-grid-row="0"][data-grid-column="1"]').dblclick();
    const dialog = page.locator(".result-value-dialog");
    await dialog.getByRole("tab", { name: "老年模式", exact: true }).click();
    const content = dialog.locator(".result-value-reading");
    const increase = dialog.getByRole("button", { name: "放大字号", exact: true });
    for (let index = 0; index < 3; index++) await increase.click();
    await expect(increase).toBeDisabled();
    await page.setViewportSize({ width: 480, height: 700 });
    const headerGeometry = await dialog.evaluate(element => {
      const header = element.querySelector(".el-dialog__header")!.getBoundingClientRect();
      const tabs = element.querySelector(".result-value-tabs .el-tabs__header")!.getBoundingClientRect();
      const close = element.querySelector(".el-dialog__headerbtn")!.getBoundingClientRect();
      const tools = element.querySelector(".result-value-reading-tools")!.getBoundingClientRect();
      return { headerTop: header.top, headerBottom: header.bottom, tabsTop: tabs.top, tabsBottom: tabs.bottom,
        tabsRight: tabs.right, closeTop: close.top, closeBottom: close.bottom, closeLeft: close.left, toolsTop: tools.top };
    });
    expect(Math.abs(headerGeometry.tabsTop - headerGeometry.headerTop)).toBeLessThanOrEqual(1);
    expect(Math.abs(headerGeometry.tabsBottom - headerGeometry.headerBottom)).toBeLessThanOrEqual(1);
    expect(Math.abs(headerGeometry.closeTop - headerGeometry.tabsTop)).toBeLessThanOrEqual(1);
    expect(headerGeometry.tabsRight).toBeLessThanOrEqual(headerGeometry.closeLeft);
    expect(headerGeometry.toolsTop).toBeGreaterThanOrEqual(headerGeometry.headerBottom);
    const geometry = await content.evaluate(element => {
      const style = getComputedStyle(element);
      const groups = Array.from(element.querySelectorAll(".result-value-reading-group"));
      const bounds = element.getBoundingClientRect();
      return {
        fontSize: style.fontSize, lineHeight: style.lineHeight, letterSpacing: style.letterSpacing,
        color: style.color, expectedColor: style.getPropertyValue("--db-text").trim(),
        scrollWidth: element.scrollWidth, width: element.clientWidth, height: element.clientHeight,
        scrollHeight: element.scrollHeight, top: bounds.top, bottom: bounds.bottom,
        groupLines: groups.slice(0, 3).map(group => group.getBoundingClientRect().top),
        intact: groups.every(group => group.getClientRects().length === 1),
        groupGap: getComputedStyle(groups[1]).marginInlineStart
      };
    });
    expect(geometry).toMatchObject({ fontSize: "36px", lineHeight: "64.8px", letterSpacing: "4.32px", groupGap: "27px", intact: true });
    expect(geometry.scrollWidth).toBeLessThanOrEqual(geometry.width);
    expect(geometry.scrollHeight).toBeGreaterThan(geometry.height);
    expect(geometry.bottom).toBeLessThanOrEqual(700);
    expect(geometry.groupLines[1]).toBeGreaterThan(geometry.groupLines[0]);
    expect(await content.textContent()).toBe(value);
    await expect(content).toHaveCSS("color", theme === "light" ? "rgb(29, 29, 31)" : "rgb(245, 245, 247)");
    await dialog.screenshot({ path: testInfo.outputPath(`large-text-reading-${theme}.png`) });
    await content.evaluate(element => { element.scrollTop = element.scrollHeight; });
    expect(await content.evaluate(element => element.scrollTop)).toBeGreaterThan(0);
  });
}

test("senior mode uses the configured default while keeping window changes temporary", async ({ page }) => {
  test.setTimeout(60_000);
  await seedValuePreviews(page, ["ABC123456789"]);
  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  const settings = page.locator(".settings-drawer");
  await expect(settings.locator(".compact-setting-row")).toHaveCount(30);
  const row = settings.locator(".result-settings .compact-setting-row").filter({ hasText: "老年模式默认字号" });
  const fontSize = row.locator("input");
  await expect(fontSize).toHaveValue("30");
  await expect(row).toContainText("px");
  await fontSize.fill("31");
  await fontSize.blur();
  await expect(fontSize).toHaveValue("32");
  await fontSize.fill("28");
  await fontSize.blur();
  await expect.poll(() => page.evaluate(async () => {
    const path = "/src/stores/settings.ts";
    return (await import(path)).useSettingsStore().seniorModeFontSize;
  })).toBe(28);
  const saved = await page.evaluate(async () => {
    const path = "/src/bridge/mock.ts";
    const { developmentMockRequest } = await import(path);
    const bootstrap = await developmentMockRequest("app.bootstrap", {}, () => {});
    return bootstrap.settings["result.seniorModeFontSize"];
  });
  expect(saved).toBe("28");
  await settings.getByRole("button", { name: "Close this dialog", exact: true }).click();
  const cell = page.locator('.record-view--grid .result-cell[data-grid-row="0"][data-grid-column="1"]');
  const dialog = page.locator(".result-value-dialog");
  await cell.dblclick();
  await dialog.getByRole("tab", { name: "老年模式", exact: true }).click();
  await expect(dialog.locator(".result-value-reading")).toHaveCSS("font-size", "28px");
  await dialog.getByRole("button", { name: "放大字号", exact: true }).click();
  await expect(dialog.locator(".result-value-reading")).toHaveCSS("font-size", "30px");
  await page.keyboard.press("Escape");
  await cell.dblclick();
  await dialog.getByRole("tab", { name: "老年模式", exact: true }).click();
  await expect(dialog.locator(".result-value-reading")).toHaveCSS("font-size", "28px");
});

async function setSnapshotSwitch(dialog: Locator, name: string, checked: boolean): Promise<void> {
  const input = dialog.getByRole("switch", { name, exact: true });
  if (await input.isChecked() !== checked) await input.locator("..").click();
  await expect(input).toBeChecked({ checked });
}

async function openSnapshotFromExportMenu(page: Page): Promise<void> {
  const menu = page.locator(".result-data-context-menu");
  await expect(menu).toBeVisible();
  await expect(menu.locator(":scope > .el-menu > .el-menu-item").filter({ hasText: /截图/ })).toHaveCount(0);
  await menu.locator(".el-sub-menu__title").filter({ hasText: "导出为" }).hover();
  const screenshot = page.getByRole("menuitem", { name: "截图", exact: true });
  const submenu = page.locator(".result-data-context-submenu:visible").filter({ has: screenshot });
  await expect(submenu.getByRole("menuitem")).toHaveText(["CSV", "Excel", "SQL 文件", "截图"]);
  await screenshot.click();
}

test("grid snapshot exports the complete wide selection as PNG in dark theme", async ({ page }, testInfo) => {
  test.setTimeout(90_000);
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await replaceSql(page, "select * from wide_result");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await page.evaluate(async () => {
    const path = "/src/stores/query.ts";
    const store = (await import(path)).useQueryStore();
    const execution = Object.values(store.executions).find((value: any) => value.results.length) as any;
    store.updateCells(execution.editorId, 0, [
      { rowIndex: 0, columnIndex: 1, value: "中文长文本".repeat(20) },
      { rowIndex: 0, columnIndex: 2, value: null },
      { rowIndex: 0, columnIndex: 3, value: "" },
      { rowIndex: 0, columnIndex: 4, value: '<img src=x onerror="alert(1)">\n换行文本' },
      { rowIndex: 41, columnIndex: 29, value: "末行末列✓" }
    ]);
  });
  const grid = page.locator(".result-virtual-grid");
  await grid.locator('[role="rowheader"][data-grid-source="0"]').click();
  const viewport = grid.locator(".result-virtual-grid__viewport");
  await viewport.evaluate(element => { element.scrollTop = 38 * 32; });
  const lastRow = grid.locator('[role="rowheader"][data-grid-source="41"]');
  await expect(lastRow).toBeVisible();
  await lastRow.click({ modifiers: ["Shift"] });
  await expect(page.locator(".execution-status")).toHaveText("已选中 42 行");
  const scrollBefore = await viewport.evaluate(element => ({ left: element.scrollLeft, top: element.scrollTop }));
  await lastRow.click({ button: "right" });
  await openSnapshotFromExportMenu(page);
  const dialog = page.getByRole("dialog", { name: "网格截图", exact: true });
  await expect(dialog).toBeVisible();
  await expect(dialog.locator(".result-snapshot-counts")).toHaveText("42 行30 列1260 个单元格");
  await expect(dialog.locator(".snapshot-null")).toHaveText("NULL");
  await expect(dialog.locator("table img")).toHaveCount(0);
  await expect(dialog.locator("tbody tr").last().locator("td").last()).toHaveText("末行末列✓");
  await dialog.getByRole("button", { name: "深色", exact: true }).click();
  await setSnapshotSwitch(dialog, "单元格自动换行", true);
  await setSnapshotSwitch(dialog, "字段类型", true);
  await setSnapshotSwitch(dialog, "字段描述", true);
  const geometry = await dialog.locator(".result-snapshot-export").evaluate(element => {
    const rect = element.getBoundingClientRect();
    const cell = element.querySelector("tbody tr:last-child td:last-child")!.getBoundingClientRect();
    const preview = element.parentElement!;
    return { width: rect.width, height: rect.height, point: { x: cell.left - rect.left + 3, y: cell.top - rect.top + 3 },
      overflowsX: element.scrollWidth > preview.clientWidth, overflowsY: element.scrollHeight > preview.clientHeight };
  });
  expect(geometry.overflowsX).toBe(true);
  expect(geometry.overflowsY).toBe(true);
  await testInfo.attach("grid-snapshot-dialog-dark", {
    body: await dialog.screenshot({ path: testInfo.outputPath("grid-snapshot-dialog-dark.png") }), contentType: "image/png"
  });
  const downloadPromise = page.waitForEvent("download");
  await dialog.getByRole("button", { name: "保存 PNG", exact: true }).click();
  const download = await downloadPromise;
  await download.saveAs(testInfo.outputPath("grid-snapshot-complete.png"));
  expect(download.suggestedFilename()).toMatch(/^demo\.sample-\d+\.png$/);
  const png = await readFile((await download.path())!);
  expect(png.subarray(0, 8).toString("hex")).toBe("89504e470d0a1a0a");
  const width = png.readUInt32BE(16); const height = png.readUInt32BE(20);
  const scale = Math.min(2, Math.max(1, await page.evaluate(() => devicePixelRatio)),
    16_384 / geometry.width, 16_384 / geometry.height, Math.sqrt(64 * 1024 * 1024 / (geometry.width * geometry.height)));
  expect(width).toBeCloseTo(Math.floor(geometry.width * scale), -1);
  expect(height).toBeCloseTo(Math.floor(geometry.height * scale), -1);
  const pixel = await page.evaluate(async ({ url, x, y }) => {
    const image = new Image(); image.src = url; await image.decode();
    const canvas = document.createElement("canvas"); canvas.width = 1; canvas.height = 1;
    const ctx = canvas.getContext("2d")!;
    ctx.drawImage(image, x, y, 1, 1, 0, 0, 1, 1);
    return [...ctx.getImageData(0, 0, 1, 1).data];
  }, { url: `data:image/png;base64,${png.toString("base64")}`, x: geometry.point.x * scale, y: geometry.point.y * scale });
  expect(pixel).toEqual([40, 40, 43, 255]);
  await testInfo.attach("grid-snapshot-complete.png", { body: png, contentType: "image/png" });
  await dialog.getByRole("button", { name: "关闭", exact: true }).click();
  await expect(dialog).toBeHidden();
  expect(await viewport.evaluate(element => ({ left: element.scrollLeft, top: element.scrollTop }))).toEqual(scrollBefore);
  await expect(page.locator(".execution-status")).toHaveText("已选中 42 行");
});

test("grid snapshot handles sparse cells, transpose, reset and clipboard success or refusal", async ({ page }, testInfo) => {
  test.setTimeout(60_000);
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  const grid = page.locator(".result-virtual-grid");
  const cell = (row: number, column: number) => grid.locator(`.result-cell[data-grid-row="${row}"][data-grid-column="${column}"]`);
  await cell(0, 0).click();
  await cell(2, 1).click({ modifiers: ["ControlOrMeta"] });
  await cell(2, 1).click({ button: "right" });
  await openSnapshotFromExportMenu(page);
  const dialog = page.getByRole("dialog", { name: "网格截图", exact: true });
  await expect(dialog.locator(".result-snapshot-counts")).toHaveText("3 行2 列2 个单元格");
  await expect(dialog.locator("tbody tr").nth(0).locator("td").last()).toHaveText("");
  await expect(dialog.locator("tbody tr").nth(1).locator("td").nth(1)).toHaveText("");
  await setSnapshotSwitch(dialog, "转置", true);
  await setSnapshotSwitch(dialog, "紧凑单元格", true);
  await expect(dialog.locator("thead th")).toHaveText(["#", "字段名", "#1", "#2", "#3"]);
  await setSnapshotSwitch(dialog, "字段类型", true);
  await expect(dialog.locator(".snapshot-meta")).toHaveCount(2);
  await setSnapshotSwitch(dialog, "字段名", false);
  await expect(dialog.getByRole("switch", { name: "字段类型", exact: true })).toBeDisabled();
  await dialog.getByRole("button", { name: "重置", exact: true }).click();
  await expect(dialog.getByRole("switch", { name: "转置", exact: true })).not.toBeChecked();
  await dialog.getByRole("textbox", { name: "截图标题", exact: true }).fill("");
  await setSnapshotSwitch(dialog, "窗口按钮", false);
  await expect(dialog.locator(".result-snapshot-bar")).toHaveCount(0);
  await dialog.getByRole("button", { name: "重置", exact: true }).click();
  await setSnapshotSwitch(dialog, "转置", true);
  await testInfo.attach("grid-snapshot-dialog-light", {
    body: await dialog.screenshot({ path: testInfo.outputPath("grid-snapshot-dialog-light.png") }), contentType: "image/png"
  });
  await page.evaluate(() => {
    Object.defineProperty(navigator.clipboard, "write", { configurable: true, value: async (items: ClipboardItem[]) => {
      const blob = await items[0].getType("image/png");
      const bitmap = await createImageBitmap(blob);
      (window as any).__snapshotClipboard = { type: blob.type, size: blob.size, width: bitmap.width, height: bitmap.height };
      bitmap.close();
    } });
  });
  await dialog.getByRole("button", { name: "复制到剪贴板", exact: true }).click();
  await expect(dialog.getByRole("button", { name: "已复制", exact: true })).toBeVisible();
  expect(await page.evaluate(() => (window as any).__snapshotClipboard)).toMatchObject({ type: "image/png", size: expect.any(Number) });
  await page.evaluate(() => {
    Object.defineProperty(navigator.clipboard, "write", { configurable: true, value: () => Promise.reject(new DOMException("denied", "NotAllowedError")) });
  });
  await dialog.getByRole("button", { name: "已复制", exact: true }).click();
  await expect(page.getByText("复制图片失败或权限被拒绝，请重试或使用“保存 PNG”", { exact: true })).toBeVisible();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "关闭", exact: true }).click();
  await expect(dialog).toBeHidden();
  await cell(2, 1).click({ button: "right" });
  await openSnapshotFromExportMenu(page);
  await expect(dialog.getByRole("textbox", { name: "截图标题", exact: true })).toHaveValue("demo.sample");
  await expect(dialog.getByRole("switch", { name: "转置", exact: true })).not.toBeChecked();
  await dialog.getByRole("button", { name: "关闭", exact: true }).click();
  await expect(dialog).toBeHidden();
  await page.setViewportSize({ width: 600, height: 700 });
  await cell(0, 0).click({ button: "right" });
  await openSnapshotFromExportMenu(page);
  await expect(dialog.getByRole("button", { name: "保存 PNG", exact: true })).toBeInViewport();
});

test("applies pending result edits into the transaction before executing more SQL", async ({ page }) => {
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await stageForUpdateDraft(page, "Apply before next query");
  await replaceSql(page, "select 1");

  await page.getByRole("button", { name: "执行", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "未应用的数据修改", exact: true });
  await expect(dialog).toContainText("似乎还有数据修改后没有应用，请先确认");
  await expect(dialog).toContainText("不会提交事务");
  await dialog.getByRole("button", { name: "应用", exact: true }).click();

  await expect(dialog).toBeHidden();
  await expect(page.locator(".result-cell-pending, .result-cell-posted")).toHaveCount(0);
  await expect(page.getByRole("button", { name: "提交事务", exact: true })).toBeEnabled();
  await expect(page.getByRole("button", { name: "回滚事务", exact: true })).toBeEnabled();
});

test("ignores pending result edits and executes more SQL without applying them", async ({ page }) => {
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await stageForUpdateDraft(page, "Ignore before next query");
  await replaceSql(page, "select 1");

  await page.getByRole("button", { name: "执行", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "未应用的数据修改", exact: true });
  await dialog.getByRole("button", { name: "忽略", exact: true }).click();

  await expect(dialog).toBeHidden();
  await expect(page.getByText("Ignore before next query", { exact: true })).toBeHidden();
  await expect(page.locator(".result-cell-pending, .result-cell-posted")).toHaveCount(0);
  await expect(page.getByRole("button", { name: "提交事务", exact: true })).toBeEnabled();
});

test("cancels SQL execution while preserving pending result edits", async ({ page }) => {
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await stageForUpdateDraft(page, "Keep pending result");
  await replaceSql(page, "select 1");

  await page.getByRole("button", { name: "执行", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "未应用的数据修改", exact: true });
  await dialog.getByRole("button", { name: "取消", exact: true }).click();

  await expect(dialog).toBeHidden();
  await expect(page.locator(".result-cell-pending").filter({ hasText: "Keep pending result" })).toBeVisible();
  await expect(page.getByRole("button", { name: "应用更改", exact: true })).toBeEnabled();
});

test("filters duplicate column names by the SQL alias at the cursor", async ({ page }) => {
  await connectMock(page);
  await expectCompletionUpdated(page);
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.type("select * from sales_order a join sales_order_item b on a.order_id=b.order_id where a.order");
  await page.keyboard.press("Control+Space");

  const widget = page.locator(".suggest-widget.visible");
  await expect(widget).toBeVisible();
  const orderId = widget.locator(".monaco-list-row").filter({ hasText: "order_id" });
  await expect(orderId).toHaveCount(1);
  await expect(widget.locator(".monaco-list-row").filter({ hasText: "sales_order_item" })).toHaveCount(0);
});

test("transforms and comments only the selected SQL with Monaco undo support", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  const uppercase = page.getByRole("button", { name: "转换大写", exact: true });
  const lowercase = page.getByRole("button", { name: "转换小写", exact: true });
  const toInClause = page.getByRole("button", { name: "转换为in语句", exact: true });
  const lineComment = page.getByRole("button", { name: "单行注释", exact: true });
  const blockComment = page.getByRole("button", { name: "全部注释", exact: true });
  const localActions = [uppercase, lowercase, toInClause, lineComment, blockComment];
  for (const action of localActions) await expect(action).toBeDisabled();

  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click();
  await page.keyboard.press("ControlOrMeta+A");
  const originalSql = "select 'MiXeD' -- Note\n\nfrom Orders";
  await page.keyboard.insertText(originalSql);
  for (const action of localActions) await expect(action).toBeDisabled();

  await page.keyboard.press("ControlOrMeta+A");
  for (const action of localActions) await expect(action).toBeEnabled();

  const expectEditorText = async (text: string) => {
    await page.keyboard.press("ControlOrMeta+A");
    await page.keyboard.press("ControlOrMeta+C");
    await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(text);
  };

  await uppercase.click();
  const uppercaseSql = "SELECT 'MIXED' -- NOTE\n\nFROM ORDERS";
  await expectEditorText(uppercaseSql);
  await uppercase.click();
  await expectEditorText(uppercaseSql);
  await page.keyboard.press("ControlOrMeta+Z");
  await expectEditorText(originalSql);

  await uppercase.click();
  await expectEditorText(uppercaseSql);
  await lowercase.click();
  const plainSql = "select 'mixed' -- note\n\nfrom orders";
  await expectEditorText(plainSql);

  await lineComment.click();
  await expectEditorText("-- select 'mixed' -- note\n\n-- from orders");
  await lineComment.click();
  await expectEditorText(plainSql);

  await blockComment.click();
  await expectEditorText(`/* ${plainSql} */`);
  await blockComment.click();
  await expectEditorText(plainSql);

  await blockComment.click();
  await expectEditorText(`/* ${plainSql} */`);
  await page.keyboard.press("ControlOrMeta+Z");
  await expectEditorText(plainSql);

  await page.keyboard.press("ArrowRight");
  for (const action of localActions) await expect(action).toBeDisabled();
});

test("converts selected lines to an IN clause without a connection and supports undo and redo", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  const convert = page.getByRole("button", { name: "转换为in语句", exact: true });
  await expect(convert).toBeDisabled();
  await expect(page.getByRole("button", { name: "执行", exact: true })).toBeDisabled();

  const prefix = "select * from orders where code ";
  const values = " A \n\nO'Reilly\n001\nA,B\nA";
  const suffix = "\n-- keep this SQL";
  const original = prefix + values + suffix;
  const clause = "IN ('A', 'O''Reilly', '001', 'A,B', 'A')";
  await replaceSql(page, original);
  await expect(convert).toBeDisabled();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.press("ArrowLeft");
  for (let index = 0; index < prefix.length; index++) await page.keyboard.press("ArrowRight");
  for (let index = 0; index < values.length; index++) await page.keyboard.press("Shift+ArrowRight");
  await expect(convert).toBeEnabled();
  await convert.click();

  const expectCopiedText = async (text: string) => {
    await page.keyboard.press("ControlOrMeta+C");
    await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(text);
  };
  // The replacement remains selected and the surrounding SQL is untouched.
  await expectCopiedText(clause);
  await page.keyboard.press("ControlOrMeta+A");
  await expectCopiedText(prefix + clause + suffix);
  await page.keyboard.press("ControlOrMeta+Z");
  await page.keyboard.press("ControlOrMeta+A");
  await expectCopiedText(original);
  await page.keyboard.press("ControlOrMeta+Shift+Z");
  await page.keyboard.press("ControlOrMeta+A");
  await expectCopiedText(prefix + clause + suffix);
  await page.keyboard.press("ArrowRight");
  await expect(convert).toBeDisabled();

  await replaceSql(page, "  \n\t\n ");
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.press("ControlOrMeta+C");
  const whitespace = await page.evaluate(() => navigator.clipboard.readText());
  await convert.click();
  await expectCopiedText(whitespace);
});

test("uses a static spectrum edge when reduced motion is enabled", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await connectMock(page);
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  const motion = await page.locator(".connection-pill-wrap").evaluate((element) => {
    const style = getComputedStyle(element.querySelector(".connection-spectrum__gradient")!);
    const inner = getComputedStyle(element.querySelector(".connection-spectrum__inner")!, "::before");
    return { animationName: style.animationName, background: style.backgroundImage,
      innerAnimationName: inner.animationName, innerBackground: inner.backgroundImage };
  });
  expect(motion.animationName).toBe("none");
  expect(motion.background).toContain("linear-gradient");
  expect(motion.innerAnimationName).toBe("none");
  expect(motion.innerBackground).toContain("linear-gradient");
});

test.describe("connection spectrum on a high density display", () => {
  test.use({ deviceScaleFactor: 2 });
  test("keeps the edge clean in a narrow window", async ({ page }) => {
    await connectMock(page);
    await page.getByRole("button", { name: "执行", exact: true }).click();
    await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
    await page.setViewportSize({ width: 700, height: 850 });
    await expect(page.locator(".connection-pill-wrap")).toHaveScreenshot("connection-spectrum-retina-light-700.png");
    await page.getByRole("button", { name: "切换界面主题" }).click();
    await expect(page.locator(".connection-pill-wrap")).toHaveScreenshot("connection-spectrum-retina-dark-700.png");
    await page.locator(".connection-pill input").click();
    const menu = page.locator(".el-cascader__dropdown:visible");
    await expect(menu.getByText("本地开发库", { exact: true })).toBeVisible();
    const bounds = await menu.boundingBox();
    expect(bounds!.x).toBeGreaterThanOrEqual(0);
    expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(700);
    await page.keyboard.press("Escape");
    await expect(page.locator(".connection-spectrum__gradient")).toHaveCSS("animation-play-state", "paused");
  });
});

test("selects result headers, reorders columns and resizes with the header handle", async ({ page }) => {
  await connectMock(page);
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  const id = page.getByRole("button", { name: "列 id", exact: true });
  const name = page.getByRole("button", { name: "列 name", exact: true });
  await id.click();
  await name.click({ modifiers: ["ControlOrMeta"] });
  await expect(id).toHaveAttribute("aria-selected", "true");
  await expect(name).toHaveAttribute("aria-selected", "true");
  await expect(page.getByText("2列", { exact: true })).toBeVisible();

  await name.click();
  const idBounds = await id.boundingBox();
  if (!idBounds) throw new Error("Drop target is not measurable");
  const dataTransfer = await page.evaluateHandle(() => new DataTransfer());
  await name.dispatchEvent("dragstart", { dataTransfer });
  await id.dispatchEvent("dragover", { dataTransfer, clientX: idBounds.x + 2 });
  await id.dispatchEvent("drop", { dataTransfer, clientX: idBounds.x + 2 });
  const headers = page.locator(".result-column-title");
  await expect(headers.first()).toHaveText("name");

  const handle = page.getByRole("separator", { name: "调整 name 列宽", exact: true });
  const before = await name.boundingBox();
  const bounds = await handle.boundingBox();
  if (!before || !bounds) throw new Error("Column header is not measurable");
  await page.mouse.move(bounds.x + 1, bounds.y + bounds.height / 2);
  await page.mouse.down();
  await page.mouse.move(bounds.x + 81, bounds.y + bounds.height / 2);
  await page.mouse.up();
  const after = await name.boundingBox();
  expect(after?.width ?? 0).toBeGreaterThan(before.width + 60);
  await handle.dblclick();
  const fitted = await name.boundingBox();
  expect(fitted?.width ?? 0).toBeGreaterThan(72);
  expect(fitted?.width ?? 1000).toBeLessThanOrEqual(600);
});

test("scrolls a stationary column drag to either edge and drops at the indicated position", async ({ page }) => {
  await connectMock(page);
  await replaceSql(page, "select wide_result");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  const headers = page.locator(".result-column-header");
  const viewport = page.locator(".result-virtual-grid__viewport");
  const visible = page.locator(".result-virtual-grid__header-viewport");
  await headers.first().click();
  await headers.nth(1).click({ modifiers: ["ControlOrMeta"] });
  const names = await headers.locator(".result-column-title").allTextContents();
  const bounds = (await visible.boundingBox())!;
  const y = bounds.y + bounds.height / 2;
  const start = async () => {
    const source = (await headers.first().boundingBox())!;
    await page.mouse.move(source.x + 12, y);
    await page.mouse.down();
    await page.mouse.move(source.x + 26, y, { steps: 4 });
    await page.mouse.move(bounds.x + bounds.width - 6, y, { steps: 4 });
  };
  const offset = () => viewport.evaluate(el => el.scrollLeft);
  await start();
  await expect.poll(offset).toBeGreaterThan(bounds.width);
  await page.mouse.move(bounds.x - 10, y);
  await expect.poll(offset).toBe(0);
  await page.keyboard.press("Escape");
  await page.mouse.up();
  await expect(headers.first().locator(".result-column-title")).toHaveText(names[0]);

  await start();
  await expect.poll(offset).toBeGreaterThan(bounds.width);
  await page.mouse.move(bounds.x + bounds.width / 2, y);
  await page.mouse.move(bounds.x + bounds.width / 2 + 1, y);
  const marker = page.locator(".result-column-header:is(.drop-before,.drop-after)");
  const target = await marker.locator(".result-column-title").innerText();
  const before = await marker.evaluate(el => el.classList.contains("drop-before"));
  await page.mouse.up();
  const reordered = await headers.locator(".result-column-title").allTextContents();
  const position = reordered.indexOf(target) + (before ? -2 : 1);
  expect(reordered.slice(position, position + 2)).toEqual(names.slice(0, 2));
});

test("edits INSERT values by field comments across both views and applies one undoable SQL edit", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  await connectMock(page);
  const sql = "SELECT 10;\nINSERT INTO product(id,name) VALUES (1,'张三'),(2,'李四');\nSELECT 20;";
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click(); await page.keyboard.press("ControlOrMeta+A"); await page.keyboard.insertText(sql);
  await editor.getByText("INSERT", { exact: true }).click({ modifiers: ["Control"] });
  const panel = page.getByRole("region", { name: "INSERT 按字段编辑" });
  await expect(panel).toBeVisible();
  const search = panel.getByRole("textbox", { name: "搜索字段名或字段注释" });
  await expect(search).toBeFocused();
  await search.fill("名称");
  await expect(panel.getByRole("cell", { name: "name", exact: true })).toBeVisible();
  await panel.getByRole("cell", { name: "'张三'", exact: true }).dblclick();
  const input = panel.getByRole("textbox", { name: "编辑结果值" });
  await input.fill("'王五'"); await input.press("Enter");
  await expect(panel).not.toHaveClass(/pinned/);
  await panel.getByRole("button", { name: "钉住窗口", exact: true }).click();
  await expect(panel).toHaveClass(/pinned/);
  await panel.getByRole("button", { name: "网格", exact: true }).click();
  await search.fill("主键");
  await panel.locator('[data-grid-row="1"][data-grid-column="0"]').dblclick();
  await input.fill("200"); await input.press("Enter");
  await panel.getByRole("button", { name: "单行", exact: true }).click();
  await expect(panel.locator(".insert-footer")).toContainText("第 2/2 条");
  await expect(panel.getByRole("cell", { name: "200", exact: true })).toBeVisible();
  await search.fill("not found");
  await expect(panel.getByText("没有匹配的字段")).toBeVisible();
  await panel.getByRole("button", { name: "应用到 SQL" }).click();
  await expect(panel.getByRole("status").filter({ hasText: "0 处修改" })).toBeVisible();
  await editor.click({ position: { x: 8, y: 8 } }); await page.keyboard.press("ControlOrMeta+A"); await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(sql.replace("'张三'", "'王五'").replace("(2,'李四')", "(200,'李四')"));
  await page.keyboard.press("ControlOrMeta+Z");
  await expect(panel.getByText("来源 SQL 已变化", { exact: false })).toBeVisible();
  await page.keyboard.press("ControlOrMeta+A"); await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(sql);
  await page.keyboard.press("ControlOrMeta+Shift+Z");
  await expect(editor).toContainText("王五");
});

for (const appearance of ["light", "dark"] as const) {
  test(`INSERT panel fits a narrow ${appearance} window and supports implicit columns`, async ({ page }) => {
    await connectMock(page);
    if (await page.locator("html").getAttribute("data-theme") !== appearance) {
      await page.getByRole("button", { name: "切换界面主题", exact: true }).click();
    }
    const editor = page.locator(".monaco-editor .view-lines");
    await editor.click(); await page.keyboard.press("ControlOrMeta+A");
    await page.keyboard.insertText("INSERT INTO product VALUES (1,'张三'),(2,'李四')");
    await editor.getByText("INTO", { exact: true }).click({ modifiers: ["ControlOrMeta"] });
    const panel = page.getByRole("region", { name: "INSERT 按字段编辑" });
    await expect(panel.getByRole("cell", { name: "名称", exact: true })).toBeVisible();
    await page.setViewportSize({ width: 700, height: 700 });
    const bounds = await panel.boundingBox();
    expect(bounds!.x).toBeGreaterThanOrEqual(0); expect(bounds!.y).toBeGreaterThanOrEqual(0);
    expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(700);
    expect(bounds!.y + bounds!.height).toBeLessThanOrEqual(700);
    await expect.poll(async () => {
      const frame = await panel.boundingBox(), footer = await panel.locator(".insert-footer").boundingBox();
      return !!frame && !!footer && footer.y + footer.height <= frame.y + frame.height;
    }).toBe(true);
    await panel.screenshot({ path: `test-results/insert-panel-${appearance}-narrow.png` });
    await panel.getByRole("button", { name: "网格", exact: true }).click();
    await expect(panel.getByRole("columnheader", { name: /name/ })).toBeVisible();
    await panel.screenshot({ path: `test-results/insert-grid-${appearance}-narrow.png` });
  });
}

test("unpinned INSERT drafts stay safe outside and close after a successful apply", async ({ page }) => {
  await connectMock(page);
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click(); await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText("INSERT INTO product(id,name) VALUES(1,'张三')");
  await editor.getByText("INSERT", { exact: true }).click({ modifiers: ["Control"] });
  const panel = page.getByRole("region", { name: "INSERT 按字段编辑" });
  await panel.getByRole("cell", { name: "1", exact: true }).last().dblclick();
  const input = panel.getByRole("textbox", { name: "编辑结果值" });
  await input.fill("42"); await input.press("Enter");
  await expect(panel).not.toHaveClass(/pinned/);
  await editor.click({ position: { x: 8, y: 8 } });
  await expect(panel).toBeVisible();
  await panel.getByRole("button", { name: "钉住窗口", exact: true }).click();
  await panel.getByRole("button", { name: "取消钉住", exact: true }).click();
  await expect(panel).not.toHaveClass(/pinned/);
  await panel.getByRole("button", { name: "应用到 SQL", exact: true }).click();
  await expect(panel).toBeHidden();
  await expect(editor).toContainText("42");
  await editor.click({ position: { x: 8, y: 8 } }); await page.keyboard.press("ControlOrMeta+Z");
  await expect(editor).toContainText("VALUES(1,");
});

for (const appearance of ["light", "dark"] as const) {
  test(`INSERT toolbar and real grid keep compact aligned ${appearance} cells with long values`, async ({ page }) => {
    await connectMock(page);
    if (await page.locator("html").getAttribute("data-theme") !== appearance) {
      await page.getByRole("button", { name: "切换界面主题", exact: true }).click();
    }
    const longValue = `'中文显示名称${"超级长".repeat(16)}'`;
    const longComment = `中文显示名称${"超长字段注释".repeat(12)}`;
    const editor = page.locator(".monaco-editor .view-lines");
    await editor.click(); await page.keyboard.press("ControlOrMeta+A");
    await page.keyboard.insertText(`INSERT INTO insert_ui (id,name,status,amount,created_at,payload,note)\nVALUES (1,${longValue},'C',2.34,NOW(),'{"row":1}',NULL),\n(2,'第二条记录','D',3.45,NOW(),'{"row":2}','备注');`);
    await editor.getByText("INSERT", { exact: true }).click({ modifiers: ["Control"] });
    const panel = page.getByRole("region", { name: "INSERT 按字段编辑" });
    await expect(panel.getByRole("cell", { name: longComment, exact: true })).toBeVisible();
    const search = panel.getByRole("textbox", { name: "搜索字段名或字段注释" });
    const searchBox = await panel.locator(".insert-search-field").boundingBox();
    expect(searchBox!.width).toBeLessThanOrEqual(240);
    await expect(panel.locator(".insert-match-count")).toHaveCount(0);
    await expect(panel.getByRole("spinbutton")).toHaveCount(0);
    await expect(panel.getByRole("button", { name: "单行", exact: true })).toHaveText("");
    await expect(panel.getByRole("button", { name: "网格", exact: true })).toHaveText("");
    const longCell = panel.getByRole("cell", { name: longValue, exact: true });
    await expect(longCell).toHaveCSS("white-space", "nowrap");
    await expect(longCell).toHaveCSS("overflow", "hidden");
    await expect(longCell).toHaveCSS("text-overflow", "ellipsis");
    await expect(longCell).toHaveCSS("line-height", "27px");
    await expect(longCell).toHaveCSS("padding-left", "7px");
    await expect(longCell).toHaveAttribute("title", longValue);
    await expect(panel.getByRole("cell", { name: longComment, exact: true })).toHaveAttribute("title", longComment);
    await expect(panel.locator(".result-row-number").first()).toHaveCSS("text-align", "center");
    await expect(panel.getByRole("cell", { name: "name", exact: true })).toHaveCSS("background-color", "rgba(0, 0, 0, 0)");
    const geometry = await longCell.evaluate(el => {
      const row = el.closest('[role="row"]')!.getBoundingClientRect(), cell = el.getBoundingClientRect();
      return { rowHeight: row.height, cellHeight: cell.height, topInset: cell.top - row.top, bottomInset: row.bottom - cell.bottom };
    });
    expect(geometry.rowHeight).toBe(32); expect(geometry.cellHeight).toBe(27);
    expect(geometry.topInset).toBeGreaterThanOrEqual(0); expect(geometry.bottomInset).toBeGreaterThanOrEqual(0);
    await panel.screenshot({ path: `test-results/insert-ui-${appearance}-single.png` });
    await search.fill("超长字段注释");
    await expect(panel.getByRole("cell", { name: "name", exact: true })).toBeVisible();
    await expect(panel.getByRole("cell", { name: "status", exact: true })).toHaveCount(0);
    await panel.getByRole("button", { name: "清除字段搜索", exact: true }).click();
    await panel.getByRole("button", { name: "网格", exact: true }).click();
    await expect(panel.getByRole("group", { name: "数据行导航" })).toBeHidden();
    await expect(panel.getByRole("columnheader", { name: /name/ })).toBeVisible();
    await expect(panel.getByRole("cell", { name: longValue, exact: true })).toHaveCSS("white-space", "nowrap");
    await panel.screenshot({ path: `test-results/insert-ui-${appearance}-grid.png` });
    await panel.getByRole("button", { name: "单行", exact: true }).click();
    const navigation = panel.getByRole("group", { name: "数据行导航" });
    await expect(navigation).toHaveCSS("animation-name", "single-record-navigation-in");
    await expect(navigation).toHaveCSS("animation-duration", "0.38s");
    await panel.getByRole("button", { name: "下一条记录", exact: true }).click();
    await expect(panel.locator(".insert-footer")).toContainText("第 2/2 条");
    for (let index = 0; index < 2; index++) {
      await panel.getByRole("button", { name: "网格", exact: true }).click();
      await panel.getByRole("button", { name: "单行", exact: true }).click();
    }
    await expect(navigation).toHaveCount(1);
    await expect(navigation).not.toHaveClass(/enter-active|leave-active/);
    await page.emulateMedia({ reducedMotion: "reduce" });
    await panel.getByRole("button", { name: "网格", exact: true }).click();
    await panel.getByRole("button", { name: "单行", exact: true }).click();
    await expect(navigation).toHaveCSS("animation-name", "none");
    await page.setViewportSize({ width: 700, height: 700 });
    const toolbar = await panel.locator(".insert-toolbar").boundingBox();
    const viewButton = await panel.getByRole("button", { name: "网格", exact: true }).boundingBox();
    const searchInput = await search.boundingBox();
    expect(Math.abs(viewButton!.y - searchInput!.y)).toBeLessThan(3);
    expect(viewButton!.y + viewButton!.height).toBeLessThanOrEqual(toolbar!.y + toolbar!.height);
  });
}

test("opens a resizable structure view with selectable remarks and horizontal scrolling", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  await connectMock(page);
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText("select * from product");
  await editor.getByText("product", { exact: true }).click({ modifiers: ["ControlOrMeta"] });

  const inspector = page.locator(".object-inspector");
  await expect(inspector).toBeVisible();
  await expect(inspector.getByRole("cell", { name: "主键", exact: true })).toBeVisible();
  await expect(inspector.getByRole("cell", { name: "名称", exact: true })).toBeVisible();
  const remarkCell = inspector.getByRole("cell", { name: "名称", exact: true });
  await expect.poll(() => remarkCell.evaluate((element) => getComputedStyle(element).userSelect)).toBe("text");

  const grid = inspector.locator(".grid-scroll");
  const initialGrid = await grid.evaluate((element) => ({
    clientWidth: element.clientWidth, scrollWidth: element.scrollWidth, scrollLeft: element.scrollLeft
  }));
  expect(initialGrid.scrollWidth).toBeGreaterThan(initialGrid.clientWidth);
  expect(initialGrid.scrollLeft).toBe(0);

  const header = inspector.getByRole("columnheader", { name: /字段名/ });
  const resizeHandle = inspector.getByRole("separator", { name: "调整 字段名 列宽", exact: true });
  const before = await header.boundingBox();
  const handleBounds = await resizeHandle.boundingBox();
  if (!before || !handleBounds) throw new Error("Structure column header is not measurable");
  await page.mouse.move(handleBounds.x + 2, handleBounds.y + handleBounds.height / 2);
  await page.mouse.down();
  await page.mouse.move(handleBounds.x + 82, handleBounds.y + handleBounds.height / 2);
  await page.mouse.up();
  const after = await header.boundingBox();
  expect(after?.width ?? 0).toBeGreaterThan(before.width + 60);

  await grid.hover();
  await page.mouse.wheel(520, 0);
  await expect.poll(() => grid.evaluate((element) => element.scrollLeft)).toBeGreaterThan(0);

  const nameCell = inspector.getByRole("cell", { name: "名称", exact: true });
  const nameBounds = await nameCell.boundingBox();
  if (!nameBounds) throw new Error("Remark cell is not measurable");
  await page.mouse.move(nameBounds.x + 36, nameBounds.y + nameBounds.height / 2);
  await page.mouse.down();
  await page.mouse.move(nameBounds.x + 8, nameBounds.y + nameBounds.height / 2);
  await page.mouse.up();
  await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe("名称");
});

test("keeps the last structure column independently resizable with a trailing gutter", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  await page.setViewportSize({ width: 1920, height: 900 });
  await connectMock(page);
  const editor = page.locator(".monaco-editor .view-lines");
  await editor.click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText("select * from product");
  await editor.getByText("product", { exact: true }).click({ modifiers: ["ControlOrMeta"] });

  const inspector = page.locator(".object-inspector");
  await expect(inspector).toBeVisible();
  const initialInspector = await inspector.boundingBox();
  if (!initialInspector) throw new Error("Structure inspector is not measurable");

  const windowResizeHandle = inspector.locator(".resize-e");
  const windowResizeBounds = await windowResizeHandle.boundingBox();
  if (!windowResizeBounds) throw new Error("Structure window resize handle is not measurable");
  const targetRight = Math.min(1910, initialInspector.x + 1300);
  await page.mouse.move(windowResizeBounds.x + windowResizeBounds.width / 2, windowResizeBounds.y + windowResizeBounds.height / 2);
  await page.mouse.down();
  await page.mouse.move(targetRight, windowResizeBounds.y + windowResizeBounds.height / 2);
  await page.mouse.up();

  const remarksHeader = inspector.getByRole("columnheader", { name: /备注/ }).last();
  const remarksHandle = inspector.getByRole("separator", { name: "调整 备注 列宽", exact: true });
  const beforeHeader = await remarksHeader.boundingBox();
  const remarksHandleBounds = await remarksHandle.boundingBox();
  if (!beforeHeader || !remarksHandleBounds) throw new Error("Last structure column is not measurable");
  const beforePanel = await inspector.boundingBox();
  const trailingGutter = await inspector.locator("thead .grid-trailing-gutter").boundingBox();
  if (!beforePanel || !trailingGutter) throw new Error("Structure trailing gutter is not measurable");
  expect(trailingGutter.width).toBeGreaterThanOrEqual(48);

  await page.mouse.move(remarksHandleBounds.x + 2, remarksHandleBounds.y + remarksHandleBounds.height / 2);
  await page.mouse.down();
  await page.mouse.move(remarksHandleBounds.x - 78, remarksHandleBounds.y + remarksHandleBounds.height / 2);
  await page.mouse.up();

  const afterHeader = await remarksHeader.boundingBox();
  const afterPanel = await inspector.boundingBox();
  expect(afterHeader?.width ?? 0).toBeLessThan(beforeHeader.width - 60);
  expect(afterPanel?.width ?? 0).toBeCloseTo(beforePanel.width, 0);
});

test("copies result headers and loaded rows from the header context menu", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  await connectMock(page);
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  const id = page.getByRole("button", { name: "列 id", exact: true });
  const name = page.getByRole("button", { name: "列 name", exact: true });
  await name.locator(".result-column-title").dblclick();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe("name");

  await id.click();
  await name.click({ modifiers: ["ControlOrMeta"] });
  await name.click({ button: "right" });
  const copy = page.getByRole("menuitem", { name: "复制", exact: true });
  await copy.hover();
  const copyAll = page.getByRole("menuitem", { name: "复制列名和数据", exact: true });
  await expect(copyAll).toBeVisible();
  const rootMenuBounds = await page.locator(".result-header-context-menu").boundingBox();
  const copyMenuBounds = await page.locator(".el-popper.result-header-context-submenu").boundingBox();
  if (!rootMenuBounds || !copyMenuBounds) throw new Error("Header menus are not measurable");
  expect(copyMenuBounds.x).toBeGreaterThanOrEqual(rootMenuBounds.x + rootMenuBounds.width - 2);
  await copyAll.click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toContain("id,name\n1,Apple Studio 1 ✨\n2,Apple Studio 2 ✨");

  await id.click();
  await id.click({ button: "right" });
  await page.getByRole("menuitem", { name: "移动到最右", exact: true }).click();
  await expect(page.locator(".result-column-title").first()).toHaveText("name");

  const viewport = page.viewportSize();
  if (!viewport) throw new Error("Viewport is unavailable");
  await id.evaluate((element, point) => element.dispatchEvent(new MouseEvent("contextmenu", {
    bubbles: true, cancelable: true, clientX: point.x, clientY: point.y
  })), { x: viewport.width - 2, y: viewport.height - 2 });
  await expect.poll(async () => {
    const bounds = await page.locator(".result-header-context-menu").boundingBox();
    if (!bounds) return Number.POSITIVE_INFINITY;
    return Math.max(bounds.x + bounds.width - (viewport.width - 7),
      bounds.y + bounds.height - (viewport.height - 7));
  }).toBeLessThanOrEqual(0);
  await page.keyboard.press("Escape");
  await expect(page.locator(".result-header-context-menu")).toBeHidden();
});

test("sorts, filters, selects cells and copies safe row SQL", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  const sort = page.getByRole("button", { name: "按 id 升序", exact: true });
  await sort.click();
  await page.getByRole("button", { name: "按 id 降序", exact: true }).click();
  await expect(page.locator(".result-cell").filter({ hasText: /^200$/ }).first()).toBeVisible();

  const idFilterButton = page.getByRole("button", { name: "筛选 id", exact: true });
  const idFilterPopover = page.locator(".result-filter-popover:visible").filter({ hasText: "筛选 id" });
  await idFilterButton.click();
  await expect(idFilterPopover).toBeVisible();
  await idFilterPopover.locator(".el-select").first().click();
  await page.getByRole("option", { name: "包含", exact: true }).click();
  await page.waitForTimeout(250);
  await expect(idFilterPopover).toBeVisible();
  await expect(idFilterPopover.getByRole("textbox", { name: "筛选值", exact: true })).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(idFilterPopover).toHaveCount(0);

  await idFilterButton.click();
  await idFilterPopover.locator(".el-select").first().click();
  await page.getByRole("option", { name: "包含", exact: true }).click();
  await page.waitForTimeout(250);
  await page.getByRole("textbox", { name: "筛选值", exact: true }).fill("00");
  await page.getByRole("button", { name: "应用", exact: true }).click();
  await expect(idFilterPopover).toHaveCount(0);
  await expect(page.getByText("显示 2 / 已加载 200 行 · 38 ms", { exact: true })).toBeVisible();

  await idFilterButton.click();
  await expect(idFilterPopover).toBeVisible();
  await page.getByRole("tab", { name: "结果 1", exact: true }).click();
  await expect(idFilterPopover).toHaveCount(0);

  await idFilterButton.click();
  await idFilterPopover.getByRole("button", { name: "清除", exact: true }).click();
  await expect(idFilterPopover).toHaveCount(0);
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  // Re-execution resets sort/filter and gives the selection tests a predictable row order.
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  const firstId = page.locator(".result-cell").filter({ hasText: /^1$/ }).first();
  const secondName = page.locator(".result-cell").filter({ hasText: /^Apple Studio 2 ✨$/ }).first();
  const start = await firstId.boundingBox(); const end = await secondName.boundingBox();
  if (!start || !end) throw new Error("Result cells are not measurable");
  await page.mouse.move(start.x + start.width / 2, start.y + start.height / 2);
  await page.mouse.down();
  await page.mouse.move(end.x + end.width / 2, end.y + end.height / 2, { steps: 5 });
  await page.mouse.up();
  await expect(page.locator(".execution-status")).toHaveText("已选中 2 行");
  await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toBe("1,Apple Studio 1 ✨\n2,Apple Studio 2 ✨");

  const dataMenuPoint = { x: end.x + end.width / 2, y: end.y + end.height / 2 };
  await page.mouse.click(dataMenuPoint.x, dataMenuPoint.y, { button: "right" });
  const dataMenuBounds = await page.locator(".result-data-context-menu").boundingBox();
  if (!dataMenuBounds) throw new Error("Result context menu is not measurable");
  expect(Math.abs(dataMenuBounds.x - dataMenuPoint.x)).toBeLessThanOrEqual(2);
  expect(Math.abs(dataMenuBounds.y - dataMenuPoint.y)).toBeLessThanOrEqual(2);
  await page.getByRole("menuitem", { name: "复制", exact: true }).hover();
  await page.getByRole("menuitem", { name: "复制为 IN 语句", exact: true }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toContain("(id, name) IN ((1, 'Apple Studio 1 ✨'), (2, 'Apple Studio 2 ✨'))");

  const rowNumbers = page.locator(".result-row-number:not(.result-row-number-header)");
  await expect.poll(async () => {
    const gutter = page.locator(".result-virtual-grid__gutter").first();
    return gutter.evaluate((element) => {
      const style = getComputedStyle(element);
      const divider = getComputedStyle(element, "::after");
      return { shadow: style.boxShadow, divider: divider.width, width: element.getBoundingClientRect().width };
    });
  }).toEqual({ shadow: "none", divider: "1px", width: 34 });
  const firstRowNumber = await rowNumbers.nth(0).boundingBox();
  const thirdRowNumber = await rowNumbers.nth(2).boundingBox();
  if (!firstRowNumber || !thirdRowNumber) throw new Error("Row numbers are not measurable");
  await page.mouse.move(firstRowNumber.x + firstRowNumber.width / 2, firstRowNumber.y + firstRowNumber.height / 2);
  await page.mouse.down();
  await page.mouse.move(thirdRowNumber.x + thirdRowNumber.width / 2, thirdRowNumber.y + thirdRowNumber.height / 2, { steps: 5 });
  await page.mouse.up();
  await expect.poll(() => rowNumbers.nth(0).evaluate((element) => {
    const style = getComputedStyle(element, "::before");
    return { width: style.width, color: style.backgroundColor, outline: getComputedStyle(element).outlineStyle };
  })).toEqual({ width: "2px", color: "rgb(0, 113, 227)", outline: "none" });
  await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toBe("1,Apple Studio 1 ✨\n2,Apple Studio 2 ✨\n3,Apple Studio 3 ✨");
  await rowNumbers.nth(2).click({ button: "right" });
  await page.getByRole("menuitem", { name: "复制", exact: true }).hover();
  await page.getByRole("menuitem", { name: "复制为 UPDATE 语句", exact: true }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toContain("UPDATE `demo`.`sample` SET name = 'Apple Studio 1 ✨' WHERE id = 1;");
  await page.locator(".table-host").focus();
  await page.keyboard.press("Escape");
  await expect(page.locator(".execution-status")).toHaveText("执行完成 · 38 ms");
});

test("copies IN predicates for same-shape sparse field selections", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4173" });
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await replaceSql(page, "select wide_result");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();

  const cell = (value: string) => page.locator(".result-cell").filter({ hasText: new RegExp(`^${value}$`) }).first();
  const firstId = cell("1");
  const firstThirdField = cell("R1 C3");
  await firstId.click();
  await firstThirdField.click({ modifiers: ["ControlOrMeta"] });
  await firstThirdField.click({ button: "right" });
  await page.getByRole("menuitem", { name: "复制", exact: true }).hover();
  const inItem = page.getByRole("menuitem", { name: "复制为 IN 语句", exact: true });
  await expect(inItem).not.toHaveClass(/is-disabled/);
  await inItem.click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toBe("(column_1, column_3) IN ((1, 'R1 C3'))");

  await cell("1").click();
  await cell("R1 C3").click({ modifiers: ["ControlOrMeta"] });
  await cell("2").click({ modifiers: ["ControlOrMeta"] });
  await cell("R2 C3").click({ modifiers: ["ControlOrMeta"] });
  await cell("R2 C3").click({ button: "right" });
  await page.getByRole("menuitem", { name: "复制", exact: true }).hover();
  await expect(inItem).not.toHaveClass(/is-disabled/);
  await inItem.click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toBe("(column_1, column_3) IN ((1, 'R1 C3'), (2, 'R2 C3'))");
});

test("supports Apple appearance, system theme settings and compact windows", async ({ page }) => {
  test.setTimeout(45_000);
  await expect(page).toHaveScreenshot("apple-connection-light.png");
  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await expect(page).toHaveScreenshot("apple-workspace-light.png");

  await page.getByRole("button", { name: "切换界面主题", exact: true }).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  await page.mouse.move(720, 420);
  await expect(page).toHaveScreenshot("apple-workspace-dark.png");

  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  await expect(page.getByRole("heading", { name: "设置", exact: true })).toBeVisible();
  await expect(page.getByRole("radio", { name: "跟随系统", exact: true })).toBeVisible();
  await expect(page.getByRole("radio", { name: "当前结果集", exact: true })).toBeChecked();
  await expect(page.getByText("双击表头复制列名", { exact: true })).toBeVisible();
  await expect(page.getByText("斑马纹", { exact: true })).toBeVisible();
  await expect(page.getByText("多列复制分隔符", { exact: true })).toBeVisible();
  const compactRows = page.locator(".settings-drawer .compact-setting-row");
  await expect(compactRows).toHaveCount(30);
  expect(await compactRows.evaluateAll((rows) => rows.every((row) => {
    const style = getComputedStyle(row);
    const label = row.querySelector(".el-form-item__label")?.getBoundingClientRect();
    const control = row.querySelector(".el-form-item__content")?.getBoundingClientRect();
    return style.display === "grid" && row.scrollWidth <= row.clientWidth
      && !!label && !!control && Math.abs((label.top + label.bottom) / 2 - (control.top + control.bottom) / 2) <= 2;
  }))).toBe(true);
  const navigationRows = page.locator(".settings-drawer .navigation-setting-row");
  await expect(navigationRows).toHaveCount(3);
  const navigationLayout = await page.locator(".settings-drawer").evaluate((drawer) => {
    const reference = drawer.querySelector<HTMLElement>(".completion-settings .compact-setting-row");
    const referenceLabel = reference?.querySelector<HTMLElement>(".setting-label");
    const cacheRow = drawer.querySelector<HTMLElement>(".completion-cache-row");
    const snippetRow = drawer.querySelector<HTMLElement>(".completion-settings .navigation-setting-row");
    const rows = [...drawer.querySelectorAll<HTMLElement>(".navigation-setting-row")];
    if (!reference || !referenceLabel || !cacheRow || !snippetRow) return null;
    const referenceRect = reference.getBoundingClientRect();
    const referenceLabelStyle = getComputedStyle(referenceLabel);
    const cacheRect = cacheRow.getBoundingClientRect();
    const snippetRect = snippetRow.getBoundingClientRect();
    return {
      gap: Math.abs(cacheRect.bottom - snippetRect.top),
      reference: {
        height: referenceRect.height,
        right: referenceRect.right,
        fontSize: referenceLabelStyle.fontSize,
        fontWeight: referenceLabelStyle.fontWeight,
        lineHeight: referenceLabelStyle.lineHeight,
        color: referenceLabelStyle.color,
      },
      rows: rows.map((row) => {
      const rowRect = row.getBoundingClientRect();
      const label = row.querySelector<HTMLElement>(".setting-label");
      const arrow = row.querySelector<HTMLElement>(".navigation-setting-arrow");
      const labelStyle = label ? getComputedStyle(label) : null;
      const arrowRect = arrow?.getBoundingClientRect();
        return {
          tagName: row.tagName,
          display: getComputedStyle(row).display,
          height: rowRect.height,
          right: rowRect.right,
          overflows: row.scrollWidth > row.clientWidth,
          fontSize: labelStyle?.fontSize,
          fontWeight: labelStyle?.fontWeight,
          lineHeight: labelStyle?.lineHeight,
          color: labelStyle?.color,
          arrowRightOffset: arrowRect ? Math.abs(arrowRect.right - rowRect.right) : null,
          arrowCenterOffset: arrowRect
            ? Math.abs((arrowRect.top + arrowRect.bottom) / 2 - (rowRect.top + rowRect.bottom) / 2) : null,
        };
      }),
    };
  });
  expect(navigationLayout).not.toBeNull();
  expect(navigationLayout!.gap).toBeLessThanOrEqual(1);
  for (const row of navigationLayout!.rows) {
    expect(row).toMatchObject({
      tagName: "BUTTON",
      display: "grid",
      height: navigationLayout!.reference.height,
      right: navigationLayout!.reference.right,
      overflows: false,
      fontSize: navigationLayout!.reference.fontSize,
      fontWeight: navigationLayout!.reference.fontWeight,
      lineHeight: navigationLayout!.reference.lineHeight,
      color: navigationLayout!.reference.color,
    });
    expect(row.arrowRightOffset).toBeLessThanOrEqual(1);
    expect(row.arrowCenterOffset).toBeLessThanOrEqual(1);
  }
  const appearanceSettings = page.locator(".settings-drawer .settings-section").first();
  const appearanceSpacing = await appearanceSettings.evaluate((section) => {
    const themeSetting = section.querySelector<HTMLElement>(".el-form-item");
    const navigationRow = section.querySelector<HTMLElement>(".navigation-setting-row");
    if (!themeSetting || !navigationRow) return null;
    return navigationRow.getBoundingClientRect().top - themeSetting.getBoundingClientRect().bottom;
  });
  expect(appearanceSpacing).toBe(12);
  const completionSettings = page.locator(".settings-drawer .completion-settings");
  await page.locator(".settings-drawer .el-radio-button").filter({ hasText: "亮色" }).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "light");
  await appearanceSettings.scrollIntoViewIfNeeded();
  await expect(appearanceSettings).toHaveScreenshot("settings-appearance-navigation-light.png");
  await completionSettings.scrollIntoViewIfNeeded();
  await expect(completionSettings).toHaveScreenshot("settings-completion-navigation-light.png");
  await page.locator(".settings-drawer .el-radio-button").filter({ hasText: "深色" }).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  await appearanceSettings.scrollIntoViewIfNeeded();
  await expect(appearanceSettings).toHaveScreenshot("settings-appearance-navigation-dark.png");
  await completionSettings.scrollIntoViewIfNeeded();
  await expect(completionSettings).toHaveScreenshot("settings-completion-navigation-dark.png");
  for (const label of ["逗号分隔符", "Tab分隔符", "分号分隔符", "竖线分隔符"]) {
    await expect(page.getByRole("radio", { name: label, exact: true })).toBeVisible();
  }
  await page.locator(".settings-drawer .separator-options .el-radio-button").filter({ hasText: "|" }).click();
  await expect(page.getByRole("radio", { name: "竖线分隔符", exact: true })).toBeChecked();
  await page.getByLabel("流式推送行数说明", { exact: true }).hover();
  await expect(page.getByRole("tooltip").filter({ hasText: "值越小首屏越快" })).toBeVisible();

  await page.getByRole("button", { name: "配置快捷键", exact: true }).click();
  const shortcutDrawer = page.locator(".shortcut-settings-drawer");
  await expect(shortcutDrawer).toBeVisible();
  await expect(shortcutDrawer.getByRole("heading", { name: "快捷键", exact: true })).toBeVisible();
  await expect(shortcutDrawer.locator(".shortcut-group")).toHaveCount(5);
  await expect(shortcutDrawer.locator(".shortcut-row")).toHaveCount(35);
  await expect(shortcutDrawer.getByText("文件、查询、事务与全局操作 · 15 项", { exact: true })).toBeVisible();
  await expect(shortcutDrawer.getByText("编辑、排版与补全 · 10 项", { exact: true })).toBeVisible();
  await expect(shortcutDrawer.getByText("结果复制、布局、比较与导出 · 5 项", { exact: true })).toBeVisible();
  await expect(shortcutDrawer.getByText("结果数据加载 · 2 项", { exact: true })).toBeVisible();
  const shortcutBounds = await shortcutDrawer.boundingBox();
  if (!shortcutBounds) throw new Error("Shortcut settings drawer is not measurable");
  expect(Math.round(shortcutBounds.width)).toBe(520);
  expect(await shortcutDrawer.evaluate((drawer) => {
    const body = drawer.querySelector(".el-drawer__body");
    const rows = [...drawer.querySelectorAll<HTMLElement>(".shortcut-row")];
    return !!body && body.scrollWidth <= body.clientWidth
      && rows.every((row) => row.scrollWidth <= row.clientWidth);
  })).toBe(true);
  await expect(shortcutDrawer).toHaveScreenshot("apple-shortcuts-dark.png");
  await shortcutDrawer.getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect(shortcutDrawer).toBeHidden();
  await expect(page.getByRole("heading", { name: "设置", exact: true })).toBeVisible();

  await page.locator(".settings-drawer").getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect(page.getByRole("heading", { name: "设置", exact: true })).toBeHidden();

  await page.locator('button[aria-label="更多操作"]').hover();
  await expect(page.getByRole("menuitem", { name: "查询历史", exact: true })).toBeVisible();
  await page.getByRole("menuitem", { name: "查询历史", exact: true }).click();
  await expect(page.getByRole("heading", { name: "查询历史", exact: true })).toBeVisible();
  await expect(page.getByPlaceholder("搜索 SQL", { exact: true })).toBeVisible();
  await expect(page).toHaveScreenshot("apple-history-dark.png", { mask: [page.locator(".history-time")] });
  await page.getByRole("button", { name: "Close this dialog", exact: true }).click();

  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "导入 CSV / TSV", exact: true }).click();
  const csvDialog = page.getByRole("dialog", { name: "导入 CSV / TSV", exact: true });
  await expect(csvDialog).toBeVisible();
  await expect(page.getByText("文件内容只在本机解析，不会上传到网络", { exact: true })).toBeVisible();
  await expect(page).toHaveScreenshot("apple-csv-dark.png");
  await csvDialog.getByRole("button", { name: "取消", exact: true }).click();
  await expect(csvDialog).toBeHidden();

  await page.setViewportSize({ width: 1024, height: 640 });
  await expect(page.locator("html")).toHaveJSProperty("scrollWidth", 1024);
  await expect(page).toHaveScreenshot("apple-workspace-compact-dark.png");
});

test("applies color scheme drafts to Monaco and result CSS only after saving", async ({ page }) => {
  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  const settings = page.getByRole("dialog", { name: "设置", exact: true });
  await settings.locator(".el-radio-button").filter({ hasText: "深色" }).click();
  await settings.getByRole("button", { name: "配置配色方案", exact: true }).click();
  const darkDrawer = page.getByRole("dialog", { name: "配色方案", exact: true });
  await expect(darkDrawer.getByRole("radio", { name: "深色", exact: true })).toBeChecked();
  await expect(darkDrawer.getByRole("textbox", { name: "比较高亮", exact: true })).toHaveValue("#554515");
  await darkDrawer.getByRole("button", { name: "取消", exact: true }).click();
  await settings.locator(".el-radio-button").filter({ hasText: "亮色" }).click();
  await settings.getByRole("button", { name: "配置配色方案", exact: true }).click();

  const drawer = page.getByRole("dialog", { name: "配色方案", exact: true });
  await expect(drawer.locator(".appearance-preset")).toHaveCount(6);
  await expect(drawer.getByRole("textbox", { name: "行号", exact: true })).toBeVisible();
  await expect(drawer.getByRole("textbox", { name: "当前行号", exact: true })).toBeVisible();
  await expect(drawer.getByRole("textbox", { name: "光标", exact: true })).toBeVisible();

  const before = await page.evaluate(() => ({
    editorBg: getComputedStyle(document.documentElement).getPropertyValue("--db-editor-bg").trim(),
    resultBg: getComputedStyle(document.documentElement).getPropertyValue("--db-result-bg").trim(),
  }));
  await drawer.getByRole("button", { name: /Solarized Light/ }).click();
  await expect(drawer.locator(".preview-current-line")).toBeVisible();
  const draftPreview = await drawer.locator(".appearance-preview").evaluate((element) => getComputedStyle(element).backgroundColor);
  expect(draftPreview).toBe("rgb(253, 246, 227)");
  await expect.poll(() => page.evaluate(() => ({
    editorBg: getComputedStyle(document.documentElement).getPropertyValue("--db-editor-bg").trim(),
    resultBg: getComputedStyle(document.documentElement).getPropertyValue("--db-result-bg").trim(),
  }))).toEqual(before);

  await drawer.getByRole("textbox", { name: "背景", exact: true }).fill("#123456");
  await drawer.getByRole("textbox", { name: "表格背景", exact: true }).fill("#223344");
  await drawer.getByRole("textbox", { name: "斑马纹背景", exact: true }).fill("#334455");
  await drawer.getByRole("textbox", { name: "比较高亮", exact: true }).fill("#FFE080");
  await drawer.getByRole("textbox", { name: "普通标识符颜色", exact: true }).fill("#445566");
  await drawer.getByRole("textbox", { name: "NULL颜色", exact: true }).fill("#AA0000");
  await drawer.getByRole("textbox", { name: "二进制值颜色", exact: true }).fill("#00AA00");
  await drawer.getByRole("textbox", { name: "选中边框", exact: true }).fill("#ABCDEF");
  await drawer.getByRole("button", { name: "保存", exact: true }).click();
  await expect(drawer).toBeHidden();
  await expect(page.getByText("配色方案已保存", { exact: true })).toBeVisible();
  await expect.poll(() => page.evaluate(() => ({
    editorBg: getComputedStyle(document.documentElement).getPropertyValue("--db-editor-bg").trim(),
    resultBg: getComputedStyle(document.documentElement).getPropertyValue("--db-result-bg").trim(),
    stripeBg: getComputedStyle(document.documentElement).getPropertyValue("--db-result-stripe-bg").trim(),
    compareBg: getComputedStyle(document.documentElement).getPropertyValue("--db-result-compare-highlight-bg").trim(),
    editorFont: getComputedStyle(document.querySelector(".monaco-editor .view-lines")!).fontFamily,
  }))).toMatchObject({ editorBg: "#123456", stripeBg: "#334455", compareBg: "#ffe080" });

  await settings.getByRole("button", { name: "配置配色方案", exact: true }).click();
  const reopened = page.getByRole("dialog", { name: "配色方案", exact: true });
  await expect(reopened.getByRole("textbox", { name: "背景", exact: true })).toHaveValue("#123456");
  await expect(reopened.getByText("自定义", { exact: true })).toBeVisible();
  await reopened.getByRole("button", { name: "取消", exact: true }).click();
  await settings.getByRole("button", { name: "Close this dialog", exact: true }).click();

  await connectMock(page);
  await replaceSql(page, "select color_scheme_test");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("20 行 · 38 ms", { exact: true })).toBeVisible();
  await expect(page.locator(".result-cell.null-value").first()).toBeVisible();
  await expect(page.locator(".result-cell.binary-value").first()).toBeVisible();
  const selectedCell = page.locator(".result-cell").filter({ hasText: /^1$/ }).first();
  await selectedCell.click();
  await expect.poll(() => selectedCell.evaluate((element) => getComputedStyle(element).outlineColor))
    .toBe("rgb(171, 205, 239)");
  const compareOptions = page.getByRole("button", { name: "比较记录选项", exact: true });
  await expect.poll(() => compareOptions.locator(".el-icon > svg").evaluate((element) => {
    const bounds = element.getBoundingClientRect();
    return { width: bounds.width, height: bounds.height };
  })).toEqual({ width: 10, height: 10 });
  await compareOptions.click();
  await expect(page.getByRole("menuitem", { name: "高亮显示相同", exact: true })).toBeVisible();
  await page.keyboard.press("Escape");
  await page.getByRole("button", { name: "比较记录", exact: true }).click();
  await expect(page.locator(".result-cell-compared").first()).toBeVisible();
  await expect.poll(() => page.locator(".result-cell-compared").first()
    .evaluate((element) => getComputedStyle(element).backgroundColor)).toBe("rgb(255, 224, 128)");
  const semanticStyles = await page.evaluate(() => {
    const read = (selector: string) => {
      const element = document.querySelector(selector);
      if (!element) return null;
      const style = getComputedStyle(element);
      return { color: style.color, weight: style.fontWeight, fontStyle: style.fontStyle };
    };
    return { nullValue: read(".result-cell.null-value"), binary: read(".result-cell.binary-value") };
  });
  expect(semanticStyles).toEqual({
    nullValue: { color: "rgb(170, 0, 0)", weight: "400", fontStyle: "italic" },
    binary: { color: "rgb(0, 170, 0)", weight: "400", fontStyle: "normal" },
  });

  await replaceSql(page, "select color_scheme_test for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("20 行 · 38 ms", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  await page.locator(".result-cell").filter({ hasText: /^1$/ }).first().dblclick();
  const editInput = page.getByRole("textbox", { name: "编辑结果值", exact: true });
  await expect(editInput).toBeVisible();
  await expect.poll(() => editInput.evaluate((element) => {
    const style = getComputedStyle(element);
    return { background: style.backgroundColor, color: style.color, border: style.borderTopColor };
  })).toEqual({ background: "rgb(34, 51, 68)", color: "rgb(101, 123, 131)", border: "rgb(171, 205, 239)" });
});

test("follows the system color scheme and reduces nonessential motion", async ({ page }) => {
  await page.emulateMedia({ colorScheme: "dark", reducedMotion: "reduce" });
  await page.reload();
  await ensureMockWorkspace(page);
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  const duration = await page.locator(".connection-pill").evaluate((element) => getComputedStyle(element).transitionDuration);
  expect(Number.parseFloat(duration)).toBeLessThan(0.01);

  await connectMock(page);
  await dismissCompletionSchemaDialog(page);
  await replaceSql(page, "select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await expect(page.getByText("200 行 · 38 ms", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  const editMotion = await page.getByRole("group", { name: "结果编辑操作", exact: true })
    .evaluate((element) => {
      const style = getComputedStyle(element);
      return { animationName: style.animationName, transitionDuration: style.transitionDuration };
    });
  expect(editMotion.animationName).toBe("none");
  expect(editMotion.transitionDuration.split(", ").every((value) => Number.parseFloat(value) <= 0.1)).toBe(true);
});

for (const height of [900, 540]) {
  test(`expanded task records remain reachable at height ${height}`, async ({ page }) => {
    await page.setViewportSize({ width: 1440, height });
    await page.evaluate(async () => {
      const path = '/src/bridge/rpc.ts';
      const { rpc } = await import(/* @vite-ignore */ path);
      const original = rpc.request.bind(rpc);
      rpc.request = async (type: string, ...args: unknown[]) => type === 'jdbc.connections.executions'
        ? { executions: Array.from({ length: 30 }, (_, i) => ({
          executionId: `layout-${i}`, editorId: 'editor-layout', editorTitle: `记录 ${i + 1}`,
          workspaceName: '布局测试', profileName: '测试连接', providerId: 'mysql',
          startedAt: Date.now(), durationMs: 20, status: 'success', rowCount: 1
        })) } : original(type, ...args);
    });
    await page.locator('button[aria-label="更多操作"]').click();
    await page.getByRole('menuitem', { name: '任务管理器', exact: true }).click();
    const drawer = page.getByRole('dialog', { name: '任务管理器', exact: true });
    const rows = drawer.locator('.jdbc-slot-row');
    await expect(rows).toHaveCount(10);
    const initialHeight = (await rows.last().boundingBox())!.height;
    for (const index of [0, 1]) {
      await rows.nth(index).getByRole('button', { name: /展开线程/ }).click();
      await expect(rows.nth(index).locator('.jdbc-execution-row')).toHaveCount(30);
      const last = rows.nth(index).locator('.jdbc-execution-row').last();
      await last.scrollIntoViewIfNeeded();
      await expect(last).toBeInViewport();
      expect(await last.evaluate(e => e.getBoundingClientRect().bottom <= e.closest('.jdbc-slot-row')!.getBoundingClientRect().bottom)).toBe(true);
    }
    await rows.last().scrollIntoViewIfNeeded();
    await expect(rows.last()).toBeInViewport();
    expect((await rows.last().boundingBox())!.height).toBeCloseTo(initialHeight, 0);
    await expect(drawer.getByPlaceholder('筛选线程、连接或编辑器')).toBeInViewport();
    await drawer.getByPlaceholder('筛选线程、连接或编辑器').fill('10');
    await expect(rows).toHaveCount(1);
    await expect(rows).toContainText('线程 10');
  });
}

for (const timezoneId of ['America/Los_Angeles', 'Asia/Shanghai']) {
  test.describe(`history timezone ${timezoneId}`, () => {
    test.use({ timezoneId });
    test('Beijing time, history filtering, pagination and opening', async ({ page }) => {
      test.setTimeout(60_000);
      await page.evaluate(async () => {
        const path = '/src/bridge/rpc.ts';
        const { rpc } = await import(/* @vite-ignore */ path);
        const original = rpc.request.bind(rpc);
        const records = Array.from({ length: 1005 }, (_, i) => ({
          id: String(i + 1), executedAt: '2026-09-05T09:59:19.145408Z', sql: `select ${i + 1} as history_marker;`,
          durationMs: 9, rowCount: 1, status: i === 0 ? 'FAILED' : i === 1 ? 'CANCELLED' : 'SUCCESS',
          errorMessage: i === 0 ? 'syntax error: historical detail' : null,
          categories: i === 0 ? ['QUERY', 'DATA_CHANGE'] : ['QUERY'], contextSource: 'snapshot',
          systemId: i === 1004 ? 'old-system' : 'system-demo', systemName: i === 1004 ? '旧系统' : '核心系统',
          environmentId: i === 1004 ? 'old-env' : 'environment-dev', environmentName: i === 1004 ? 'UAT' : 'DEV',
          profileId: i === 1004 ? 'removed-profile' : 'c5d49b11-47bc-4c64-a31e-a17633e68a73',
          profileName: i === 1004 ? '已删除链接' : '本地开发库', providerId: 'mysql', catalog: 'eastwealthcrawler', schema: ''
        }));
        rpc.request = async (type: string, body: Record<string, unknown> = {}, ...args: unknown[]) => {
          if (type === 'history.detail') return records.find(item => item.id === body.id);
          if (type === 'history.filters') return records;
          if (type === 'history.search') {
            const matching = records.filter(item => (!body.keyword || item.sql.includes(String(body.keyword)))
              && (!body.category || body.category === 'ALL' || (body.category === 'FAILED' ? item.status === 'FAILED' : item.categories.includes(String(body.category))))
              && (!body.systemId || body.systemId === item.systemId)
              && (!body.environmentId || body.environmentId === item.environmentId)
              && (!body.profileId || body.profileId === item.profileId)
              && (!body.from || Date.parse(item.executedAt) >= Date.parse(String(body.from)))
              && (!body.to || Date.parse(item.executedAt) < Date.parse(String(body.to))));
            const start = (Number(body.page) - 1) * Number(body.pageSize);
            return { items: matching.slice(start, start + Number(body.pageSize)).map(({ sql, errorMessage, ...item }) => ({ ...item, sqlPreview: sql })), total: matching.length };
          }
          return original(type, body, ...args);
        };
      });
      await page.locator('button[aria-label="更多操作"]').click();
      await page.getByRole('menuitem', { name: '查询历史', exact: true }).click();
      const drawer = page.getByRole('dialog', { name: '查询历史', exact: true });
      await expect(drawer.locator('.history-time')).toHaveCount(50);
      await expect(drawer.locator('.history-time').first()).toHaveText('2026-09-05 17:59:19');
      await expect(drawer).toContainText('共 1005 条');
      await expect(drawer).toContainText('已取消');
      await expect(drawer.locator('.el-loading-mask')).toBeHidden();
      expect(await drawer.locator('.history-toolbar').evaluate(el => el.getBoundingClientRect().height)).toBeLessThanOrEqual(36);
      expect(await drawer.locator('.history-table th').evaluateAll(headers => {
        const backgrounds = headers.map(el => getComputedStyle(el).backgroundColor);
        return new Set(backgrounds).size === 1 && backgrounds[0] !== 'rgba(0, 0, 0, 0)'
          && headers.every(el => getComputedStyle(el).position !== 'sticky');
      })).toBe(true);
      const initialX = await drawer.locator('.history-table th').first().evaluate(el => el.getBoundingClientRect().x);
      await drawer.locator('.history-table .el-scrollbar__wrap').evaluate(el => { el.scrollLeft = 350; });
      await expect.poll(async () => drawer.locator('.history-table th').first().evaluate(el => el.getBoundingClientRect().x)).toBeLessThan(initialX - 300);
      await drawer.locator('.history-table .el-scrollbar__wrap').evaluate(el => { el.scrollLeft = 0; });
      await drawer.screenshot({ animations: 'disabled', path: test.info().outputPath('history-list-light.png') });
      expect(await drawer.locator('.history-time').first().evaluate(e => {
        const cell = e.closest('.cell')!;
        return getComputedStyle(e).whiteSpace === 'nowrap' && cell.scrollWidth <= cell.clientWidth;
      })).toBe(true);
      await drawer.locator('.el-pager li').filter({ hasText: /^2$/ }).click();
      await expect(drawer).toContainText('select 51 as history_marker');
      await drawer.getByRole('button', { name: '筛选历史时间', exact: true }).click();
      const timeFilter = page.getByRole('dialog', { name: '筛选时间（北京时间）', exact: true });
      await timeFilter.getByPlaceholder('开始日期（北京时间）').fill('2026-09-06');
      await timeFilter.getByPlaceholder('开始日期（北京时间）').press('Enter');
      await timeFilter.getByPlaceholder('结束日期', { exact: true }).fill('2026-09-06');
      await timeFilter.getByPlaceholder('结束日期', { exact: true }).press('Enter');
      await expect(drawer).toContainText('共 1005 条');
      await timeFilter.getByRole('button', { name: '应用', exact: true }).click();
      await expect(drawer).toContainText('共 0 条');
      await drawer.getByRole('button', { name: '重置历史筛选', exact: true }).click();
      await expect(drawer).toContainText('共 1005 条');
      await drawer.getByRole('button', { name: '筛选历史归属', exact: true }).click();
      const contextFilter = page.getByRole('dialog', { name: '筛选归属', exact: true });
      await contextFilter.getByRole('combobox', { name: '筛选历史系统' }).click();
      await page.getByRole('option', { name: '旧系统', exact: true }).click();
      await expect(drawer).toContainText('共 1005 条');
      await contextFilter.getByRole('combobox', { name: '筛选历史环境' }).click();
      await page.getByRole('option', { name: 'UAT', exact: true }).click();
      await contextFilter.getByRole('combobox', { name: '筛选历史链接' }).click();
      await page.getByRole('option', { name: '已删除链接', exact: true }).click();
      await contextFilter.getByRole('button', { name: '应用', exact: true }).click();
      await expect(drawer).toContainText('共 1 条');
      await expect(drawer).toContainText('select 1005 as history_marker');
      await drawer.getByRole('button', { name: '重置历史筛选', exact: true }).click();
      await drawer.getByPlaceholder('搜索 SQL').fill('select 1005 as');
      await expect(drawer.locator('.history-time')).toHaveCount(1);
      await expect(drawer).toContainText('已删除链接');
      await drawer.locator('.el-table__row').first().click();
      let detail = page.getByRole('dialog', { name: '查询历史详情', exact: true });
      await expect(detail.locator('.history-sql-view .view-lines')).toContainText('select 1005 as history_marker');
      await detail.getByRole('button', { name: 'Close this dialog', exact: true }).click();
      await expect(drawer.getByPlaceholder('搜索 SQL')).toHaveValue('select 1005 as');
      await drawer.getByRole('button', { name: '重置历史筛选', exact: true }).click();
      await drawer.getByRole('button', { name: '筛选历史类别', exact: true }).click();
      const categoryFilter = page.getByRole('dialog', { name: '筛选类别', exact: true });
      await categoryFilter.locator('.el-select').click();
      await page.getByRole('option', { name: '数据变更', exact: true }).click();
      await expect(drawer.getByRole('button', { name: '筛选历史类别', exact: true })).toHaveAttribute('aria-pressed', 'false');
      await categoryFilter.getByRole('button', { name: '应用', exact: true }).click();
      await expect(drawer.getByRole('button', { name: '筛选历史类别', exact: true })).toHaveAttribute('aria-pressed', 'true');
      await expect(drawer).toContainText('共 1 条');
      await drawer.locator('.el-table__row').first().click();
      detail = page.getByRole('dialog', { name: '查询历史详情', exact: true });
      await expect(detail).toContainText('混合脚本');
      await expect(detail).toContainText('syntax error: historical detail');
      await detail.screenshot({ animations: 'disabled', path: test.info().outputPath('history-detail-light.png') });
      await page.evaluate(async () => { const path = '/src/stores/app.ts'; const { useAppStore } = await import(/* @vite-ignore */ path); useAppStore().setThemePreference('dark'); });
      await page.setViewportSize({ width: 700, height: 850 });
      await expect(detail).toBeVisible();
      expect(await detail.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
      const footer = await detail.getByRole('button', { name: '载入新查询', exact: true }).boundingBox();
      expect(footer!.y + footer!.height).toBeLessThanOrEqual(850);
      await detail.screenshot({ animations: 'disabled', path: test.info().outputPath('history-detail-dark-narrow.png') });
      await detail.getByRole('button', { name: 'Close this dialog', exact: true }).click();
      await expect(detail).toBeHidden();
      await drawer.screenshot({ animations: 'disabled', path: test.info().outputPath('history-list-dark-narrow.png') });
      if (timezoneId === 'Asia/Shanghai') await expect(drawer).toHaveScreenshot('history-list-dark-narrow.png');
      expect(await drawer.locator('.history-table th').evaluateAll(headers =>
        new Set(headers.map(el => getComputedStyle(el).backgroundColor)).size === 1)).toBe(true);
      await drawer.getByRole('button', { name: '筛选历史时间', exact: true }).click();
      await timeFilter.getByPlaceholder('开始日期（北京时间）').click();
      const calendar = timeFilter.locator('.el-picker-panel:visible');
      await expect(calendar).toBeVisible();
      const calendarBox = await calendar.boundingBox();
      expect(calendarBox!.x).toBeGreaterThanOrEqual(0);
      expect(calendarBox!.x + calendarBox!.width).toBeLessThanOrEqual(700);
      await timeFilter.getByPlaceholder('开始日期（北京时间）').press('Escape');
      await expect(timeFilter).toBeHidden(); await expect(drawer).toBeVisible();
      await drawer.getByRole('button', { name: '筛选历史归属', exact: true }).click();
      const contextBox = await contextFilter.boundingBox();
      expect(contextBox!.x).toBeGreaterThanOrEqual(0);
      expect(contextBox!.x + contextBox!.width).toBeLessThanOrEqual(700);
      if (timezoneId === 'Asia/Shanghai') await expect(drawer).toHaveScreenshot('history-context-filter-dark-narrow.png');
      await drawer.getByRole('heading', { name: '查询历史', exact: true }).click();
      await expect(contextFilter).toBeHidden();
      await page.setViewportSize({ width: 1440, height: 900 });
      await drawer.locator('.el-table__row').first().click();
      await expect(detail).toBeVisible();
      await detail.getByRole('button', { name: '载入新查询', exact: true }).click();
      await expect(detail).toBeHidden(); await expect(drawer).toBeHidden();
      await expect(page.locator('.monaco-editor .view-lines')).toContainText('history_marker');
      await expect(page.locator('.connection-pill input')).toHaveValue('DEV / 本地开发库');
    });
  });
}


test("toggles rainbow brackets in the SQL editor", async ({ page }) => {
  const colored = page.locator(".monaco-editor .view-lines [class*='bracket-highlighting-']");
  const sql = "SELECT (1 + [2 * {3}]),\n  '([{}])', /* ([{}]) */ (4); -- ([{}])";
  await replaceSql(page, sql);
  await expect(colored).toHaveCount(0);
  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  const settings = page.getByRole("dialog", { name: "设置", exact: true });
  const toggle = settings.getByRole("switch", { name: "彩虹括号", exact: true });
  await expect(toggle).not.toBeChecked();
  await settings.locator('.el-switch:has(input[aria-label="彩虹括号"])').click();
  await expect(toggle).toBeChecked();
  await settings.getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect(colored).toHaveCount(8);
  const colors = await colored.evaluateAll(nodes => nodes.map(node => getComputedStyle(node).color));
  expect(new Set(colors).size).toBe(3);
  expect(colors[0]).toBe(colors[5]);
  expect(colors[1]).toBe(colors[4]);
  expect(colors[2]).toBe(colors[3]);
  await page.locator('button[aria-label="切换界面主题"]').click();
  await expect(colored).toHaveCount(8);
  await replaceSql(page, "SELECT (\n (1 + (2))\n);");
  await expect(colored).toHaveCount(6);
  await expect(page.locator(".monaco-editor [class*='bracket-indent-guide']")).toHaveCount(0);
  await page.locator('button[aria-label="新建查询"]').click();
  await replaceSql(page, "SELECT ((5));");
  await expect(colored).toHaveCount(4);
  await page.locator(".editor-tabs .el-tabs__item").filter({ hasText: "查询 1" }).click();
  await expect(colored).toHaveCount(6);
  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  await expect(toggle).toBeChecked();
  await settings.locator('.el-switch:has(input[aria-label="彩虹括号"])').click();
  await settings.getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect(colored).toHaveCount(0);
});

for (const reducedMotion of [false, true]) {
  test(`single record view transition round trips (reduced=${reducedMotion})`, async ({ page }, testInfo) => {
    await page.emulateMedia({ reducedMotion: reducedMotion ? "reduce" : "no-preference" });
    await connectMock(page);
    await page.locator(".monaco-editor .view-lines").click();
    await page.keyboard.insertText("select * from sample");
    await page.getByRole("button", { name: "执行", exact: true }).click();
    const host = page.locator(".table-host");
    await host.locator('[data-grid-row="0"][data-grid-column="0"]').click();
    const bounds = await host.boundingBox();
    for (let round = 0; round < 3; round++) {
      await page.getByRole("button", { name: "单个记录查看", exact: true }).click();
      await expect(host.locator(".record-view--detail")).toBeVisible();
      await expect(host.locator(".record-view--grid")).toHaveCount(0);
      await expect(host.locator(".record-view--detail")).not.toHaveAttribute("inert", "");
      expect(await host.boundingBox()).toEqual(bounds);
      const duration = await host.locator(".record-view--detail").evaluate(el => {
        el.classList.add("record-view-enter-active");
        const value = getComputedStyle(el).transitionDuration;
        el.classList.remove("record-view-enter-active");
        return value;
      });
      expect(duration).toBe(reducedMotion ? "0s" : "0.25s, 0.25s");
      await page.getByRole("button", { name: "返回结果表格", exact: true }).click();
      await expect(host.locator(".record-view--detail")).toHaveCount(0);
      await expect(host.locator(".record-view--grid")).not.toHaveAttribute("inert", "");
      await expect(host.locator('[data-grid-row="0"][data-grid-column="0"]')).toHaveClass(/selected/);
      expect(await host.boundingBox()).toEqual(bounds);
    }
    await page.screenshot({ path: testInfo.outputPath("record-round-trip.png") });
  });
}

test("multi-cell paste stages a rectangle, undoes it together and preserves input editing", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await connectMock(page); await dismissCompletionSchemaDialog(page);
  await page.getByRole("navigation", { name: "工作区工具导航" }).getByRole("button", { name: "连接管理", exact: true }).click();
  await replaceSql(page, "select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  const cell = (row: number, column: number) => page.locator(`.result-cell[data-grid-row="${row}"][data-grid-column="${column}"]`);
  await cell(0, 0).click();
  await page.evaluate(() => navigator.clipboard.writeText("101\tPaste A\n102\tPaste B"));
  await page.keyboard.press("ControlOrMeta+V");
  await expect(cell(0, 0)).toHaveText("101"); await expect(cell(1, 1)).toHaveText("Paste B");
  await expect(page.locator(".result-cell-pending")).toHaveCount(4);
  await expect(page.locator(".table-host")).toBeFocused();
  await page.getByRole("button", { name: "撤销结果草稿", exact: true }).click();
  await expect(cell(0, 0)).toHaveText("1"); await expect(cell(1, 1)).toHaveText("Apple Studio 2 ✨");
  await expect(page.locator(".result-cell-pending")).toHaveCount(0);
  await cell(0, 1).click();
  await page.evaluate(() => navigator.clipboard.writeText("Column A\nColumn B")); await page.keyboard.press("ControlOrMeta+V");
  await expect(cell(0, 1)).toHaveText("Column A"); await expect(cell(1, 1)).toHaveText("Column B");
  await cell(0, 1).dblclick();
  const input = page.getByRole("textbox", { name: "编辑结果值", exact: true });
  await input.fill("Native"); await page.evaluate(() => navigator.clipboard.writeText(" text"));
  await input.press("ControlOrMeta+V"); await expect(input).toHaveValue("Native text");
  await input.press("Enter");
  await page.getByRole("button", { name: "应用更改", exact: true }).click();
  await expect(page.locator(".result-cell-posted")).toHaveCount(2);
  await expect(page.getByRole("button", { name: "撤销结果草稿", exact: true })).toBeDisabled();
});

test("multi-cell paste previews a custom separator, cancels and supports raw fill", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await connectMock(page); await dismissCompletionSchemaDialog(page);
  await page.getByRole("navigation", { name: "工作区工具导航" }).getByRole("button", { name: "连接管理", exact: true }).click();
  await replaceSql(page, "select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  const cell = (row: number, column: number) => page.locator(`.result-cell[data-grid-row="${row}"][data-grid-column="${column}"]`);
  await cell(0, 0).click(); await page.keyboard.press("Shift+ArrowRight"); await page.keyboard.press("Shift+ArrowDown");
  await page.evaluate(() => navigator.clipboard.writeText("201||Custom A\n202||Custom B"));
  await page.keyboard.press("ControlOrMeta+V");
  const popup = page.getByRole("dialog", { name: "粘贴选项", exact: true }); await expect(popup).toBeVisible();
  await popup.getByRole("textbox", { name: "粘贴分隔符" }).fill("||");
  await popup.getByRole("button", { name: "预览", exact: true }).click();
  await expect(popup).toContainText("将新增 0 行"); await expect(cell(0, 0)).toHaveText("1");
  await popup.getByRole("button", { name: "取消", exact: true }).click(); await expect(page.locator(".table-host")).toBeFocused();
  await page.keyboard.press("ControlOrMeta+V"); await popup.getByRole("textbox", { name: "粘贴分隔符" }).fill("||");
  await popup.getByRole("button", { name: "确认", exact: true }).click();
  await expect(cell(0, 1)).toHaveText("Custom A"); await expect(cell(1, 1)).toHaveText("Custom B");
  await page.evaluate(() => navigator.clipboard.writeText("same")); await page.keyboard.press("ControlOrMeta+V");
  await popup.getByRole("combobox", { name: "粘贴方式" }).selectOption("raw");
  await popup.getByRole("button", { name: "确认", exact: true }).click();
  await expect(cell(0, 0)).toHaveText("same"); await expect(cell(1, 1)).toHaveText("same");
  await page.getByRole("button", { name: "撤销结果草稿", exact: true }).click(); await expect(cell(0, 1)).toHaveText("Custom A");
  await cell(0, 1).click({ button: "right" });
  await page.getByRole("menuitem", { name: "按分隔符粘贴…", exact: true }).click();
  await expect(popup).toBeVisible(); await popup.press("Escape");
});

test("multi-cell paste keeps typed NULL on a native internal copy and rejects overflow", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await connectMock(page); await dismissCompletionSchemaDialog(page);
  await page.getByRole("navigation", { name: "工作区工具导航" }).getByRole("button", { name: "连接管理", exact: true }).click();
  await replaceSql(page, "select id, name from sample for update");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  const cell = (row: number, column: number) => page.locator(`.result-cell[data-grid-row="${row}"][data-grid-column="${column}"]`);
  await cell(0, 1).click({ button: "right" });
  await page.getByRole("menuitem", { name: "设置为 NULL", exact: true }).click();
  await cell(0, 1).click(); await page.keyboard.press("ControlOrMeta+C");
  const html = await page.evaluate(async () => {
    const item = (await navigator.clipboard.read())[0]; return (await item.getType("text/html")).text();
  });
  expect(html).toContain("data-dbstudio-grid");
  await cell(1, 1).click(); await page.keyboard.press("ControlOrMeta+V");
  await cell(1, 1).dblclick(); await expect(page.getByRole("textbox", { name: "编辑结果值" })).toHaveValue("");
  await page.getByRole("textbox", { name: "编辑结果值" }).press("Escape");
  await cell(0, 1).click(); await page.evaluate(() => navigator.clipboard.writeText("a\tb")); await page.keyboard.press("ControlOrMeta+V");
  await expect(page.getByText("第 1 行、第 3 列超出当前展示列范围，请缩小范围", { exact: true })).toBeVisible();
  await expect(cell(0, 0)).toHaveText("1");
});

test("paste expansion keeps CLOB drafts complete, adds missing rows and defers not-null checks", async ({ page, context }) => {
  test.setTimeout(60_000);
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await connectMock(page); await dismissCompletionSchemaDialog(page);
  await page.getByRole("navigation", { name: "工作区工具导航" }).getByRole("button", { name: "连接管理", exact: true }).click();
  await replaceSql(page, "select clob_result for update"); await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  const cell = (row: number, column: number) => page.locator(`.result-cell[data-grid-row="${row}"][data-grid-column="${column}"]`);
  const full = "完整 CLOB 文本".repeat(1200) + "\nCLOB tail";
  await cell(0, 2).click(); await page.evaluate(value => navigator.clipboard.writeText('"' + value + '"'), full);
  await page.keyboard.press("ControlOrMeta+V"); await expect(cell(0, 2)).toHaveText(full);
  await cell(0, 2).dblclick(); const dialog = page.getByRole("dialog", { name: "CLOB · payload", exact: true });
  await expect(dialog.getByRole("textbox")).toHaveValue(full);
  await dialog.getByRole("textbox").fill(full + " changed"); await dialog.getByRole("button", { name: "保存草稿", exact: true }).click();
  await expect(cell(0, 2)).toHaveText(full + " changed");
  await cell(2, 2).click(); await page.evaluate(() => navigator.clipboard.writeText("third\nfourth\nfifth"));
  await page.keyboard.press("ControlOrMeta+V"); await expect(cell(4, 2)).toHaveText("fifth");
  await expect(page.locator(".result-row-inserted")).toHaveCount(2);
  await expect(page.locator(".result-cell.selected")).toHaveCount(3);
  await page.getByRole("button", { name: "撤销结果草稿", exact: true }).click();
  await expect(page.locator(".result-row-inserted")).toHaveCount(0); await expect(cell(2, 2)).toHaveText("CLOB preview 3");
  await expect(cell(0, 2)).toHaveText(full + " changed");
  await cell(0, 0).click();
  const html = gridClipboardHtml({ version: 1, rectangular: true, rows: [[null]] });
  await page.evaluate(async value => navigator.clipboard.write([new ClipboardItem({
    "text/plain": new Blob(["NULL"], { type: "text/plain" }), "text/html": new Blob([value], { type: "text/html" })
  })]), html);
  await page.keyboard.press("ControlOrMeta+V"); await expect(cell(0, 0)).toHaveText("NULL");
  await page.getByRole("button", { name: "应用更改", exact: true }).click();
  await expect(page.getByText("字段 id 不允许为空", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "撤销结果草稿", exact: true })).toBeEnabled();
  await cell(0, 0).dblclick(); const input = page.getByRole("textbox", { name: "编辑结果值", exact: true });
  await input.fill("1"); await input.press("Enter"); await page.getByRole("button", { name: "应用更改", exact: true }).click();
  await expect(page.getByRole("button", { name: "应用更改", exact: true })).toBeDisabled();
  await expect(cell(0, 2)).toHaveText(full + " changed");
});

test("paste expansion previews five final rows and all 120 columns without creating rows", async ({ page, context }) => {
  test.setTimeout(60_000);
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await connectMock(page); await dismissCompletionSchemaDialog(page);
  await page.getByRole("navigation", { name: "工作区工具导航" }).getByRole("button", { name: "连接管理", exact: true }).click();
  await replaceSql(page, "select wide_result_120 for update"); await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  await page.locator('.result-cell[data-grid-row="0"][data-grid-column="0"]').click();
  await page.keyboard.press("Shift+ArrowRight");
  const text = Array.from({ length: 8 }, (_, row) => Array.from({ length: 120 }, (_, col) => `B${row}_${col}`).join("||")).join("\n");
  await page.evaluate(value => navigator.clipboard.writeText(value), text); await page.keyboard.press("ControlOrMeta+V");
  const popup = page.getByRole("dialog", { name: "粘贴选项", exact: true });
  await popup.getByRole("textbox", { name: "粘贴分隔符" }).fill("||"); await popup.getByRole("button", { name: "预览", exact: true }).click();
  await expect(popup).toContainText("仅预览前 5 行，共 8 行"); await expect(popup.locator("tbody tr")).toHaveCount(5);
  await expect(popup.getByRole("table")).toHaveAttribute("aria-colcount", "121");
  await expect(popup).not.toContainText("→"); await expect(popup).not.toContainText("实际变化");
  await expect(popup).not.toContainText("R1 C2");
  await popup.locator(".paste-preview-scroll").evaluate(element => { element.scrollLeft = element.scrollWidth; });
  await expect(popup.getByRole("columnheader", { name: /column_120/ })).toBeVisible();
  await expect(popup.getByRole("cell", { name: "B4_119", exact: true })).toBeVisible();
  await expectPasteActionsReachable(page);
  await expect(page.locator(".result-cell-pending")).toHaveCount(0); await expect(page.locator(".result-row-inserted")).toHaveCount(0);
  await popup.getByRole("button", { name: "取消", exact: true }).click();
});

async function expectPasteActionsReachable(page: Page): Promise<void> {
  const popup = page.getByRole("dialog", { name: "粘贴选项", exact: true });
  await expect.poll(() => popup.evaluate(element => {
    const rect = element.getBoundingClientRect(); const viewport = window.visualViewport;
    const left = (viewport?.offsetLeft ?? 0) + 12; const top = (viewport?.offsetTop ?? 0) + 12;
    const right = left + (viewport?.width ?? innerWidth) - 24;
    const bottom = top + (viewport?.height ?? innerHeight) - 24;
    return rect.left >= left - 1 && rect.top >= top - 1 && rect.right <= right + 1 && rect.bottom <= bottom + 1
      && [...element.querySelectorAll(".paste-actions button")].every(button => {
        const bounds = button.getBoundingClientRect();
        const hit = document.elementFromPoint(bounds.left + bounds.width / 2, bounds.top + bounds.height / 2);
        return bounds.top >= top && bounds.bottom <= bottom + 1 && !!hit && button.contains(hit);
      });
  })).toBe(true);
}

for (const viewport of [{ width: 1440, height: 900 }, { width: 1024, height: 640 }, { width: 546, height: 664 }]) {
  test(`paste preview keeps actions clickable at viewport edges ${viewport.width}x${viewport.height}`, async ({ page, context }) => {
    test.setTimeout(60_000);
    await context.grantPermissions(["clipboard-read", "clipboard-write"]);
    await page.setViewportSize(viewport);
    await connectMock(page); await dismissCompletionSchemaDialog(page);
    await page.getByRole("navigation", { name: "工作区工具导航" }).getByRole("button", { name: "连接管理", exact: true }).click();
    await replaceSql(page, "select wide_result_120 for update"); await page.getByRole("button", { name: "执行", exact: true }).click();
    await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
    const text = Array.from({ length: 50 }, (_, row) => Array.from({ length: 7 }, (_, column) =>
      `数据${row + 1}_${column + 1}这是较长的字段内容用于复现预览高度变化`.repeat(3)).join(",")).join("\n");
    const points = await page.locator(".result-cell").evaluateAll(elements => {
      const viewport = elements[0].closest(".result-virtual-grid__viewport")!.getBoundingClientRect();
      const visible = elements.filter(element => {
        const rect = element.getBoundingClientRect();
        return rect.top >= viewport.top && rect.bottom <= viewport.bottom
          && rect.left >= viewport.left + 34 && rect.right <= viewport.right;
      }) as HTMLElement[];
      return [visible[0], visible.at(-1)!].map(element => ({ row: element.dataset.gridRow!, column: element.dataset.gridColumn! }));
    });
    for (const [index, point] of points.entries()) {
      const cell = page.locator(`.result-cell[data-grid-row="${point.row}"][data-grid-column="${point.column}"]`);
      await cell.click(); await page.keyboard.press("Shift+ArrowRight");
      await page.evaluate(value => navigator.clipboard.writeText(value), text); await page.keyboard.press("ControlOrMeta+V");
      const popup = page.getByRole("dialog", { name: "粘贴选项", exact: true });
      await expectPasteActionsReachable(page);
      await popup.getByRole("textbox", { name: "粘贴分隔符" }).fill(",");
      await popup.getByRole("button", { name: "预览", exact: true }).click();
      await expect(popup).toContainText("仅预览前 5 行，共 50 行"); await expectPasteActionsReachable(page);
      await popup.locator(".paste-preview-scroll").evaluate(element => { element.scrollTop = element.scrollHeight; });
      await expectPasteActionsReachable(page);
      if (index === 0) {
        await popup.press("Escape"); await expect(page.locator(".table-host")).toBeFocused();
        await expect(page.locator(".result-cell-pending")).toHaveCount(0);
      } else {
        await popup.getByRole("button", { name: "确认", exact: true }).click();
        await expect(popup).toBeHidden(); await expect(cell).toHaveText(text.split("\n")[0].split(",")[0]);
        await expect(page.locator(".table-host")).toBeFocused();
        await expect(page.getByRole("button", { name: "撤销结果草稿", exact: true })).toBeEnabled();
      }
    }
  });
}

test("paste preview keeps its footer during resizing and validation errors", async ({ page, context }) => {
  test.setTimeout(60_000);
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await connectMock(page); await dismissCompletionSchemaDialog(page);
  await page.getByRole("navigation", { name: "工作区工具导航" }).getByRole("button", { name: "连接管理", exact: true }).click();
  await replaceSql(page, "select wide_result_120 for update"); await page.getByRole("button", { name: "执行", exact: true }).click();
  await page.getByRole("button", { name: "切换结果编辑模式", exact: true }).click();
  await page.locator('.result-cell[data-grid-row="0"][data-grid-column="0"]').click(); await page.keyboard.press("Shift+ArrowRight");
  const text = Array.from({ length: 6 }, () => Array.from({ length: 120 }, () => "长文本".repeat(100)).join("||")).join("\n");
  await page.evaluate(value => navigator.clipboard.writeText(value), text); await page.keyboard.press("ControlOrMeta+V");
  const popup = page.getByRole("dialog", { name: "粘贴选项", exact: true });
  await popup.getByRole("textbox", { name: "粘贴分隔符" }).fill("||"); await popup.getByRole("button", { name: "预览", exact: true }).click();
  await expectPasteActionsReachable(page);
  await page.setViewportSize({ width: 546, height: 420 }); await expectPasteActionsReachable(page);
  expect(await popup.locator(".paste-body").evaluate(element => element.scrollHeight > element.clientHeight)).toBe(true);
  await popup.locator(".paste-preview-scroll").evaluate(element => { element.scrollLeft = element.scrollWidth; });
  await expect(popup.getByRole("columnheader", { name: /column_120/ })).toBeVisible(); await expectPasteActionsReachable(page);
  await popup.getByRole("textbox", { name: "粘贴分隔符" }).fill("长");
  await expect(popup.getByRole("table")).toHaveCount(0);
  await popup.getByRole("button", { name: "确认", exact: true }).click();
  await expect(popup.getByRole("alert")).toBeVisible(); await expectPasteActionsReachable(page);
  await expect(page.locator(".result-cell-pending")).toHaveCount(0);
  await popup.getByRole("button", { name: "取消", exact: true }).click(); await expect(page.locator(".table-host")).toBeFocused();
});

async function openFileMenuFixture(page: Page): Promise<void> {
  await page.evaluate(async () => {
    const path = '/src/bridge/rpc.ts';
    const { rpc } = await import(/* @vite-ignore */ path);
    const original = rpc.request.bind(rpc);
    rpc.request = async (type: string, ...args: unknown[]) => {
      if (type === 'files.roots') return [{ id: 'menu-root', name: '菜单测试', directory: '/scripts', online: true, extensions: [] }];
      if (type === 'files.read') { const entry = args[0] as { rootId: string; path: string }; return { content: 'select 1;', reference: { ...entry, identity: `/scripts/${entry.path}`, writable: true, version: '1' } }; }
      if (type === 'files.list') return [{ name: 'a.sql', path: 'a.sql', directory: false }, { name: 'b.sql', path: 'b.sql', directory: false }];
      return original(type, ...args);
    };
  });
  await page.getByRole('button', { name: '文件管理', exact: true }).click();
  await page.locator('[data-file-key="menu-root:"]').click();
  await expect(page.locator('[data-file-key="menu-root:a.sql"]')).toBeVisible();
}

test('file manager replaces context menus and keeps commands tied to their target', async ({ page }) => {
  await openFileMenuFixture(page);
  const menu = page.locator('.file-manager-menu');
  const file = page.locator('[data-file-key="menu-root:a.sql"]');
  for (const target of [file.locator('span').last(), file.locator('svg'), file.locator('..'), page.locator('[data-file-key="menu-root:b.sql"]')]) {
    await target.evaluate(element => element.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, button: 2, clientX: 400, clientY: 200 })));
    await expect(menu).toHaveCount(1);
    await expect(menu.getByRole('menuitem', { name: '打开', exact: true })).toBeEnabled();
    await expect(page.locator('.el-tree-node.is-current')).toContainText(/[ab]\.sql/);
  }
  await menu.getByRole('menuitem', { name: '打开', exact: true }).click();
  await expect(page.getByRole('tab', { name: 'b.sql', exact: true })).toBeVisible();
  await expect(menu).toHaveCount(0);
  await file.click({ button: 'right' });
  await page.getByRole('button', { name: '文件操作菜单', exact: true }).click();
  await expect(menu).toHaveCount(1);
  await expect(menu.getByText('排序', { exact: true })).toBeVisible();
  await page.locator('.file-tree-region').click({ button: 'right', position: { x: 12, y: 200 } });
  await expect(menu.getByRole('menuitem')).toHaveText(['全部展开', '全部折叠', '刷新']);
  await page.keyboard.press('Escape');
  await expect(menu).toHaveCount(0);
  await file.evaluate(element => element.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, button: 2, clientX: 1438, clientY: 898 })));
  await expect(menu).toBeVisible();
  const bounds = (await menu.boundingBox())!;
  expect(bounds.x + bounds.width).toBeLessThanOrEqual(1440);
  expect(bounds.y + bounds.height).toBeLessThanOrEqual(900);
  await page.locator('.file-manager-search input').click();
  await expect(menu).toHaveCount(0);
  await file.click({ button: 'right' });
  await page.locator('.file-tree-region').dispatchEvent('scroll');
  await expect(menu).toHaveCount(0);
  await file.click({ button: 'right' });
  await page.setViewportSize({ width: 1000, height: 700 });
  await expect(menu).toHaveCount(0);
  await file.click({ button: 'right' });
  await page.getByRole('button', { name: '数据库对象', exact: true }).click();
  await expect(menu).toHaveCount(0);
});

for (const theme of ['light', 'dark'] as const) {
  test(`file manager sorting uses one side submenu with keyboard navigation in ${theme}`, async ({ page }, testInfo) => {
    await page.setViewportSize({ width: 640, height: 700 });
    await openFileMenuFixture(page);
    await page.evaluate(async theme => {
      const path = '/src/stores/app.ts';
      (await import(/* @vite-ignore */ path)).useAppStore().setThemePreference(theme);
    }, theme);
    const trigger = page.getByRole('button', { name: '文件操作菜单', exact: true });
    const menu = page.locator('.file-manager-menu');
    const popup = page.locator('.el-popper.file-manager-sort-popup:visible');
    await trigger.click();
    await expect(menu).toBeVisible();
    await page.keyboard.press('End');
    await page.keyboard.press('ArrowRight');
    await expect(popup).toBeVisible();
    await expect(popup.getByRole('menuitemradio')).toHaveText(['名称✓', '修改时间', '创建时间', '文件类型', '升序✓', '降序']);
    await expect(popup.getByRole('menuitemradio').first()).toBeFocused();
    await page.keyboard.press('ArrowDown');
    await page.keyboard.press('Enter');
    await expect(menu).toHaveCount(0);
    await expect(trigger).toBeFocused();
    await trigger.click();
    await menu.getByText('排序', { exact: true }).hover();
    await expect(popup.getByRole('menuitemradio', { name: '修改时间' })).toHaveAttribute('aria-checked', 'true');
    await popup.getByRole('menuitemradio', { name: '降序' }).click();
    await trigger.click();
    await page.keyboard.press('End'); await page.keyboard.press('ArrowRight');
    await expect(popup.getByRole('menuitemradio', { name: '降序' })).toHaveAttribute('aria-checked', 'true');
    const bounds = (await popup.boundingBox())!;
    expect(bounds.x).toBeGreaterThanOrEqual(0); expect(bounds.x + bounds.width).toBeLessThanOrEqual(640);
    expect(bounds.y).toBeGreaterThanOrEqual(0); expect(bounds.y + bounds.height).toBeLessThanOrEqual(700);
    await expect(popup.locator('.el-sub-menu')).toHaveCount(0);
    const saved = await page.evaluate(async () => {
      const path = '/src/bridge/rpc.ts';
      return (await (await import(/* @vite-ignore */ path)).rpc.request('app.bootstrap')).settings;
    });
    expect(saved['files.sortField']).toBe('modifiedAt'); expect(saved['files.sortDirection']).toBe('desc');
    await page.screenshot({ path: testInfo.outputPath(`file-sort-${theme}.png`), animations: 'disabled' });
    await page.keyboard.press('Escape');
    await expect(menu).toBeVisible();
    await expect(menu.locator('.el-sub-menu__title')).toBeFocused();
    await page.keyboard.press('ArrowRight');
    await expect(popup.getByRole('menuitemradio').first()).toBeFocused();
    await page.keyboard.press('ArrowLeft');
    await expect(popup).toHaveCount(0);
    await expect(menu.locator('.el-sub-menu__title')).toBeFocused();
    await page.keyboard.press('Escape'); await expect(menu).toHaveCount(0);
  });
}

test('result grid stays bounded with long values and rapid vertical scrolling under CPU throttling', async ({ page, context }) => {
  test.setTimeout(90_000);
  const value = '低配置设备长文本🙂'.repeat(1_000) + '完整内容末尾';
  await seedValuePreviews(page, Array.from({ length: 1000 }, (_, i) => `${i}:${value}`));
  const session = await context.newCDPSession(page);
  await session.send('Emulation.setCPUThrottlingRate', { rate: 6 });
  try {
    const grid = page.locator('.record-view--grid .result-virtual-grid');
    const viewport = grid.locator('.result-virtual-grid__viewport');
    for (const row of [850, 200, 700, 0]) {
      await viewport.evaluate((element, row) => { element.scrollTop = row * 32; }, row);
      await expect(grid.locator(`[data-grid-row="${row}"][data-grid-column="1"]`)).toContainText(`${row}:`);
      const sizes = await grid.locator('[role="cell"]').evaluateAll(cells => ({ count: cells.length,
        maxText: Math.max(...cells.map(cell => cell.textContent!.length)),
        maxTitle: Math.max(...cells.map(cell => (cell.getAttribute('title') ?? '').length)) }));
      expect(sizes.count).toBeLessThanOrEqual(800);
      expect(sizes.maxText).toBeLessThanOrEqual(513);
      expect(sizes.maxTitle).toBeLessThanOrEqual(2049);
      await expect(grid).not.toHaveClass(/is-seeking/);
    }
    await grid.locator('[data-grid-row="0"][data-grid-column="1"]').dblclick();
    await expect(page.locator('.result-value-dialog .result-value-content')).toHaveText(`0:${value}`);
  } finally {
    await session.send('Emulation.setCPUThrottlingRate', { rate: 1 });
    await session.detach();
  }
});

test("help center covers every topic and preserves the active query", async ({ page }, testInfo) => {
  test.setTimeout(60_000);
  const more = page.getByLabel("更多操作", { exact: true });
  const dialog = page.getByRole("dialog", { name: "帮助中心" });
  async function openHelp() {
    await more.hover();
    await page.getByRole("menuitem", { name: "帮助", exact: true }).click();
    await expect(dialog.getByRole("heading", { name: "工作空间", exact: true })).toBeVisible();
  }

  const version = dialog.getByRole("combobox", { name: "筛选功能版本" });
  const close = dialog.getByRole("button", { name: "关闭帮助中心" });
  async function checkHeader() {
    await expect.poll(async () => {
      const selectRect = await version.boundingBox();
      const closeRect = await close.boundingBox();
      if (!selectRect || !closeRect) return false;
      const centerDiff = Math.abs(selectRect.y + selectRect.height / 2 - closeRect.y - closeRect.height / 2);
      const gap = closeRect.x - selectRect.x - selectRect.width;
      return centerDiff < 1 && Math.abs(gap - 8) < 0.5;
    }).toBe(true);
  }
  await openHelp();
  await expect(dialog.getByRole("heading", { name: "帮助中心" })).toBeFocused();
  await page.keyboard.press("Tab");
  await expect(version).toBeFocused();
  await version.press("v");
  await expect(version).toHaveValue("v1.5.6");
  await version.selectOption("");
  await page.keyboard.press("Tab");
  await expect(close).toBeFocused();
  await checkHeader();
  await expect(dialog.locator("nav details")).toHaveCount(12);
  await dialog.screenshot({ path: testInfo.outputPath("help-workspace-light.png") });
  const sqlGenButton = dialog.getByRole("button", { name: "SQL 生成", exact: true });
  if (!(await sqlGenButton.isVisible())) {
    await dialog.locator("summary", { hasText: "结果集" }).click();
  }
  await sqlGenButton.click();
  await expect(dialog.locator("article li").last()).toContainText("v1.1.0");
  await expect(dialog.getByLabel("SQL 生成操作示意")).toContainText("复制为 SELECT 语句");
  const diagram = dialog.locator(".help-demo");
  async function frame(ms: number) {
    await diagram.evaluate((el, time) => {
      for (const animation of el.getAnimations({ subtree: true })) {
        animation.pause();
        animation.currentTime = time;
      }
    }, ms);
  }
  const opacity = (selector: string) => diagram.locator(selector).first()
    .evaluate(el => Number(getComputedStyle(el).opacity));
  await frame(480);
  expect(await opacity(".transient")).toBe(0);
  await frame(1800);
  expect(await opacity(".transient")).toBe(1);
  await frame(3200);
  expect(await opacity(".reveal")).toBe(1);
  await dialog.getByRole("button", { name: "列布局", exact: true }).click();
  const columnX = () => diagram.locator(".column-drag").evaluate(el =>
    new DOMMatrixReadOnly(getComputedStyle(el).transform).m41);
  await frame(480);
  expect(await columnX()).toBe(0);
  await frame(1900);
  expect(await columnX()).toBeGreaterThan(-84);
  expect(await columnX()).toBeLessThan(0);
  await frame(3200);
  expect(await columnX()).toBe(-84);
  await expect(diagram.locator(".column-drag")).toContainText("120");
  await dialog.getByRole("button", { name: "结果编辑", exact: true }).click();
  await frame(480);
  expect(await opacity(".reveal")).toBe(0);
  await frame(1800);
  expect(await opacity(".transient")).toBe(1);
  await frame(3200);
  expect(await opacity(".transient")).toBe(0);
  expect(await diagram.locator("g.reveal text").allTextContents()).toEqual(["1001", "1002", "120", "80"]);
  await page.emulateMedia({ reducedMotion: "reduce" });
  expect(await opacity(".reveal")).toBe(1);
  expect(await opacity(".pointer")).toBe(0);
  expect(await diagram.evaluate(el => el.getAnimations({ subtree: true }).length)).toBe(0);
  await page.emulateMedia({ reducedMotion: "no-preference" });
  await dialog.locator("summary", { hasText: "任务管理器" }).click();
  await dialog.getByRole("button", { name: "JVM 资源", exact: true }).click();
  await frame(480);
  expect(await opacity(".early")).toBe(0);
  await frame(1800);
  const dash = () => diagram.locator(".trace").first().evaluate(el => parseFloat(getComputedStyle(el).strokeDashoffset));
  expect(await dash()).toBeGreaterThan(0);
  expect(await dash()).toBeLessThan(1);
  await frame(3200);
  expect(await dash()).toBe(0);
  await dialog.getByRole("button", { name: "JDBC 会话", exact: true }).click();
  await frame(480);
  expect(await opacity(".reveal")).toBe(0);
  await frame(1800);
  expect(await diagram.locator(".pill").evaluate(el => getComputedStyle(el).fill))
    .not.toBe(await diagram.locator(".panel").evaluate(el => getComputedStyle(el).fill));
  await frame(3200);
  expect(await opacity(".reveal")).toBe(1);
  await page.keyboard.press("Escape");
  await expect(more).toBeFocused();

  await connectMock(page);
  await stageForUpdateDraft(page, "help-draft");
  const selected = page.locator(".result-cell.selected");
  await selected.first().waitFor();
  const selection = await selected.allTextContents();
  await page.getByRole("button", { name: "切换界面主题", exact: true }).click();
  await openHelp();
  await expect(diagram.locator(".panel").first()).toHaveCSS("fill", "rgb(37, 37, 40)");
  await page.setViewportSize({ width: 450, height: 680 });
  await page.addStyleTag({ content: "html { font-size: 22px !important; }" });
  const picker = dialog.getByRole("combobox", { name: "目录", exact: true });
  await expect(picker).toBeVisible();
  await checkHeader();
  await expect(version.locator("option")).toHaveText(["全部版本", "v1.5.6", "v1.5.4", "v1.5.3", "v1.5.1", "v1.5.0", "v1.1.1", "v1.1.0", "v1.0.0"]);
  for (const [release, title, topicVersion, step] of [
    ["v1.5.6", "数据导入导出", "v1.0.0", "后台异步执行"], ["v1.5.6", "通知中心", "v1.5.3", "进行中"],
    ["v1.5.4", "SQL 排版", "v1.0.0", "仙女棒图标"], ["v1.5.4", "数据导入导出", "v1.0.0", "重命名 Sheet"],
    ["v1.5.3", "复制格式", "v1.0.0", "按原文输出"], ["v1.5.3", "结果编辑", "v1.0.0", "SELECT a.field"],
    ["v1.5.3", "数据导入导出", "v1.0.0", "导出全部 CSV"],
    ["v1.5.1", "帮助中心", "v1.5.0", "查看新增功能"],
    ["v1.5.0", "结果编辑", "v1.0.0", "批量粘贴"], ["v1.5.0", "连接导入", "v1.0.0", "Navicat"],
    ["v1.1.1", "字段显示", "v1.0.0", "只展示选中字段"], ["v1.1.0", "SQL 生成", "v1.0.0", "SELECT"],
    ["v1.0.0", "SQL 生成", "v1.0.0", "IN 条件"],
  ]) {
    await version.selectOption(release);
    await picker.selectOption({ label: title });
    await expect(dialog.locator("article header")).toContainText(topicVersion);
    await expect(dialog.locator("li.matched").first()).toContainText(step);
    expect(await dialog.locator("article li:not(.matched)").count()).toBeGreaterThan(0);
  }
  await version.selectOption("v1.1.0");
  await expect(picker).toHaveValue("SQL 生成");
  await expect(picker.locator('option[value="执行计划"]')).toHaveCount(0);
  await version.selectOption("v1.1.1");
  await expect(picker.locator('option[value="执行计划"]')).toHaveCount(1);
  await expect(picker.locator('option[value="网格截图"]')).toHaveCount(0);
  await version.selectOption("v1.5.0");
  await expect(picker).not.toHaveValue("SQL 生成");
  await page.keyboard.press("Escape");
  await expect(dialog).toBeHidden();
  await page.setViewportSize({ width: 1440, height: 900 });
  await openHelp();
  await expect(version).toHaveValue("");
  await page.setViewportSize({ width: 450, height: 680 });
  await expect(dialog.locator("li.matched")).toHaveCount(0);
  const titles = await picker.locator("option").allTextContents();
  expect(titles).toHaveLength(64);
  expect(new Set(titles).size).toBe(titles.length);
  for (const title of titles) {
    await picker.selectOption({ label: title });
    await expect(dialog.locator("article h2")).toHaveText(title);
    expect(await dialog.locator("article li").count()).toBeGreaterThanOrEqual(2);
    await expect(dialog.getByLabel(title + "操作示意")).toBeAttached();
    await expect(diagram).toHaveClass(/playing/);
    expect(await diagram.evaluate(el => el.getAnimations({ subtree: true }).length)).toBeGreaterThan(2);
    expect(await dialog.locator("article").evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
  }
  for (const [title, entering, action, result] of [
    ["INSERT 可视化编辑", ".opening", ".transient", ".reveal"],
    ["执行计划", ".opening", ".plan-result", ".reveal"],
    ["定时刷新", ".opening", ".transient", ".reveal"],
    ["语法诊断", ".early", ".early", ".reveal"],
    ["快捷键", ".until-click", ".transient", ".reveal"],
    ["结果编辑", ".opening", ".paste-preview", ".reveal"],
  ]) {
    await picker.selectOption({ label: title });
    await frame(title === "快捷键" ? 480 : 1280);
    expect(await opacity(entering)).toBe(1);
    await frame(2100);
    expect(await opacity(action)).toBe(1);
    await frame(3200);
    expect(await opacity(result)).toBe(1);
  }
  await picker.selectOption({ label: "结果编辑" });
  await dialog.locator("article").evaluate(el => { el.scrollTop = el.scrollHeight; });
  await picker.selectOption({ label: "快速查看表结构" });
  expect(await dialog.locator("article").evaluate(el => el.scrollTop)).toBe(0);
  await frame(3200);
  await dialog.screenshot({ path: testInfo.outputPath("help-inspector-compact.png") });
  await page.keyboard.press("Escape");
  await expect(dialog).toBeHidden();
  expect(await selected.allTextContents()).toEqual(selection);
  await expect(page.locator(".result-cell-pending").filter({ hasText: "help-draft" })).toBeAttached();
  await expect(page.getByRole("button", { name: "提交事务", exact: true })).toBeEnabled();
  await expect(page.locator(".monaco-editor .view-lines").first()).toContainText("for update");
});
