package com.dbstudio.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 导出表头展示方式与长注释防护策略。 */
public final class ResultExportHeaderOptions {
    public static final int DEFAULT_MAX_COMMENT_LENGTH = 20;
    public static final int MIN_MAX_COMMENT_LENGTH = 8;
    public static final int MAX_MAX_COMMENT_LENGTH = 200;
    public static final int EXCEL_CELL_TEXT_LIMIT = 32767;

    public enum HeaderMode {
        NAME("name"),
        COMMENT("comment"),
        NAME_COMMENT("name_comment"),
        TWO_ROWS("two_rows");

        private final String id;

        HeaderMode(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static HeaderMode parse(String value) {
            if (value == null || value.trim().isEmpty()) {
                return NAME;
            }
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            for (HeaderMode mode : values()) {
                if (mode.id.equals(normalized)) {
                    return mode;
                }
            }
            throw new IllegalArgumentException("不支持的表头展示方式：" + value);
        }
    }

    public enum LongCommentPolicy {
        SMART("smart"),
        TRUNCATE("truncate"),
        FULL("full");

        private final String id;

        LongCommentPolicy(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static LongCommentPolicy parse(String value) {
            if (value == null || value.trim().isEmpty()) {
                return SMART;
            }
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            for (LongCommentPolicy policy : values()) {
                if (policy.id.equals(normalized)) {
                    return policy;
                }
            }
            throw new IllegalArgumentException("不支持的长注释处理策略：" + value);
        }
    }

    public static final class FormattedComment {
        private final String displayText;
        private final String originalClean;
        private final boolean shortened;

        public FormattedComment(String displayText, String originalClean, boolean shortened) {
            this.displayText = displayText;
            this.originalClean = originalClean;
            this.shortened = shortened;
        }

        public String displayText() {
            return displayText;
        }

        public String originalClean() {
            return originalClean;
        }

        public boolean shortened() {
            return shortened;
        }
    }

    public static final class HeaderLayout {
        private final List<String> row1;
        private final List<String> row2;
        private final List<String> excelNotes;

        public HeaderLayout(List<String> row1, List<String> row2, List<String> excelNotes) {
            this.row1 = Collections.unmodifiableList(new ArrayList<String>(row1));
            this.row2 = row2 == null ? null : Collections.unmodifiableList(new ArrayList<String>(row2));
            this.excelNotes = Collections.unmodifiableList(new ArrayList<String>(excelNotes));
        }

        public List<String> row1() {
            return row1;
        }

        public List<String> row2() {
            return row2;
        }

        public List<String> excelNotes() {
            return excelNotes;
        }
    }

    private final HeaderMode mode;
    private final LongCommentPolicy longCommentPolicy;
    private final int maxCommentLength;
    private final boolean attachExcelNote;

    public ResultExportHeaderOptions(HeaderMode mode, LongCommentPolicy longCommentPolicy,
                                     int maxCommentLength, boolean attachExcelNote) {
        if (maxCommentLength < MIN_MAX_COMMENT_LENGTH || maxCommentLength > MAX_MAX_COMMENT_LENGTH) {
            throw new IllegalArgumentException("长注释截断长度必须在 "
                    + MIN_MAX_COMMENT_LENGTH + " 到 " + MAX_MAX_COMMENT_LENGTH + " 之间");
        }
        this.mode = mode == null ? HeaderMode.NAME : mode;
        this.longCommentPolicy = longCommentPolicy == null ? LongCommentPolicy.SMART : longCommentPolicy;
        this.maxCommentLength = maxCommentLength;
        this.attachExcelNote = attachExcelNote;
    }

    public static ResultExportHeaderOptions defaultOptions() {
        return new ResultExportHeaderOptions(HeaderMode.NAME, LongCommentPolicy.SMART,
                DEFAULT_MAX_COMMENT_LENGTH, true);
    }

    public static ResultExportHeaderOptions fromMap(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return defaultOptions();
        }
        HeaderMode mode = HeaderMode.parse(raw.get("mode") == null ? null : String.valueOf(raw.get("mode")));
        LongCommentPolicy policy = LongCommentPolicy.parse(raw.get("longCommentPolicy") == null
                ? null : String.valueOf(raw.get("longCommentPolicy")));
        int maxLength = DEFAULT_MAX_COMMENT_LENGTH;
        Object rawMaxLength = raw.get("maxCommentLength");
        if (rawMaxLength != null) {
            if (rawMaxLength instanceof Number) {
                double numeric = ((Number) rawMaxLength).doubleValue();
                if (!Double.isFinite(numeric) || numeric != Math.rint(numeric)) {
                    throw new IllegalArgumentException("长注释截断长度必须是整数");
                }
                maxLength = (int) numeric;
            } else {
                try {
                    maxLength = Integer.parseInt(String.valueOf(rawMaxLength).trim());
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException("长注释截断长度必须是整数");
                }
            }
        }
        boolean attachNote = true;
        Object rawAttachNote = raw.get("attachExcelNote");
        if (rawAttachNote instanceof Boolean) {
            attachNote = ((Boolean) rawAttachNote).booleanValue();
        } else if (rawAttachNote != null) {
            String text = String.valueOf(rawAttachNote).trim().toLowerCase(Locale.ROOT);
            if ("false".equals(text)) {
                attachNote = false;
            } else if (!"true".equals(text)) {
                throw new IllegalArgumentException("Excel 批注开关设置无效");
            }
        }
        return new ResultExportHeaderOptions(mode, policy, maxLength, attachNote);
    }

    public HeaderMode mode() {
        return mode;
    }

    public LongCommentPolicy longCommentPolicy() {
        return longCommentPolicy;
    }

    public int maxCommentLength() {
        return maxCommentLength;
    }

    public boolean attachExcelNote() {
        return attachExcelNote;
    }

    public static String cleanComment(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s+", " ").trim();
    }

    public FormattedComment formatComment(String rawRemark) {
        String cleaned = cleanComment(rawRemark);
        if (cleaned.isEmpty()) {
            return new FormattedComment("", "", false);
        }
        if (longCommentPolicy == LongCommentPolicy.FULL) {
            String clamped = clampExcelLength(cleaned);
            return new FormattedComment(clamped, clamped, false);
        }
        if (longCommentPolicy == LongCommentPolicy.SMART) {
            int splitIndex = firstDelimiterIndex(cleaned);
            String core = splitIndex > 0 ? cleaned.substring(0, splitIndex).trim() : cleaned;
            boolean shortened = core.length() < cleaned.length();
            if (core.codePointCount(0, core.length()) > maxCommentLength) {
                core = truncateCodePoints(core, maxCommentLength) + "…";
                shortened = true;
            }
            return new FormattedComment(clampExcelLength(core), clampExcelLength(cleaned), shortened);
        }
        if (cleaned.codePointCount(0, cleaned.length()) > maxCommentLength) {
            String truncated = truncateCodePoints(cleaned, maxCommentLength) + "…";
            return new FormattedComment(clampExcelLength(truncated), clampExcelLength(cleaned), true);
        }
        String clamped = clampExcelLength(cleaned);
        return new FormattedComment(clamped, clamped, false);
    }

    public HeaderLayout buildHeaderLayout(List<String> columnNames, List<String> columnRemarks) {
        int count = columnNames == null ? 0 : columnNames.size();
        List<String> row1 = new ArrayList<String>(count);
        List<String> row2 = mode == HeaderMode.TWO_ROWS ? new ArrayList<String>(count) : null;
        List<String> excelNotes = new ArrayList<String>(count);
        for (int index = 0; index < count; index++) {
            String name = columnNames.get(index) == null ? "" : columnNames.get(index);
            String rawRemark = columnRemarks != null && index < columnRemarks.size() ? columnRemarks.get(index) : "";
            FormattedComment formatted = formatComment(rawRemark);
            String display = formatted.displayText();
            if (mode == HeaderMode.NAME) {
                row1.add(clampExcelLength(name));
                excelNotes.add(null);
            } else if (mode == HeaderMode.COMMENT) {
                row1.add(clampExcelLength(display.isEmpty() ? name : display));
                excelNotes.add(shouldAttachNote(formatted) ? formatted.originalClean() : null);
            } else if (mode == HeaderMode.NAME_COMMENT) {
                row1.add(clampExcelLength(display.isEmpty() ? name : name + " (" + display + ")"));
                excelNotes.add(shouldAttachNote(formatted) ? formatted.originalClean() : null);
            } else {
                row1.add(clampExcelLength(name));
                row2.add(clampExcelLength(display));
                excelNotes.add(shouldAttachNote(formatted) ? formatted.originalClean() : null);
            }
        }
        return new HeaderLayout(row1, row2, excelNotes);
    }

    public static String clampExcelLength(String value) {
        if (value == null || value.length() <= EXCEL_CELL_TEXT_LIMIT) {
            return value;
        }
        return value.substring(0, EXCEL_CELL_TEXT_LIMIT - 1) + "…";
    }

    private boolean shouldAttachNote(FormattedComment formatted) {
        return attachExcelNote
                && mode != HeaderMode.NAME
                && longCommentPolicy != LongCommentPolicy.FULL
                && formatted.shortened()
                && !formatted.originalClean().isEmpty();
    }

    private static int firstDelimiterIndex(String text) {
        int best = -1;
        char[] delimiters = new char[] { '(', '（', ':', '：', ';', '；' };
        for (char delimiter : delimiters) {
            int idx = text.indexOf(delimiter);
            if (idx > 0 && (best < 0 || idx < best)) {
                best = idx;
            }
        }
        return best;
    }

    private static String truncateCodePoints(String text, int maxCodePoints) {
        if (maxCodePoints <= 0) {
            return "";
        }
        int end = text.offsetByCodePoints(0, Math.min(maxCodePoints, text.codePointCount(0, text.length())));
        return text.substring(0, end).trim();
    }
}
