<template>
  <el-dialog :close-icon="CloseIcon" :model-value="modelValue" title="批量导入数据库链接" width="min(1080px, 96vw)"
             class="connection-import-dialog" :close-on-click-modal="false" :close-on-press-escape="!busy" :before-close="beforeClose"
             @update:model-value="$emit('update:modelValue', $event)" @closed="reset">
    <div v-if="!detailsOpen" class="import-progress" aria-label="导入进度">
      <span :class="{ active: step === 0 }">1 选择文件</span><span aria-hidden="true">›</span><span :class="{ active: step === 1 }">2 整理并导入</span>
    </div>
    <section v-if="step === 0" class="import-card upload-step">
      <div class="upload-heading">
        <span class="heading-icon"><el-icon><Document /></el-icon></span>
        <div><strong>导入数据库连接配置</strong>
          <span>支持 Excel、Navicat 和 DBeaver，自动识别文件格式</span></div>
      </div>
      <el-upload v-if="!selectedFile" class="workbook-drop" drag action="#" accept=".xlsx,.ncx,.json"
                 :auto-upload="false" :show-file-list="false" :on-change="selectFile">
        <el-icon class="upload-icon"><UploadFilled /></el-icon>
        <div class="el-upload__text">
          <strong>拖拽配置文件到这里</strong>
          <span>或者点击选择 .xlsx、.ncx 或 DBeaver .json，文件合计最大 10 MB</span>
        </div>
      </el-upload>
      <div v-else class="upload-success" role="status" aria-label="已选择文件">
        <span class="upload-success-icon"><el-icon><CircleCheckFilled /></el-icon></span>
        <div><strong>已选择文件</strong><span>{{ selectedFile.name }} · {{ formatFileSize(selectedFile.size) }}</span>
          <small>最多 5000 个连接，下一步检查内容</small></div>
        <el-upload action="#" accept=".xlsx,.ncx,.json" :auto-upload="false" :show-file-list="false" :on-change="selectFile">
          <el-button size="small">重新选择</el-button>
        </el-upload>
        <el-button text type="danger" size="small" @click="removeSelectedFile">移除</el-button>
      </div>
      <div v-if="selectedFile?.name.toLowerCase().endsWith('.json')" class="credentials-upload">
        <el-upload action="#" accept=".json" :auto-upload="false" :show-file-list="false" :on-change="selectCredentials">
          <el-button>附加密码文件（可选）</el-button>
        </el-upload>
        <span>{{ credentialsFile?.name || 'credentials-config.json，用于恢复用户名和密码' }}</span>
        <el-button v-if="credentialsFile" text @click="credentialsFile = undefined; uploadError = ''; invalidatePreview()">移除凭据文件</el-button>
      </div>
      <el-alert v-if="uploadError" class="upload-error" :title="uploadError"
                type="error" :closable="false" show-icon />
      <details class="import-format-help">
        <summary>如何获取配置文件</summary>
        <p>Navicat：使用“文件 → 导出连接”生成 NCX，需要迁移密码时勾选导出密码。</p>
        <p>DBeaver：选择项目 .dbeaver 目录中的 data-sources.json，可附加同目录的 credentials-config.json。</p>
        <p>Excel：填写 DBStudio 导入模板，系统和环境完整时可直接确认导入。</p>
        <el-button :icon="DownloadTemplateIcon" :loading="templateDownloading" @click="downloadTemplate">下载导入模板</el-button>
      </details>
    </section>

    <ConnectionImportClassification v-if="step === 1" v-show="!detailsOpen" :rows="rows" :systems="catalog.systems" :environments="catalog.environments"
      :providers="providers" :busy="busy" :credential-label="credentialLabel" @apply="applyClassification" @remove="removeRows" @edit="editRow"
      @refresh="refreshCatalog" @test="testAll" />

    <template #footer>
      <div v-if="detailsOpen" class="dialog-footer">
        <el-button text type="danger" :disabled="busy" @click="removeRow(editForm); closeDetails()">从导入列表移除</el-button>
        <div><el-button :disabled="busy" @click="closeDetails">取消修改</el-button><el-button type="primary" :disabled="busy" @click="saveEdit">保存修改</el-button></div>
      </div>
      <div v-else class="dialog-footer"><span>{{ footerHint }}</span><div>
        <el-button :disabled="busy" @click="$emit('update:modelValue', false)">取消</el-button>
        <el-button v-if="step === 1" :disabled="busy" @click="step = 0">上一步</el-button>
        <el-button v-if="step === 0" type="primary" :loading="previewing" :disabled="busy || !selectedFile || !!uploadError"
                   @click="previewFile">导入并预览</el-button>
        <el-button v-else type="primary" :loading="committing"
                   :disabled="!rows.length || summary.invalid > 0 || busy" @click="commitImport">确认导入</el-button>
      </div></div>
    </template>

    <section v-if="detailsOpen && editForm" ref="detailsSection" tabindex="-1" class="connection-details" aria-label="连接详情">
      <div class="details-heading"><el-button :disabled="busy" @click="closeDetails">返回列表</el-button><strong>{{ editForm.name }}</strong></div>
      <p class="detail-source">来源：{{ editForm.sourceFolder || '无文件夹' }} · {{ editForm.sourceType || providerName(editForm.providerId) }}</p>
      <el-alert v-for="error in editForm.errors" :key="error" :title="error" type="error" :closable="false" />
      <el-alert v-for="warning in editForm.warnings" :key="warning" :title="warning" type="warning" :closable="false" />
      <el-form v-if="editForm" label-position="top" class="edit-form">
        <div class="edit-grid">
          <el-form-item label="系统"><el-input v-model="editForm.systemName" maxlength="64" /></el-form-item>
          <el-form-item label="环境"><el-input v-model="editForm.environmentName" maxlength="64" /></el-form-item>
          <el-form-item label="链接名称"><el-input v-model="editForm.name" maxlength="128" /></el-form-item>
          <el-form-item label="数据库类型">
            <el-select :suffix-icon="ChevronDownIcon" :clear-icon="ClearIcon" v-model="editForm.providerId" style="width:100%" @change="editProviderChanged">
              <el-option v-for="provider in providers" :key="provider.id" :label="provider.displayName" :value="provider.id" />
            </el-select>
          </el-form-item>
          <el-form-item v-for="field in editableFields" :key="field.key" :label="field.label" :required="field.required"
                        :class="{ 'span-two': field.type === 'FILE' }">
            <el-select :suffix-icon="ChevronDownIcon" :clear-icon="ClearIcon" v-if="field.type === 'SELECT'" v-model="editForm.settings[field.key]" style="width:100%">
              <el-option v-for="option in field.options ?? []" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
            <el-switch v-else-if="field.type === 'BOOLEAN'" :model-value="editForm.settings[field.key] === 'true'"
                       @update:model-value="editForm.settings[field.key] = String($event)" />
            <div v-else-if="field.type === 'FILE'" class="file-field-row">
              <el-input v-model="editForm.settings[field.key]" :placeholder="field.description" />
              <el-button @click="openFileBrowser(field.key)">浏览…</el-button>
            </div>
            <el-input v-else v-model="editForm.settings[field.key]" :type="field.type === 'NUMBER' ? 'number' : 'text'"
                      :placeholder="field.description" />
          </el-form-item>
          <div v-if="activeEditProviderHasPassword" class="span-two password-details">
            <div class="password-summary"><span>{{ credentialLabel(editForm) }}{{ editForm.rememberPassword ? ' · 记住密码' : '' }}</span>
              <el-button text :aria-expanded="editingPassword" @click="editingPassword = !editingPassword">{{ editingPassword ? '收起密码设置' : '修改密码' }}</el-button></div>
            <template v-if="editingPassword">
              <el-form-item label="密码"><el-input v-model="editForm.password" type="password" show-password autocomplete="new-password" aria-label="导入链接密码" :placeholder="passwordPlaceholder(editForm)">
                <template #password-icon="{ visible }"><HidePasswordIcon v-if="visible" /><ShowPasswordIcon v-else /></template>
              </el-input></el-form-item>
              <el-checkbox v-model="editForm.rememberPassword">使用系统密钥库记住密码</el-checkbox>
            </template>
          </div>
        </div>
      </el-form>
      <LocalFileBrowserDialog v-model="fileBrowserOpen" :rpc="rpc" :initial-path="fileBrowserInitialPath"
                              @selected="handleSelectedFile" />
      <div class="detail-test"><el-button :disabled="busy || editForm.errors.length > 0" :loading="editForm.testStatus === 'testing'" @click="testEdit">测试连通性（可选）</el-button>
        <span v-if="editForm.testStatus !== 'untested'" :class="testClass(editForm)">{{ testLabel(editForm) }}</span></div>
    </section>
  </el-dialog>
</template>

<script setup lang="ts">
import {
  ChevronDownIcon, ClearIcon, CloseIcon, DownloadTemplateIcon, FileIcon as Document,
  HidePasswordIcon, ShowPasswordIcon, StatusSuccessIcon as CircleCheckFilled, UploadCloudIcon as UploadFilled
} from "../icons";
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { ElMessageBox } from "element-plus";
import type { UploadFile } from "element-plus";
import { rpc } from "../bridge/rpc";
import { notify } from "../notifications";
import ConnectionImportClassification from "./ConnectionImportClassification.vue";
import LocalFileBrowserDialog from "./LocalFileBrowserDialog.vue";
import type {
  ConnectionField, ConnectionImportPreview, ConnectionImportResult, ConnectionImportRow,
  ConnectionCatalog, ConnectionSystem, ConnectionEnvironment, ProviderInfo, SavedProfile
} from "../types";

const props = defineProps<{ modelValue: boolean; providers: ProviderInfo[]; systems: ConnectionSystem[];
  environments: ConnectionEnvironment[]; profiles: SavedProfile[] }>();
const emit = defineEmits<{ "update:modelValue": [value: boolean]; imported: [result: ConnectionImportResult] }>();
const step = ref(0); const selectedFile = ref<File>(); const rows = ref<ConnectionImportRow[]>([]);
let session = 0;
const refreshedCatalog = ref<ConnectionCatalog>(); const refreshingCatalog = ref(false);
const catalog = computed(() => refreshedCatalog.value ?? { systems: props.systems, environments: props.environments, profiles: props.profiles });
const credentialsFile = ref<File>(); const previewReady = ref(false);
const editingPassword = ref(false); const detailsSection = ref<HTMLElement>();
let detailsReturnFocus: HTMLElement | undefined;
const previewing = ref(false); const committing = ref(false); const batchTesting = ref(false);
const templateDownloading = ref(false); const detailsOpen = ref(false);
const editForm = ref<ConnectionImportRow>(); const editingRowId = ref("");
const testedCount = ref(0); const uploadError = ref("");
const busy = computed(() => previewing.value || committing.value || batchTesting.value || refreshingCatalog.value || editForm.value?.testStatus === "testing");
const activeEditProvider = computed(() => props.providers.find((item) => item.id === editForm.value?.providerId));
const activeEditProviderHasPassword = computed(() => providerUsesPassword(editForm.value?.providerId ?? ""));
const editableFields = computed<ConnectionField[]>(() => (activeEditProvider.value?.fields ?? [])
  .filter((field) => field.type !== "PASSWORD"));
const fileBrowserOpen = ref(false);
const fileBrowserFieldKey = ref("");
const fileBrowserInitialPath = ref("");
const unassignedCount = computed(() => rows.value.filter((row) => !row.systemName.trim() || !row.environmentName.trim()).length);
const summary = computed(() => ({ invalid: rows.value.filter(row => row.errors.length).length }));
const testableCount = computed(() => rows.value.filter((row) => !row.errors.length).length);
const footerHint = computed(() => step.value === 0 ? "文件合计不超过 10 MB" : batchTesting.value ? `正在测试 ${testedCount.value} / ${testableCount.value}` :
  unassignedCount.value ? `未归类 ${unassignedCount.value} 个连接` : summary.value.invalid ? `${summary.value.invalid} 个连接需要修正` :
  "按系统、环境和名称匹配已有连接，测试可选");

watch(() => props.modelValue, () => reset());
onBeforeUnmount(reset);
function beforeClose(done: () => void): void { if (!busy.value) done(); }
async function refreshCatalog(): Promise<void> {
  refreshingCatalog.value = true;
  const currentSession = session;
  try {
    const fresh = await rpc.request<ConnectionCatalog>("connection.catalog");
    if (currentSession !== session) return;
    refreshedCatalog.value = fresh;
    reclassifyRows();
    rows.value.forEach((row) => { row.testStatus = "untested"; row.testMessage = ""; });
    notify.success("目录已刷新，请重新检查新增和修改结果");
  } catch (error) { if (currentSession === session) notify.error(errorMessage(error), { title: "刷新连接目录失败" }); }
  finally { if (currentSession === session) refreshingCatalog.value = false; }
}

function selectFile(upload: UploadFile): void {
  const file = upload.raw;
  if (!file) return;
  invalidatePreview(); credentialsFile.value = undefined;
  if (!/\.(xlsx|ncx|json)$/i.test(file.name)) {
    selectedFile.value = undefined; uploadError.value = "仅支持 .xlsx、.ncx 和 DBeaver .json 配置"; return;
  }
  if (file.size > 10 * 1024 * 1024) {
    selectedFile.value = undefined; uploadError.value = "所选文件合计不能超过 10 MB"; return;
  }
  selectedFile.value = file; uploadError.value = "";
}
function invalidatePreview(): void {
  rows.value.forEach((row) => { row.password = ""; });
  if (editForm.value) editForm.value.password = "";
  rows.value = []; editForm.value = undefined; previewReady.value = false;
}
function removeSelectedFile(): void {
  invalidatePreview(); selectedFile.value = undefined; credentialsFile.value = undefined; uploadError.value = "";
}
function selectCredentials(upload: UploadFile): void {
  const file = upload.raw;
  if (!file) return;
  if (!file.name.toLowerCase().endsWith('.json') || file.size + (selectedFile.value?.size ?? 0) > 10 * 1024 * 1024) {
    uploadError.value = '请选择 JSON 凭据文件，所选文件合计不能超过 10 MB'; return;
  }
  invalidatePreview(); credentialsFile.value = file; uploadError.value = '';
}
function formatFileSize(size: number): string {
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`;
  return `${(size / 1024 / 1024).toFixed(1)} MB`;
}
async function downloadTemplate(): Promise<void> {
  templateDownloading.value = true;
  try { await rpc.downloadConnectionTemplate(); }
  catch (error) { notify.error(errorMessage(error), { title: "解析连接导入文件失败" }); }
  finally { templateDownloading.value = false; }
}
async function previewFile(): Promise<void> {
  if (!selectedFile.value) return;
  if (previewReady.value) { step.value = 1; return; }
  previewing.value = true;
  const currentSession = session;
  try {
    const preview = await (credentialsFile.value ? rpc.previewConnectionWorkbook(selectedFile.value, credentialsFile.value) : rpc.previewConnectionWorkbook(selectedFile.value)) as ConnectionImportPreview;
    if (currentSession !== session) return;
    rows.value = preview.rows.map((row) => ({ ...row, settings: { ...row.settings },
      errors: [...row.errors], warnings: [...row.warnings], testStatus: "untested", testMessage: "",
      password: row.password ?? "", rememberPassword: Boolean(row.rememberPassword) }));
    previewReady.value = true;
    step.value = 1;
  } catch (error) {
    if (currentSession !== session) return;
    uploadError.value = errorMessage(error);
    notify.toastError(uploadError.value);
  }
  finally { if (currentSession === session) previewing.value = false; }
}
function applyClassification(ids: string[], system: string, environment: string): void {
  const selected = new Set(ids);
  for (const row of rows.value) if (selected.has(row.rowId)) {
    row.systemName = system; row.environmentName = environment;
    row.testStatus = "untested"; row.testMessage = "";
  }
  reclassifyRows();
}
function removeRows(ids: string[]): void {
  const selected = new Set(ids);
  rows.value.forEach((row) => { if (selected.has(row.rowId)) row.password = ""; });
  if (editForm.value && selected.has(editForm.value.rowId)) editForm.value = undefined;
  rows.value = rows.value.filter((row) => !selected.has(row.rowId)); reclassifyRows();
}
function providerUsesPassword(providerId: string): boolean {
  const target = props.providers.find((item) => item.id === providerId);
  return target ? target.fields.some((field) => field.type === "PASSWORD") : true;
}
function openFileBrowser(fieldKey: string): void {
  if (!editForm.value) return;
  fileBrowserFieldKey.value = fieldKey;
  fileBrowserInitialPath.value = (editForm.value.settings[fieldKey] ?? "").trim();
  fileBrowserOpen.value = true;
}
function handleSelectedFile(path: string): void {
  if (editForm.value && fileBrowserFieldKey.value) editForm.value.settings[fileBrowserFieldKey.value] = path;
}
function credentialLabel(row: ConnectionImportRow): string {
  if (!providerUsesPassword(row.providerId) || row.credentialStatus === "none") return "无需密码";
  if (!row.password && row.rememberPassword && hasRememberedPassword(row)) return "沿用已有密码";
  if (row.password && row.credentialStatus !== "recovered") return "已手动填写密码";
  if (!row.password && row.credentialStatus === "recovered") return "密码已清空";
  return ({ recovered: "已恢复密码", missing: "未提供密码，可手动填写", unsupported: "密码格式不支持，可手动填写", failed: "密码恢复失败，可手动填写", none: "无需密码" })[row.credentialStatus ?? "missing"];
}
function providerName(providerId: string): string {
  return props.providers.find((item) => item.id === providerId)?.displayName ?? providerId;
}
function testClass(row: any): string {
  return row.testStatus === "success" ? "success" : row.testStatus === "failed" ? "error" :
    row.testStatus === "testing" ? "testing" : "muted";
}
function testLabel(row: any): string {
  if (row.testStatus === "testing") return "测试中…";
  if (row.testStatus === "success") return row.testMessage || "连接成功";
  if (row.testStatus === "failed") return row.testMessage || "连接失败";
  return "未测试";
}
function editRow(row: ConnectionImportRow): void {
  detailsReturnFocus = document.activeElement instanceof HTMLElement ? document.activeElement : undefined;
  editingRowId.value = row.rowId;
  editForm.value = { ...row, settings: { ...row.settings }, errors: [...row.errors],
    warnings: [...row.warnings] };
  editingPassword.value = false; detailsOpen.value = true;
  void nextTick(() => detailsSection.value?.focus());
}
function closeDetails(): void {
  if (editForm.value) editForm.value.password = "";
  editForm.value = undefined; detailsOpen.value = false; editingPassword.value = false;
  void nextTick(() => { if (detailsReturnFocus?.isConnected) detailsReturnFocus.focus(); detailsReturnFocus = undefined; });
}
function connectionFingerprint(row: ConnectionImportRow): string {
  return JSON.stringify([row.systemName, row.environmentName, row.name, row.providerId, row.settings, row.password, row.rememberPassword]);
}
watch(() => editForm.value && connectionFingerprint(editForm.value), (value, previous) => {
  if (!editForm.value || !previous || value === previous) return;
  editForm.value.testStatus = "untested"; editForm.value.testMessage = "";
  const row = editForm.value;
  // Matching is finalized on save; do not reuse a saved password for a different target.
  if (triple(row.systemName, row.environmentName, row.name) !== triple(rows.value.find(item => item.rowId === row.rowId)?.systemName,
    rows.value.find(item => item.rowId === row.rowId)?.environmentName, rows.value.find(item => item.rowId === row.rowId)?.name)) {
    row.matchedProfileId = ""; row.matchedRevision = "";
  }
  row.errors = [...(row.issues ?? []).filter(issue => issue.severity === "error" && (!issue.field || !row.settings[issue.field]?.trim())).map(issue => issue.message), ...validateRow(row)];
});
function editProviderChanged(): void {
  if (!editForm.value) return;
  editForm.value.settings = defaults(activeEditProvider.value);
  editForm.value.password = ""; editForm.value.rememberPassword = false;
  editForm.value.testStatus = "untested"; editForm.value.testMessage = "";
}
function saveEdit(): void {
  if (!editForm.value) return;
  const index = rows.value.findIndex((row) => row.rowId === editingRowId.value);
  if (index < 0) return;
  rows.value[index] = { ...editForm.value, settings: { ...editForm.value.settings },
    testStatus: editForm.value.testStatus, testMessage: editForm.value.testMessage };
  reclassifyRows(editingRowId.value);
  closeDetails();
}
function removeRow(row?: ConnectionImportRow): void {
  if (row) removeRows([row.rowId]);
}
function hasRememberedPassword(row: ConnectionImportRow): boolean {
  return row.operation === "update"
    && Boolean(catalog.value.profiles.find((profile) => profile.id === row.matchedProfileId)?.rememberPassword);
}
function passwordPlaceholder(row: any): string {
  return hasRememberedPassword(row) && row.rememberPassword ? "留空沿用已保存密码" : "输入密码";
}
async function testEdit(): Promise<void> {
  if (!editForm.value) return;
  const id = editForm.value.rowId;
  // Resolve matching and duplicates on a copy; testing must not save cancelled edits.
  const draft = rows.value.map(row => {
    const source = row.rowId === id ? editForm.value! : row;
    return { ...source, settings: { ...source.settings }, errors: [...source.errors] };
  });
  reclassifyRows(id, draft);
  editForm.value = draft.find(row => row.rowId === id);
  await nextTick();
  if (editForm.value) await testRow(editForm.value);
}
async function testRow(row: any): Promise<void> {
  if (row.errors.length) return;
  const currentSession = session; const fingerprint = connectionFingerprint(row);
  row.testStatus = "testing"; row.testMessage = "";
  try {
    const payload: Record<string, unknown> = { id: row.matchedProfileId || row.profileId,
      providerId: row.providerId, name: row.name, settings: { ...row.settings } };
    if (row.password) payload.password = row.password;
    const response = await rpc.request<{ success: boolean; message: string; serverVersion?: string }>(
      "connection.test", payload, 60_000);
    if (currentSession !== session || fingerprint !== connectionFingerprint(row)) return;
    row.testStatus = response.success ? "success" : "failed";
    row.testMessage = [response.message, response.serverVersion].filter(Boolean).join(" · ");
  } catch (error) {
    if (currentSession !== session || fingerprint !== connectionFingerprint(row)) return;
    row.testStatus = "failed"; row.testMessage = errorMessage(error);
  }
}
async function testAll(): Promise<void> {
  const queue = rows.value.filter((row) => !row.errors.length);
  if (!queue.length) return;
  const currentSession = session;
  batchTesting.value = true; testedCount.value = 0;
  let cursor = 0;
  const worker = async (): Promise<void> => {
    while (currentSession === session && cursor < queue.length) {
      const row = queue[cursor++];
      await testRow(row);
      if (currentSession === session) testedCount.value++;
    }
  };
  try { await Promise.all(Array.from({ length: Math.min(4, queue.length) }, () => worker())); }
  finally { if (currentSession === session) batchTesting.value = false; }
}
async function commitImport(): Promise<void> {
  if (!rows.value.length || summary.value.invalid) return;
  if (rows.value.some((row) => row.testStatus !== "success")) {
    try {
      await ElMessageBox.confirm("部分链接未测试或测试失败，仍要继续导入吗？", "确认导入", { closeIcon: CloseIcon,
        type: "warning", confirmButtonText: "继续导入", cancelButtonText: "返回检查"
      });
    } catch { return; }
  }
  committing.value = true;
  try {
    const payloadRows = rows.value.map((row) => ({
      rowId: row.rowId, sourceRow: row.sourceRow, profileId: row.profileId,
      sourceFormat: row.sourceFormat, sourceId: row.sourceId, sourceFolder: row.sourceFolder,
      sourceType: row.sourceType, credentialStatus: row.credentialStatus, issues: row.issues,
      systemName: row.systemName, environmentName: row.environmentName, name: row.name,
      providerId: row.providerId, settings: { ...row.settings }, createsSystem: row.createsSystem,
      createsEnvironment: row.createsEnvironment, operation: row.operation,
      matchedProfileId: row.matchedProfileId, matchedRevision: row.matchedRevision,
      ...(row.password ? { password: row.password } : {}), rememberPassword: row.rememberPassword
    }));
    const result = await rpc.request<ConnectionImportResult>("connection.import.commit", { rows: payloadRows }, 120_000);
    rows.value.forEach((row) => { row.password = ""; });
    if (editForm.value) editForm.value.password = "";
    selectedFile.value = undefined; credentialsFile.value = undefined;
    emit("imported", result); emit("update:modelValue", false);
    notify.success(`导入完成：新增 ${result.createdProfiles} 个，更新 ${result.updatedProfiles} 个连接`);
    reset();
  } catch (error) { notify.error(errorMessage(error), { title: "导入数据库链接失败" }); }
  finally { committing.value = false; }
}
function reclassifyRows(editedRowId = "", draft = rows.value): void {
  const systems = new Map(catalog.value.systems.map((system) => [normalize(system.name), system]));
  const environments = new Map(catalog.value.environments.map((environment) => {
    const system = catalog.value.systems.find((item) => item.id === environment.systemId);
    return [`${normalize(system?.name)}\u0000${normalize(environment.name)}`, environment] as const;
  }));
  const profiles = new Map<string, SavedProfile[]>();
  for (const profile of catalog.value.profiles) {
    const environment = catalog.value.environments.find((item) => item.id === profile.environmentId);
    const system = catalog.value.systems.find((item) => item.id === environment?.systemId);
    const key = triple(system?.name, environment?.name, profile.name);
    profiles.set(key, [...(profiles.get(key) ?? []), profile]);
  }
  for (const row of draft) {
    const previousOperation = row.operation;
    const previousMatchedProfileId = row.matchedProfileId;
    const structuralErrors = row.rowId === editedRowId ? [] :
      row.errors.filter((error) => error.startsWith("不支持公式单元格"));
    structuralErrors.push(...(row.issues ?? []).filter((issue) => issue.severity === "error"
      && (!issue.field || !row.settings[issue.field]?.trim())).map((issue) => issue.message));
    row.createsSystem = !!row.systemName.trim() && !systems.has(normalize(row.systemName));
    row.createsEnvironment = !!row.systemName.trim() && !!row.environmentName.trim() && !environments.has(`${normalize(row.systemName)}\u0000${normalize(row.environmentName)}`);
    const matches = profiles.get(triple(row.systemName, row.environmentName, row.name)) ?? [];
    if (matches.length === 1) {
      if (previousMatchedProfileId !== matches[0].id) {
        if (!row.password) row.rememberPassword = matches[0].rememberPassword;
      }
      row.operation = "update"; row.profileId = matches[0].id;
      row.matchedProfileId = matches[0].id; row.matchedRevision = matches[0].revision;
    } else {
      if (previousMatchedProfileId) {
        if (!row.password) row.rememberPassword = false;
      }
      row.operation = matches.length > 1 ? "update" : "create";
      row.matchedProfileId = ""; row.matchedRevision = "";
      if (matches.length === 0 && previousOperation === "update") row.profileId = crypto.randomUUID();
    }
    row.errors = [...structuralErrors, ...validateRow(row)];
    if (matches.length > 1) row.errors.push("现有目录中存在多个同名链接，无法判定修改记录");
  }
  const duplicates = new Map<string, ConnectionImportRow[]>();
  for (const row of draft) {
    const key = triple(row.systemName, row.environmentName, row.name);
    duplicates.set(key, [...(duplicates.get(key) ?? []), row]);
  }
  for (const values of duplicates.values()) if (values.length > 1) {
    for (const row of values) row.errors.push("导入列表中存在重复的系统、环境和链接名称");
  }
}
function validateRow(row: ConnectionImportRow): string[] {
  const errors: string[] = [];
  if (!row.systemName.trim()) errors.push("系统不能为空");
  else if (row.systemName.trim().length > 64) errors.push("系统名称不能超过64个字符");
  if (!row.environmentName.trim()) errors.push("环境不能为空");
  else if (row.environmentName.trim().length > 64) errors.push("环境名称不能超过64个字符");
  if (!row.name.trim()) errors.push("链接名称不能为空");
  else if (row.name.trim().length > 128) errors.push("链接名称不能超过128个字符");
  const provider = props.providers.find((item) => item.id === row.providerId);
  if (!provider) { errors.push("数据库类型不存在"); return errors; }
  if (providerUsesPassword(row.providerId) && row.rememberPassword && !row.password && !hasRememberedPassword(row)) {
    errors.push("勾选记住密码时必须填写密码");
  }
  for (const field of provider.fields.filter((item) => item.type !== "PASSWORD")) {
    let value = (row.settings[field.key] ?? "").trim();
    if (!value && field.required && (!row.sourceFormat || row.sourceFormat === "excel"
      || !["host", "username", "service", "database", "filePath"].includes(field.key))) {
      value = field.defaultValue; row.settings[field.key] = value;
    }
    if (field.required && !value) errors.push(`${field.label}不能为空`);
    if (value && field.type === "NUMBER" && (!/^[1-9]\d*$/.test(value))) {
      errors.push(`${field.label}必须是大于0的整数`);
    }
    if (value && field.type === "SELECT" && !(field.options ?? []).some((option) => option.value === value)) {
      errors.push(`${field.label}的选项无效`);
    }
  }
  return errors;
}
function defaults(provider?: ProviderInfo): Record<string, string> {
  return Object.fromEntries((provider?.fields ?? []).filter((field) => field.type !== "PASSWORD")
    .map((field) => [field.key, field.defaultValue]));
}
function triple(system?: string, environment?: string, name?: string): string {
  return `${normalize(system)}\u0000${normalize(environment)}\u0000${normalize(name)}`;
}
function normalize(value?: string): string { return (value ?? "").trim().toLocaleLowerCase(); }
function errorMessage(error: unknown): string { return error instanceof Error ? error.message : String(error); }
function reset(): void {
  session++; detailsReturnFocus = undefined; refreshedCatalog.value = undefined; refreshingCatalog.value = false;
  rows.value.forEach((row) => { row.password = ""; });
  if (editForm.value) editForm.value.password = "";
  step.value = 0; credentialsFile.value = undefined; previewReady.value = false; selectedFile.value = undefined; rows.value = [];
  previewing.value = false; committing.value = false; batchTesting.value = false;
  detailsOpen.value = false; editingPassword.value = false; editForm.value = undefined; testedCount.value = 0; uploadError.value = "";
}
</script>

<style scoped>
:global(.connection-import-dialog){margin-top:4vh!important;max-height:92vh;display:flex;flex-direction:column}
:global(.connection-import-dialog>.el-dialog__body){min-height:0;overflow:auto}
:global(.connection-import-dialog>.el-dialog__header),:global(.connection-import-dialog>.el-dialog__footer){flex-shrink:0}
.import-progress{display:flex;gap:12px;color:var(--db-muted);font-size:13px;margin:0 0 20px}.import-progress .active{color:var(--db-text);font-weight:600}
.import-card{border:1px solid var(--db-border-soft);border-radius:12px;background:var(--db-content);padding:24px}
.upload-heading{display:flex;align-items:center;gap:14px;margin-bottom:22px}.upload-heading>div{display:flex;flex-direction:column;gap:6px}.upload-heading strong{font-size:15px}.upload-heading span{font-size:13px;color:var(--db-muted)}.heading-icon{font-size:26px}
.workbook-drop{margin-bottom:16px}.workbook-drop :deep(.el-upload-dragger){height:190px;display:flex;flex-direction:column;justify-content:center;background:var(--db-panel-soft)}.upload-icon{font-size:40px;color:var(--db-accent)}.el-upload__text{display:flex;flex-direction:column;gap:8px}.el-upload__text span{font-size:12px;color:var(--db-muted)}
.upload-success{padding:20px;display:flex;align-items:center;gap:14px;margin-bottom:16px;background:var(--db-panel-soft);border-radius:8px}.upload-success>div{display:flex;flex-direction:column;gap:6px;flex:1;min-width:0}.upload-success span,.upload-success small{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.upload-success-icon{font-size:28px;color:var(--el-color-success)}.upload-success small{font-size:12px;color:var(--db-muted)}
.import-format-help{font-size:13px;color:var(--db-muted);margin-top:20px}.import-format-help summary{cursor:pointer;color:var(--db-text)}.import-format-help p{line-height:1.6}
.credentials-upload{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin:12px 0}.credentials-upload>span{font-size:12px;color:var(--db-muted)}
.dialog-footer{display:flex;align-items:center;justify-content:space-between;gap:12px}.dialog-footer>span{font-size:12px;color:var(--db-muted)}.dialog-footer>div{flex-shrink:0}
.connection-details:focus{outline:none}.details-heading{display:flex;align-items:center;gap:16px}.detail-source{font-size:12px;color:var(--db-muted)}.connection-details>.el-alert{margin-bottom:8px}.edit-form{max-width:800px;margin:20px auto}.edit-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 20px}.span-two{grid-column:1/-1}.file-field-row{width:100%;display:flex;gap:8px;align-items:center}.file-field-row :deep(.el-input){flex:1;min-width:0}.password-details{padding:12px 0;border-top:1px solid var(--db-border-soft)}.password-summary,.detail-test{display:flex;align-items:center;gap:12px;flex-wrap:wrap;font-size:13px}.detail-test{margin-top:16px}.success{color:var(--el-color-success)}.error{color:var(--el-color-danger)}
@media(max-width:650px){.dialog-footer{align-items:flex-end}.dialog-footer>span{max-width:40%}.edit-grid{grid-template-columns:1fr}.span-two{grid-column:auto}.upload-success{flex-wrap:wrap}}
</style>
