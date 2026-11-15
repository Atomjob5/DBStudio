import { expect, test, type Page, type Locator } from "@playwright/test";
import { CURRENT_RELEASE, releaseNotesStorageKey } from "../src/releaseNotes";

async function setup(page: Page, count = 205, blocked = false) {
  await page.addInitScript((key) => localStorage.setItem(key, "1"), releaseNotesStorageKey(CURRENT_RELEASE.version));
  await page.goto("/?mock=1");
  const picker = page.getByRole("main", { name: "选择工作空间" });
  await expect(picker.or(page.locator(".connection-pill input"))).toBeVisible();
  if (await picker.isVisible()) {
    await page.getByRole("button", { name: "创建第一个工作空间" }).click();
    await page.getByPlaceholder("例如：订单系统开发").fill("导入测试");
    await page.getByRole("button", { name: "创建", exact: true }).click();
  }
  await page.evaluate(async ({ count, blocked }) => {
    const moduleUrl = "/src/bridge/rpc.ts";
    const { rpc } = await import(/* @vite-ignore */ moduleUrl);
    const originalRequest = rpc.request.bind(rpc);
    rpc.previewConnectionWorkbook = async () => ({ filename: "data-sources.json", rows: Array.from({ length: count }, (_, i) => ({
      rowId: `row-${i}`, profileId: crypto.randomUUID(), sourceRow: i + 1, sourceFormat: "dbeaver",
      sourceId: `mysql-${i}`, sourceFolder: i < 110 ? "订单" : "资金", sourceType: "prod",
      systemName: "", environmentName: "", name: `迁移库-${i}`, providerId: "mysql",
      settings: { host: `db-${i}.internal`, port: "3306", database: "orders", username: "reader", timeoutSeconds: "10" },
      createsSystem: false, createsEnvironment: false, operation: "create", matchedProfileId: "", matchedRevision: "",
      errors: ["系统不能为空", "环境不能为空"], warnings: [],
      issues: blocked ? [{ code: "SSH", severity: "error", message: "暂不支持迁移 SSH 配置" }] : [],
      password: "synthetic-secret", credentialStatus: "recovered", rememberPassword: true
    })), summary: {} });
    rpc.request = async (type: string, payload: unknown, timeout: number) => {
      if (type === "connection.import.commit") (window as any).__importPayload = payload;
      return originalRequest(type, payload, timeout);
    };
  }, { count, blocked });
  await page.locator('button[aria-label="新增或批量管理数据库链接"]').click();
  await page.getByRole("menuitem", { name: "批量导入链接" }).click();
  const dialog = page.getByRole("dialog", { name: "批量导入数据库链接", exact: true });
  await dialog.locator('input[type="file"]').setInputFiles({ name: "data-sources.json", mimeType: "application/json", buffer: Buffer.from("{}") });
  await expect(dialog.locator("button").filter({ hasText: "附加密码文件（可选）" })).toBeVisible();
  await dialog.getByRole("button", { name: "导入并预览" }).click();
  return dialog;
}

async function openUnassigned(page: Page, dialog: Locator, count: number) {
  await dialog.getByRole("button", { name: "更多导入操作" }).click();
  await page.getByRole("menuitem", { name: `归类未归类连接（${count}）` }).click();
}
async function selectCategory(page: Page, dialog: Locator, system = "核心系统", environment = "DEV") {
  const systemInput = dialog.getByRole("combobox", { name: "目标系统" });
  await systemInput.fill(system);
  await page.getByRole("option", { name: system, exact: true }).click();
  const envInput = dialog.getByRole("combobox", { name: "目标环境" });
  await envInput.fill(environment);
  await page.getByRole("option", { name: environment, exact: true }).click();
}

test("classifies filtered connections across pages, retains passwords and imports the final draft", async ({ page }) => {
  const dialog = await setup(page);
  await expect(dialog.getByRole("button", { name: "确认导入" })).toBeDisabled();
  expect(await dialog.locator('.el-table__body tr').count()).toBe(100);
  await expect(dialog.locator(".classification-actions")).toHaveCount(0);
  await dialog.getByRole("button", { name: "筛选", exact: true }).click();
  await dialog.getByText("全部来源文件夹", { exact: true }).click();
  await page.getByRole("option", { name: "订单", exact: true }).click();
  await dialog.locator('label[aria-label="选择当前页"]').click();
  await dialog.getByRole("button", { name: "选择全部筛选结果（110）" }).click();
  await expect(dialog.getByText("已选择 110 条", { exact: true })).toBeVisible();
  await dialog.getByRole("button", { name: "归类所选", exact: true }).click();
  await selectCategory(page, dialog);
  await dialog.getByRole("button", { name: "应用分类" }).click();
  await openUnassigned(page, dialog, 95);
  await selectCategory(page, dialog, "批量新系统", "SIT");
  await dialog.getByRole("button", { name: "应用分类" }).click();
  await expect(dialog.getByLabel("导入链接密码")).toHaveCount(0);
  await dialog.getByRole("button", { name: "详情", exact: true }).first().click();
  await dialog.getByRole("button", { name: "修改密码", exact: true }).click();
  await expect(dialog.getByLabel("导入链接密码").first()).toHaveValue("synthetic-secret");
  await dialog.getByRole("button", { name: "返回列表" }).click();
  await dialog.getByRole("button", { name: "上一步" }).click();
  await dialog.getByRole("button", { name: "导入并预览" }).click();
  await expect(dialog.getByRole("button", { name: "归类未归类连接" })).toHaveCount(0);
  await dialog.getByRole("button", { name: "更多导入操作" }).click();
  await page.getByRole("menuitem", { name: "批量测试连通性（可选）" }).click();
  await expect(dialog.getByRole("button", { name: "确认导入", exact: true })).toBeEnabled();
  await dialog.getByRole("button", { name: "确认导入", exact: true }).click();
  await expect(dialog).toBeHidden();
  await expect(page.getByText("导入完成：新增 205 个，更新 0 个连接", { exact: true })).toBeVisible();
  const payload = await page.evaluate(() => (window as any).__importPayload);
  expect(payload.rows).toHaveLength(205);
  expect(payload.rows.filter((row: any) => row.systemName === "核心系统")).toHaveLength(110);
  expect(payload.rows.filter((row: any) => row.systemName === "批量新系统")).toHaveLength(95);
  expect(payload.rows.every((row: any) => row.password === "synthetic-secret" && row.rememberPassword)).toBe(true);
});

test("keeps incompatible transport errors after editing and cancel does not commit", async ({ page }) => {
  const dialog = await setup(page, 1, true);
  await openUnassigned(page, dialog, 1);
  await selectCategory(page, dialog);
  await dialog.getByRole("button", { name: "应用分类" }).click();
  await expect(dialog.getByRole("button", { name: "确认导入", exact: true })).toBeDisabled();
  await dialog.getByRole("button", { name: "详情", exact: true }).click();
  await expect(dialog.getByRole("button", { name: "测试连通性（可选）" })).toBeDisabled();
  await expect(dialog.getByText("暂不支持迁移 SSH 配置", { exact: true })).toBeVisible();
  await dialog.getByRole("button", { name: "保存修改" }).click();
  await expect(dialog.getByRole("button", { name: "确认导入", exact: true })).toBeDisabled();
  await dialog.getByRole("button", { name: "取消", exact: true }).click();
  await expect(dialog).toBeHidden();
  expect(await page.evaluate(() => (window as any).__importPayload)).toBeUndefined();
});

for (const theme of ["light", "dark"] as const) {
  test(`keeps classification usable in ${theme} theme and narrow windows`, async ({ page }, testInfo) => {
    await page.setViewportSize({ width: 780, height: 900 });
    const dialog = await setup(page, 3);
    await page.evaluate((theme) => { document.documentElement.classList.toggle("dark", theme === "dark"); document.documentElement.dataset.theme = theme; }, theme);
    await openUnassigned(page, dialog, 3);
    await selectCategory(page, dialog, "新系统", "测试环境");
    const bounds = await dialog.boundingBox();
    expect(bounds!.x).toBeGreaterThanOrEqual(0); expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(781);
    await expect(dialog.getByRole("button", { name: "应用分类" })).toBeInViewport();
    await dialog.getByRole("button", { name: "应用分类" }).click();
    await expect(dialog.locator("thead th")).toHaveCount(4);
    expect(await dialog.locator(".el-table__body-wrapper").evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
    await expect(dialog.getByRole("button", { name: "确认导入" })).toBeInViewport();
    await page.screenshot({ path: testInfo.outputPath(`connection-import-${theme}-narrow.png`) });
  });
}
