import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
import { DEFAULT_SHORTCUT_BINDINGS, SHORTCUT_ACTIONS, serializeShortcutBindings } from "../../src/shortcuts";
import { CURRENT_RELEASE, releaseNotesStorageKey } from "../../src/releaseNotes";

async function readBindings(request: APIRequestContext) {
  const response = await request.get("/api/v1/settings");
  expect(response.status()).toBe(200);
  return JSON.parse((await response.json())["keyboard.shortcuts"]);
}

test("real backend defaults match every frontend shortcut action and accept the complete serialized map", async ({ request }) => {
  const defaults = await readBindings(request);
  expect(Object.keys(defaults).sort()).toEqual(SHORTCUT_ACTIONS.map(action => action.id).sort());
  expect(defaults).toEqual(DEFAULT_SHORTCUT_BINDINGS);
  const value = serializeShortcutBindings({ ...DEFAULT_SHORTCUT_BINDINGS, "file.newQuery": "F9" });
  const saved = await request.put("/api/v1/settings", { data: { key: "keyboard.shortcuts", value } });
  expect(saved.status(), await saved.text()).toBe(200);
  expect(await readBindings(request)).toEqual(JSON.parse(value));
  const rejected = await request.put("/api/v1/settings", { data: {
    key: "keyboard.shortcuts", value: JSON.stringify({ ...JSON.parse(value), "unknown.action": null })
  } });
  expect(rejected.status()).toBe(400);
  expect((await rejected.json()).code).toBe("INVALID_SETTING");
  expect(await readBindings(request)).toEqual(JSON.parse(value));
});

async function openShortcuts(page: Page) {
  await page.locator('button[aria-label="更多操作"]').click();
  await page.getByRole("menuitem", { name: "设置", exact: true }).click();
  await page.getByRole("button", { name: "配置快捷键", exact: true }).click();
  const drawer = page.locator(".shortcut-settings-drawer:visible");
  await expect(drawer).toBeVisible();
  await expect.poll(async () => (await drawer.boundingBox())?.x).toBe(920);
  return drawer;
}

async function saveShortcut(page: Page, action: () => Promise<void>) {
  const [saved] = await Promise.all([
    page.waitForResponse(response => response.url().endsWith("/api/v1/settings")
      && response.request().method() === "PUT" && response.request().postDataJSON().key === "keyboard.shortcuts"),
    action()
  ]);
  expect(saved.status(), await saved.text()).toBe(200);
  await expect(page.getByText("快捷键操作无效", { exact: true })).toHaveCount(0);
}

async function closeSettings(page: Page) {
  const shortcuts = page.locator(".shortcut-settings-drawer:visible");
  await shortcuts.getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect(shortcuts).toHaveCount(0);
  const settings = page.locator(".settings-drawer:visible");
  await settings.getByRole("button", { name: "Close this dialog", exact: true }).click();
  await expect(settings).toHaveCount(0);
}

async function reloadWorkspace(page: Page) {
  await page.reload();
  const picker = page.getByRole("main", { name: "选择工作空间" });
  const selector = page.locator(".connection-pill input");
  await expect(picker.or(selector)).toBeVisible();
  if (await picker.isVisible()) await picker.getByRole("button", { name: /快捷键真实后端回归/ }).click();
  const recovery = page.getByRole("dialog", { name: "似乎上次还有些东西遗漏了，是否要恢复？", exact: true });
  await expect(selector.or(recovery)).toBeVisible();
  if (await recovery.isVisible()) await recovery.getByRole("button", { name: "恢复上次内容", exact: true }).click();
  await expect(selector).toBeVisible();
}

test("records, reloads, executes, clears and resets shortcuts through the real settings API", async ({ page, request }, testInfo) => {
  const reset = await request.put("/api/v1/settings", { data: {
    key: "keyboard.shortcuts", value: serializeShortcutBindings(DEFAULT_SHORTCUT_BINDINGS)
  } });
  expect(reset.status()).toBe(200);
  await page.addInitScript(key => localStorage.setItem(key, "1"), releaseNotesStorageKey(CURRENT_RELEASE.version));
  await page.goto("/");
  await page.getByRole("button", { name: "新建空间", exact: true }).click();
  await page.getByPlaceholder("例如：订单系统开发").fill("快捷键真实后端回归");
  await page.getByRole("button", { name: "创建", exact: true }).click();
  await expect(page.locator(".connection-pill input")).toBeVisible();
  let drawer = await openShortcuts(page);
  for (const [label, key] of [["新建查询", "F9"], ["转换为in语句", "F10"]]) {
    const recorder = drawer.getByRole("button", { name: `录制${label}快捷键`, exact: true });
    await recorder.click();
    await saveShortcut(page, () => recorder.press(key));
    await expect(recorder).toHaveText(key);
  }
  await closeSettings(page);
  await reloadWorkspace(page);
  drawer = await openShortcuts(page);
  await expect(drawer.getByRole("button", { name: "录制新建查询快捷键", exact: true })).toHaveText("F9");
  await expect(drawer.getByRole("button", { name: "录制转换为in语句快捷键", exact: true })).toHaveText("F10");
  await page.screenshot({ path: testInfo.outputPath("shortcuts-saved.png") });
  await closeSettings(page);

  const count = await page.getByRole("tab").count();
  await page.locator(".monaco-editor .view-lines").click();
  await page.keyboard.press("F9");
  await expect(page.getByRole("tab")).toHaveCount(count + 1);
  await page.locator(".monaco-editor .view-lines").click();
  await page.keyboard.insertText("alpha\nbeta");
  await page.keyboard.press("ControlOrMeta+A");
  await page.keyboard.press("F10");
  await expect(page.locator(".monaco-editor .view-lines")).toHaveText("IN ('alpha', 'beta')");

  drawer = await openShortcuts(page);
  const row = drawer.locator(".shortcut-row").filter({ has: page.getByRole("button", { name: "录制转换为in语句快捷键", exact: true }) });
  await saveShortcut(page, () => row.getByRole("button", { name: "清除快捷键", exact: true }).click());
  expect((await readBindings(request))["editor.toInClause"]).toBeNull();
  const executeRow = drawer.locator(".shortcut-row").filter({ has: page.getByRole("button", { name: "录制执行当前语句快捷键", exact: true }) });
  await saveShortcut(page, () => executeRow.getByRole("button", { name: "清除快捷键", exact: true }).click());
  expect((await readBindings(request))["query.executeCurrent"]).toBeNull();
  await closeSettings(page);
  await reloadWorkspace(page);
  drawer = await openShortcuts(page);
  await expect(drawer.getByRole("button", { name: "录制执行当前语句快捷键", exact: true })).toHaveText("未设置");
  await expect(drawer.getByRole("button", { name: "录制转换为in语句快捷键", exact: true })).toHaveText("未设置");
  await saveShortcut(page, () => drawer.getByRole("button", { name: "恢复默认", exact: true }).click());
  expect(await readBindings(request)).toEqual(DEFAULT_SHORTCUT_BINDINGS);
  await closeSettings(page);
  await reloadWorkspace(page);
  drawer = await openShortcuts(page);
  await expect(drawer.getByRole("button", { name: "录制执行当前语句快捷键", exact: true })).toHaveText("F8");
  await expect(drawer.getByRole("button", { name: "录制新建查询快捷键", exact: true })).toHaveText("未设置");
  expect(await readBindings(request)).toEqual(DEFAULT_SHORTCUT_BINDINGS);
});
