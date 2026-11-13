import { expect, test, type Page, type Route } from "@playwright/test";
import { CURRENT_RELEASE, releaseNotesStorageKey } from "../src/releaseNotes";

test.use({ trace: "off" });

const origin = process.env.DBSTUDIO_ORACLE_E2E_ORIGIN;
const system = process.env.DBSTUDIO_ORACLE_E2E_SYSTEM;
const environment = process.env.DBSTUDIO_ORACLE_E2E_ENVIRONMENT;
const profile = process.env.DBSTUDIO_ORACLE_E2E_PROFILE;
const password = process.env.DBSTUDIO_ORACLE_E2E_PASSWORD;

async function editorText(page: Page): Promise<string> {
  await page.locator(".monaco-editor .view-lines").click();
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.press("ControlOrMeta+C");
  return page.evaluate(() => navigator.clipboard.readText());
}

test("Oracle formatter preserves comments and fragments in the full document and selection", async ({ page, context }) => {
  test.skip(!origin || !system || !environment || !profile, "需要隔离的真实 Oracle 后端和连接配置");
  test.setTimeout(60_000);
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: origin! });
  await page.addInitScript((key) => localStorage.setItem(key, "1"), releaseNotesStorageKey(CURRENT_RELEASE.version));
  await page.goto(origin!);
  await page.getByRole("button", { name: "新建空间", exact: true }).click();
  await page.getByPlaceholder("例如：订单系统开发").fill(`SQL 格式化回归 ${Date.now()}`);
  await page.getByRole("button", { name: "创建", exact: true }).click();
  await page.locator(".connection-pill input").click();
  const dropdown = page.locator(".el-cascader__dropdown:visible");
  await dropdown.getByText(system!, { exact: true }).click();
  await dropdown.getByText(environment!, { exact: true }).click();
  await dropdown.getByText(profile!, { exact: true }).click();
  const passwordDialog = page.getByRole("dialog", { name: "输入数据库密码", exact: true });
  const dialog = page.getByRole("dialog", { name: "选择 SQL 补全 Schema", exact: true });
  await passwordDialog.or(dialog).waitFor({ state: "visible", timeout: 3_000 }).catch(() => undefined);
  if (await passwordDialog.isVisible()) {
    if (!password) throw new Error("需要 DBSTUDIO_ORACLE_E2E_PASSWORD 以使用测试连接");
    await passwordDialog.getByRole("textbox").fill(password);
    await passwordDialog.getByRole("button", { name: "继续", exact: true }).click();
    const remember = page.getByRole("dialog", { name: "记住密码", exact: true });
    await remember.getByRole("button", { name: "仅本次使用", exact: true }).click();
    await dialog.waitFor({ state: "visible", timeout: 3_000 }).catch(() => undefined);
  }
  if (await dialog.isVisible()) await dialog.getByRole("button", { name: "取消", exact: true }).click();

  const source = "-- header\nselect /* keep inline */ q'[it's  text]' as Mixed, 2 /* two */ from dual; -- tail\n/* final */";
  const expected = "-- header\nselect /* keep inline */ q'[it's  text]' as Mixed, 2 /* two */\nfrom dual;\n-- tail\n/* final */";
  await page.locator(".monaco-editor .view-lines").click();
  await page.keyboard.insertText(source);
  await page.getByRole("button", { name: "格式化 SQL", exact: true }).click();
  await expect.poll(() => editorText(page)).toBe(expected);
  await page.keyboard.press("ControlOrMeta+Z");
  await expect.poll(() => editorText(page)).toBe(source);

  const twoStatements = "select 1 from dual;\nselect 2 from dual;";
  await page.keyboard.insertText(twoStatements);
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.press("ArrowLeft");
  await page.keyboard.press("Shift+End");
  await expect(page.getByRole("button", { name: "转换大写", exact: true })).toBeEnabled();
  await page.getByRole("button", { name: "格式化 SQL", exact: true }).click();
  await expect.poll(() => editorText(page)).toBe("select 1\nfrom dual;\nselect 2 from dual;");
  await page.keyboard.press("ControlOrMeta+Z");
  await expect.poll(() => editorText(page)).toBe(twoStatements);

  const invalid = "select 'broken from dual;";
  await page.keyboard.insertText(invalid);
  await page.getByRole("button", { name: "格式化 SQL", exact: true }).click();
  await expect(page.getByText("无法安全格式化当前 SQL，请检查字符串、注释或转义方式")).toBeVisible();
  await expect.poll(() => editorText(page)).toBe(invalid);

  const pending: Array<{ route: Route; version: number; finish: () => void }> = [];
  await page.route("**/sql/diagnostics", async (route) => {
    const version = route.request().postDataJSON().modelVersion as number;
    await new Promise<void>((finish) => pending.push({ route, version, finish }));
  });
  await page.keyboard.insertText("select 'broken from dual; -- delayed");
  await expect(page.locator(".squiggly-error")).toHaveCount(1);
  await expect.poll(() => pending.length).toBeGreaterThanOrEqual(1);
  const old = pending[0];
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.insertText("select 'fixed' from dual;");
  await expect(page.locator(".squiggly-error")).toHaveCount(0);
  const oldResponse = page.waitForResponse((response) => response.url().endsWith("/sql/diagnostics")
    && response.request().postDataJSON().modelVersion === old.version);
  await old.route.fulfill({ contentType: "application/json", body: JSON.stringify({
    modelVersion: old.version, providerId: "oracle", diagnostics: [{ code: "SQL_UNCLOSED_STRING",
      category: "syntax", severity: "error", message: "旧诊断", startOffset: 7, endOffset: 8 }],
  }) });
  old.finish();
  await oldResponse;
  await page.waitForTimeout(500);
  await expect(page.locator(".squiggly-error")).toHaveCount(0);
  for (const request of pending.slice(1)) {
    await request.route.abort().catch(() => undefined);
    request.finish();
  }
});
