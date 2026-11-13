import { expect, test, type Page } from "@playwright/test";
import { CURRENT_RELEASE, releaseNotesStorageKey } from "../src/releaseNotes";

async function openWorkspace(page: Page): Promise<void> {
  await page.addInitScript((key) => localStorage.setItem(key, "1"), releaseNotesStorageKey(CURRENT_RELEASE.version));
  await page.goto("/?mock=1");
  await page.getByRole("button", { name: "创建第一个工作空间" }).click();
  await page.getByPlaceholder("例如：订单系统开发").fill("回归测试");
  await page.getByRole("button", { name: "创建", exact: true }).click();
  await expect(page.locator(".connection-pill input")).toBeVisible();
}

async function connectMock(page: Page): Promise<void> {
  await page.locator(".connection-pill input").click();
  const dropdown = page.locator(".el-cascader__dropdown:visible");
  await dropdown.getByText("核心系统", { exact: true }).click();
  await dropdown.getByText("DEV", { exact: true }).click();
  await dropdown.getByText("本地开发库", { exact: true }).click();
  await dismissCompletionDialog(page);
}

async function dismissCompletionDialog(page: Page): Promise<void> {
  const dialog = page.getByRole("dialog", { name: "选择 SQL 补全 Schema", exact: true });
  await dialog.waitFor({ state: "visible", timeout: 2_000 }).catch(() => undefined);
  if (await dialog.isVisible()) await dialog.getByRole("button", { name: "取消", exact: true }).click();
}

async function replaceSql(page: Page, sql: string): Promise<void> {
  await page.locator(".monaco-editor .view-lines").click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText(sql);
}

test("copies a CLOB cell unchanged through toolbar, shortcut, menu and single-record view", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await openWorkspace(page);
  await connectMock(page);
  await replaceSql(page, "select clob_result");
  await page.getByRole("button", { name: "执行", exact: true }).click();
  const cell = page.locator('.record-view--grid .result-cell[data-grid-row="0"][data-grid-column="2"]');
  await expect(cell).toBeVisible();
  const value = '{"message":"a,b"}\n"quoted"\tC:\\tmp';
  await page.evaluate(async (text) => {
    const path = "/src/stores/query.ts";
    const store = (await import(path)).useQueryStore();
    const execution = Object.values(store.executions).find((entry: any) => entry.results.length) as any;
    store.updateCells(execution.editorId, 0, [{ rowIndex: 0, columnIndex: 2, value: text }]);
  }, value);
  await expect(cell).toContainText('"message"');

  await cell.click();
  await page.getByRole("button", { name: "复制选中单元格", exact: true }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(value);
  const formats = await page.evaluate(async () => (await navigator.clipboard.read())[0].types);
  expect(formats).toContain("text/html");

  await cell.click();
  await page.keyboard.press("ControlOrMeta+C");
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(value);
  await cell.click({ button: "right" });
  await page.locator(".result-data-context-menu").getByText("复制", { exact: true }).hover();
  await page.getByRole("menuitem", { name: "复制数据", exact: true }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(value);

  await cell.click();
  await page.locator('.record-view--grid .result-cell[data-grid-row="1"][data-grid-column="2"]')
    .click({ modifiers: ["Shift"] });
  await page.getByRole("button", { name: "复制选中单元格", exact: true }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toBe(`"${value.replace(/"/g, '""')}"\nCLOB preview 2`);

  await cell.click();
  await page.getByRole("button", { name: "单个记录查看", exact: true }).click();
  const detail = page.locator('.record-view--detail .result-cell[data-grid-row="2"][data-grid-column="1"]');
  await detail.click();
  await page.getByRole("button", { name: "复制单记录选区", exact: true }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(value);
});

test("shows and clears structure errors without a connection and with a mock connection", async ({ page }) => {
  await openWorkspace(page);
  await replaceSql(page, "select 'abc from dual;");
  await expect(page.locator(".squiggly-error")).toHaveCount(1);
  await replaceSql(page, "select 'abc' from dual;");
  await expect(page.locator(".squiggly-error")).toHaveCount(0);

  await connectMock(page);
  await replaceSql(page, "select 'broken from dual;");
  await expect(page.locator(".squiggly-error")).toHaveCount(1);
  await replaceSql(page, "select 'fixed' from dual;");
  await expect(page.locator(".squiggly-error")).toHaveCount(0);
  await page.getByRole("button", { name: "新建查询", exact: true }).click();
  await dismissCompletionDialog(page);
  await replaceSql(page, "select 'other from dual;");
  await expect(page.locator(".squiggly-error")).toHaveCount(1);
  await page.getByRole("tab", { name: /查询 1/ }).click();
  await expect(page.locator(".monaco-editor .view-lines")).toContainText("'fixed'");
  await expect(page.locator(".squiggly-error")).toHaveCount(0);
});
