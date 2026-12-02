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

function isHeaderMode(value: unknown): value is ResultExportHeaderMode {
  return value === "name" || value === "comment" || value === "name_comment" || value === "two_rows";
}

function isCommentPolicy(value: unknown): value is ResultExportLongCommentPolicy {
  return value === "smart" || value === "truncate" || value === "full";
}

export function loadAdvancedExportPrefs(): ResultExportHeaderOptions {
  try {
    const raw = window.localStorage?.getItem(PREFS_STORAGE_KEY);
    if (!raw) return { ...DEFAULT_EXPORT_HEADER_OPTIONS };
    const parsed = JSON.parse(raw) as Partial<ResultExportHeaderOptions>;
    const maxLen = Number(parsed.maxCommentLength);
    return {
      mode: isHeaderMode(parsed.mode) ? parsed.mode : DEFAULT_EXPORT_HEADER_OPTIONS.mode,
      longCommentPolicy: isCommentPolicy(parsed.longCommentPolicy)
        ? parsed.longCommentPolicy : DEFAULT_EXPORT_HEADER_OPTIONS.longCommentPolicy,
      maxCommentLength: Number.isInteger(maxLen) && maxLen >= 8 && maxLen <= 200
        ? maxLen : DEFAULT_EXPORT_HEADER_OPTIONS.maxCommentLength,
      attachExcelNote: typeof parsed.attachExcelNote === "boolean"
        ? parsed.attachExcelNote : DEFAULT_EXPORT_HEADER_OPTIONS.attachExcelNote
    };
  } catch {
    return { ...DEFAULT_EXPORT_HEADER_OPTIONS };
  }
}

export function saveAdvancedExportPrefs(options: ResultExportHeaderOptions): void {
  try {
    window.localStorage?.setItem(PREFS_STORAGE_KEY, JSON.stringify(options));
  } catch {
    // Ignore storage quota/sandbox issues.
  }
}
