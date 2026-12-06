import type {
  ResultExportFormat,
  ResultExportHeaderMode,
  ResultExportHeaderOptions,
  ResultExportLongCommentPolicy
} from "./types";

export const DEFAULT_EXPORT_HEADER_OPTIONS: ResultExportHeaderOptions = {
  mode: "name_comment",
  longCommentPolicy: "smart",
  maxCommentLength: 20,
  attachExcelNote: true
};

export interface AdvancedExportPrefs extends ResultExportHeaderOptions {
  includeSourceSql: boolean;
}

export const DEFAULT_ADVANCED_EXPORT_PREFS: AdvancedExportPrefs = {
  ...DEFAULT_EXPORT_HEADER_OPTIONS,
  includeSourceSql: false
};

export const EXCEL_SHEET_NAME_MAX_LENGTH = 31;
export const EXCEL_SQL_SHEET_NAME = "SQL";

const PREFS_STORAGE_KEY = "dbstudio.advancedExportPrefs.v1";

export interface ExportCommentFormatResult {
  displayText: string;
  originalClean: string;
  shortened: boolean;
}

export interface ExportPreviewColumn {
  label: string;
  remarks: string;
}

export function cleanCommentText(raw: string): string {
  return (raw || "").replace(/[\r\n\t]+/g, " ").replace(/\s+/g, " ").trim();
}

export function formatExportComment(raw: string, policy: ResultExportLongCommentPolicy,
                                    maxLength = 20): ExportCommentFormatResult {
  const cleaned = cleanCommentText(raw);
  if (!cleaned) {
    return { displayText: "", originalClean: "", shortened: false };
  }
  if (policy === "full") {
    return { displayText: cleaned, originalClean: cleaned, shortened: false };
  }
  const safeMax = Math.max(8, Math.min(200, Math.round(maxLength || 20)));
  if (policy === "smart") {
    const delimiters = ["(", "（", ":", "：", ";", "；"];
    let splitIndex = -1;
    for (const delimiter of delimiters) {
      const idx = cleaned.indexOf(delimiter);
      if (idx > 0 && (splitIndex < 0 || idx < splitIndex)) {
        splitIndex = idx;
      }
    }
    let core = splitIndex > 0 ? cleaned.slice(0, splitIndex).trim() : cleaned;
    let shortened = core.length < cleaned.length;
    const points = Array.from(core);
    if (points.length > safeMax) {
      core = `${points.slice(0, safeMax).join("").trim()}…`;
      shortened = true;
    }
    return { displayText: core, originalClean: cleaned, shortened };
  }
  const points = Array.from(cleaned);
  if (points.length > safeMax) {
    return {
      displayText: `${points.slice(0, safeMax).join("").trim()}…`,
      originalClean: cleaned,
      shortened: true
    };
  }
  return { displayText: cleaned, originalClean: cleaned, shortened: false };
}

export function formatExportHeaderCell(name: string, remarks: string,
                                       options: ResultExportHeaderOptions): {
  row1: string;
  row2: string | null;
  excelNote: string | null;
} {
  const formatted = formatExportComment(remarks, options.longCommentPolicy, options.maxCommentLength);
  const attachNote = options.attachExcelNote
    && options.mode !== "name"
    && options.longCommentPolicy !== "full"
    && formatted.shortened
    && Boolean(formatted.originalClean);
  const note = attachNote ? formatted.originalClean : null;

  if (options.mode === "name") {
    return { row1: name, row2: null, excelNote: null };
  }
  if (options.mode === "comment") {
    return { row1: formatted.displayText || name, row2: null, excelNote: note };
  }
  if (options.mode === "name_comment") {
    return {
      row1: formatted.displayText ? `${name} (${formatted.displayText})` : name,
      row2: null,
      excelNote: note
    };
  }
  return { row1: name, row2: formatted.displayText, excelNote: note };
}

export function pickPreviewColumns(columns: readonly ExportPreviewColumn[], maxCount = 3): ExportPreviewColumn[] {
  if (!columns.length) {
    return [
      { label: "ID", remarks: "" },
      { label: "BIZ_CODE", remarks: "业务唯一编码" },
      { label: "STATUS", remarks: "状态" }
    ];
  }
  const withRemarks = columns.filter((col) => cleanCommentText(col.remarks).length > 0);
  const withoutRemarks = columns.filter((col) => cleanCommentText(col.remarks).length === 0);
  const picked: ExportPreviewColumn[] = [];
  if (withoutRemarks.length > 0 && picked.length < maxCount) {
    picked.push(withoutRemarks[0]);
  }
  for (const col of withRemarks) {
    if (picked.length >= maxCount) break;
    picked.push(col);
  }
  for (const col of columns) {
    if (picked.length >= maxCount) break;
    if (!picked.includes(col)) picked.push(col);
  }
  return picked;
}

export function pickLongestCommentColumn(columns: readonly ExportPreviewColumn[]): ExportPreviewColumn {
  let best: ExportPreviewColumn | undefined;
  let bestLength = -1;
  for (const col of columns) {
    const len = cleanCommentText(col.remarks).length;
    if (len > bestLength) {
      bestLength = len;
      best = col;
    }
  }
  if (best && bestLength > 0) {
    return best;
  }
  return {
    label: "STATUS",
    remarks: "状态 (A-草稿, C-已确认, E-已生效, I-已失效)"
  };
}

export function formatExportOutputChip(format: ResultExportFormat, targetCount: number,
                                       sqlSupportedCount = targetCount): string {
  const multi = targetCount > 1;
  if (format === "excel") {
    return multi ? `results.xlsx · ${targetCount} Sheet` : "result.xlsx";
  }
  if (format === "csv") {
    return multi ? `results.zip · ${targetCount} CSV` : "result.csv";
  }
  return multi ? `results.sql · ${sqlSupportedCount} 表` : "result.sql";
}

function stripSheetListPrefix(item: string): string {
  let current = item.trim();
  while (current) {
    const next = current
      .replace(/^--\s*/, "")
      .replace(/^(?:\d+[.、)）]|[（(]\d+[)）]|[-*•·])\s*/, "")
      .trim();
    if (next === current) break;
    current = next;
  }
  return current;
}

export function parseSheetNamesInput(raw: string, targetCount: number): string[] {
  const lines = (raw || "")
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0);
  const rawItems = lines.length === 1 && targetCount > 1
    ? lines[0].split(/[、,，;；\t|]+/).map((part) => part.trim()).filter((part) => part.length > 0)
    : lines;
  return rawItems.map(stripSheetListPrefix).filter((item) => item.length > 0);
}

export interface ExcelSheetNameEntry {
  key: string;
  defaultLabel: string;
  customName: string;
  workbookIndex?: number;
}

export function validateExcelSheetNames(entries: readonly ExcelSheetNameEntry[],
                                        includeSourceSql: boolean): Record<string, string> {
  const errors: Record<string, string> = {};
  const seenByWorkbookAndName = new Map<string, string[]>();

  for (const entry of entries) {
    const effective = entry.customName.trim() || entry.defaultLabel.trim() || "结果";
    if (/[\\/*?:[\]]/.test(effective)) {
      errors[entry.key] = "不能包含 \\ / * ? : [ ]";
    } else if (effective.startsWith("'") || effective.endsWith("'")) {
      errors[entry.key] = "不能以单引号开头或结尾";
    } else if (effective.length > EXCEL_SHEET_NAME_MAX_LENGTH) {
      errors[entry.key] = "不能超过 31 个字符";
    } else if (includeSourceSql && effective.toLowerCase() === EXCEL_SQL_SHEET_NAME.toLowerCase()) {
      errors[entry.key] = "与原始 SQL 页签重名";
    }
    const dedupKey = `${entry.workbookIndex ?? 0}::${effective.toLowerCase()}`;
    const bucket = seenByWorkbookAndName.get(dedupKey);
    if (bucket) {
      bucket.push(entry.key);
    } else {
      seenByWorkbookAndName.set(dedupKey, [entry.key]);
    }
  }

  for (const keys of seenByWorkbookAndName.values()) {
    if (keys.length > 1) {
      for (const key of keys) {
        if (!errors[key]) {
          errors[key] = "与其他 Sheet 重名";
        }
      }
    }
  }
  return errors;
}

function isHeaderMode(value: unknown): value is ResultExportHeaderMode {
  return value === "name" || value === "comment" || value === "name_comment" || value === "two_rows";
}

function isCommentPolicy(value: unknown): value is ResultExportLongCommentPolicy {
  return value === "smart" || value === "truncate" || value === "full";
}

export function loadAdvancedExportPrefs(): AdvancedExportPrefs {
  try {
    const raw = window.localStorage?.getItem(PREFS_STORAGE_KEY);
    if (!raw) return { ...DEFAULT_ADVANCED_EXPORT_PREFS };
    const parsed = JSON.parse(raw) as Partial<AdvancedExportPrefs>;
    const maxLen = Number(parsed.maxCommentLength);
    return {
      mode: isHeaderMode(parsed.mode) ? parsed.mode : DEFAULT_ADVANCED_EXPORT_PREFS.mode,
      longCommentPolicy: isCommentPolicy(parsed.longCommentPolicy)
        ? parsed.longCommentPolicy : DEFAULT_ADVANCED_EXPORT_PREFS.longCommentPolicy,
      maxCommentLength: Number.isInteger(maxLen) && maxLen >= 8 && maxLen <= 200
        ? maxLen : DEFAULT_ADVANCED_EXPORT_PREFS.maxCommentLength,
      attachExcelNote: typeof parsed.attachExcelNote === "boolean"
        ? parsed.attachExcelNote : DEFAULT_ADVANCED_EXPORT_PREFS.attachExcelNote,
      includeSourceSql: typeof parsed.includeSourceSql === "boolean"
        ? parsed.includeSourceSql : DEFAULT_ADVANCED_EXPORT_PREFS.includeSourceSql
    };
  } catch {
    return { ...DEFAULT_ADVANCED_EXPORT_PREFS };
  }
}

export function saveAdvancedExportPrefs(options: Partial<AdvancedExportPrefs> & ResultExportHeaderOptions): void {
  try {
    const payload: AdvancedExportPrefs = {
      mode: options.mode,
      longCommentPolicy: options.longCommentPolicy,
      maxCommentLength: options.maxCommentLength,
      attachExcelNote: options.attachExcelNote,
      includeSourceSql: Boolean(options.includeSourceSql)
    };
    window.localStorage?.setItem(PREFS_STORAGE_KEY, JSON.stringify(payload));
  } catch {
    // Ignore storage quota/sandbox issues.
  }
}
