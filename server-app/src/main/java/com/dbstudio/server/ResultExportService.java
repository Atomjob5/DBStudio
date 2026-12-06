package com.dbstudio.server;

import com.dbstudio.desktop.csv.CsvService;
import com.dbstudio.desktop.query.QueryRunner;
import com.dbstudio.desktop.query.ResultColumn;
import com.dbstudio.desktop.query.ResultMutationTarget;
import com.dbstudio.desktop.query.StatementResult;
import com.dbstudio.server.ResultExportHeaderOptions.HeaderLayout;
import com.dbstudio.server.ResultExportHeaderOptions.LongCommentPolicy;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.SqlDialect;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.concurrent.CancellationException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.Comment;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.Drawing;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

/** 流式生成单结果或多结果集的 CSV / ZIP、Excel 和 INSERT SQL 文件。 */
public final class ResultExportService {
    private static final int EXCEL_COLUMN_LIMIT = SpreadsheetVersion.EXCEL2007.getMaxColumns();
    private static final int EXCEL_MAX_ROWS = SpreadsheetVersion.EXCEL2007.getMaxRows();
    public static final int EXPORT_JDBC_FETCH_SIZE = 2_000;
    private static final int PROGRESS_REPORT_ROW_INTERVAL = 2_000;
    private static final long PROGRESS_REPORT_MIN_NANOS = 350_000_000L;

    /** 导出进度与取消控制回调。 */
    public interface ExportObserver {
        ExportObserver NOOP = new ExportObserver() {
            @Override public void onStatementOpened(Statement statement) { }
            @Override public void onProgress(long rows, int sheetCount, String phase, int percent) { }
            @Override public boolean isCancelled() { return false; }
        };

        void onStatementOpened(Statement statement);

        void onProgress(long rows, int sheetCount, String phase, int percent);

        boolean isCancelled();
    }

    /** 导出完成统计摘要。 */
    public static final class ExportSummary {
        private final long rows;
        private final int sheetCount;

        public ExportSummary(long rows, int sheetCount) {
            this.rows = rows;
            this.sheetCount = sheetCount;
        }

        public long rows() {
            return rows;
        }

        public int sheetCount() {
            return sheetCount;
        }
    }

    /** 用户主动取消导出时抛出的受控异常。 */
    public static final class ExportCancelledException extends CancellationException {
        public ExportCancelledException() {
            super("导出已取消");
        }
    }

    private final CsvService csv;

    public ResultExportService(CsvService csv) {
        this.csv = csv;
    }

    /** 单个导出目标结果集及其可见范围/注释上下文。 */
    public static final class ExportTarget {
        private final StatementResult source;
        private final String title;
        private final String sheetName;
        private final int workbookIndex;
        private final List<Integer> rowIndices;
        private final List<Integer> columnIndices;
        private final List<String> columnRemarks;

        public ExportTarget(StatementResult source, String title, List<Integer> rowIndices,
                            List<Integer> columnIndices, List<String> columnRemarks) {
            this(source, title, "", 0, rowIndices, columnIndices, columnRemarks);
        }

        public ExportTarget(StatementResult source, String title, String sheetName, List<Integer> rowIndices,
                            List<Integer> columnIndices, List<String> columnRemarks) {
            this(source, title, sheetName, 0, rowIndices, columnIndices, columnRemarks);
        }

        public ExportTarget(StatementResult source, String title, String sheetName, int workbookIndex,
                            List<Integer> rowIndices, List<Integer> columnIndices, List<String> columnRemarks) {
            this.source = source;
            this.title = title == null ? "" : title.trim();
            this.sheetName = sheetName == null ? "" : sheetName.trim();
            this.workbookIndex = Math.max(0, workbookIndex);
            this.rowIndices = rowIndices == null ? Collections.<Integer>emptyList() : rowIndices;
            this.columnIndices = columnIndices == null ? Collections.<Integer>emptyList() : columnIndices;
            this.columnRemarks = columnRemarks == null ? Collections.<String>emptyList() : columnRemarks;
        }

        public StatementResult source() {
            return source;
        }

        public String title() {
            return title;
        }

        public String sheetName() {
            return sheetName;
        }

        public int workbookIndex() {
            return workbookIndex;
        }

        public List<Integer> rowIndices() {
            return rowIndices;
        }

        public List<Integer> columnIndices() {
            return columnIndices;
        }

        public List<String> columnRemarks() {
            return columnRemarks;
        }
    }

    /** 按工作簿序号对 Excel 导出目标分组，保持原有顺序。 */
    public static List<List<ExportTarget>> groupExcelWorkbooks(List<ExportTarget> targets) {
        if (targets == null || targets.isEmpty()) {
            return Collections.emptyList();
        }
        Map<Integer, List<ExportTarget>> grouped = new LinkedHashMap<Integer, List<ExportTarget>>();
        for (ExportTarget target : targets) {
            int key = target.workbookIndex();
            List<ExportTarget> bucket = grouped.get(key);
            if (bucket == null) {
                bucket = new ArrayList<ExportTarget>();
                grouped.put(key, bucket);
            }
            bucket.add(target);
        }
        return new ArrayList<List<ExportTarget>>(grouped.values());
    }

    public void writeLoaded(StatementResult result, OutputStream output, String format,
                            List<Integer> rowIndices, List<Integer> columnIndices, SqlDialect dialect)
            throws IOException {
        writeLoaded(result, output, format, rowIndices, columnIndices, dialect,
                ResultExportHeaderOptions.defaultOptions(), Collections.<String>emptyList());
    }

    public void writeLoaded(StatementResult result, OutputStream output, String format,
                            List<Integer> rowIndices, List<Integer> columnIndices, SqlDialect dialect,
                            ResultExportHeaderOptions headerOptions, List<String> columnRemarks)
            throws IOException {
        ExportTarget target = new ExportTarget(result, "", rowIndices, columnIndices, columnRemarks);
        writeLoadedTargets(Collections.singletonList(target), output, format, dialect, headerOptions);
    }

    public void writeLoadedTargets(List<ExportTarget> targets, OutputStream output, String format,
                                   SqlDialect dialect, ResultExportHeaderOptions headerOptions)
            throws IOException {
        writeLoadedTargets(targets, output, format, dialect, headerOptions, false);
    }

    public void writeLoadedTargets(List<ExportTarget> targets, OutputStream output, String format,
                                   SqlDialect dialect, ResultExportHeaderOptions headerOptions,
                                   boolean includeSourceSql)
            throws IOException {
        writeLoadedTargets(targets, output, format, dialect, headerOptions, includeSourceSql, ExportObserver.NOOP);
    }

    public ExportSummary writeLoadedTargets(List<ExportTarget> targets, OutputStream output, String format,
                                            SqlDialect dialect, ResultExportHeaderOptions headerOptions,
                                            boolean includeSourceSql, ExportObserver observer)
            throws IOException {
        if (targets == null || targets.isEmpty()) {
            throw new IllegalArgumentException("导出目标不能为空");
        }
        ExportObserver safeObserver = observer == null ? ExportObserver.NOOP : observer;
        ResultExportHeaderOptions options = headerOptions == null
                ? ResultExportHeaderOptions.defaultOptions() : headerOptions;
        if ("csv".equals(format)) {
            return writeLoadedCsvTargets(targets, output, options, safeObserver);
        }
        if ("excel".equals(format)) {
            return writeLoadedExcelTargets(targets, output, options, includeSourceSql, safeObserver);
        }
        if ("sql".equals(format)) {
            return writeLoadedSqlTargets(targets, output, dialect, includeSourceSql, safeObserver);
        }
        throw new IllegalArgumentException("不支持的导出格式：" + format);
    }

    public void writeFull(DatabaseSession session, StatementResult source, OutputStream output,
                           String format, SqlDialect dialect) throws SQLException, IOException {
        writeFull(session, source, output, format, dialect,
                ResultExportHeaderOptions.defaultOptions(), Collections.<String>emptyList());
    }

    public void writeFull(DatabaseSession session, StatementResult source, OutputStream output,
                          String format, SqlDialect dialect, ResultExportHeaderOptions headerOptions,
                          List<String> columnRemarks) throws SQLException, IOException {
        ExportTarget target = new ExportTarget(source, "", Collections.<Integer>emptyList(),
                allColumnIndices(source), columnRemarks);
        writeFullTargets(session, Collections.singletonList(target), output, format, dialect, headerOptions);
    }

    public void writeFullTargets(DatabaseSession session, List<ExportTarget> targets, OutputStream output,
                                 String format, SqlDialect dialect, ResultExportHeaderOptions headerOptions)
            throws SQLException, IOException {
        writeFullTargets(session, targets, output, format, dialect, headerOptions, false);
    }

    public void writeFullTargets(DatabaseSession session, List<ExportTarget> targets, OutputStream output,
                                 String format, SqlDialect dialect, ResultExportHeaderOptions headerOptions,
                                 boolean includeSourceSql)
            throws SQLException, IOException {
        writeFullTargets(session, targets, output, format, dialect, headerOptions, includeSourceSql, ExportObserver.NOOP);
    }

    public ExportSummary writeFullTargets(DatabaseSession session, List<ExportTarget> targets, OutputStream output,
                                          String format, SqlDialect dialect, ResultExportHeaderOptions headerOptions,
                                          boolean includeSourceSql, ExportObserver observer)
            throws SQLException, IOException {
        if (targets == null || targets.isEmpty()) {
            throw new IllegalArgumentException("导出目标不能为空");
        }
        ExportObserver safeObserver = observer == null ? ExportObserver.NOOP : observer;
        ResultExportHeaderOptions options = headerOptions == null
                ? ResultExportHeaderOptions.defaultOptions() : headerOptions;
        if ("csv".equals(format)) {
            return writeFullCsvTargets(session, targets, output, options, safeObserver);
        }
        if ("excel".equals(format)) {
            return writeFullExcelTargets(session, targets, output, options, includeSourceSql, safeObserver);
        }
        if ("sql".equals(format)) {
            return writeFullSqlTargets(session, targets, output, dialect, includeSourceSql, safeObserver);
        }
        throw new IllegalArgumentException("不支持的导出格式：" + format);
    }

    public boolean canExportSql(StatementResult result, List<Integer> columnIndices) {
        return canExportSql(result, columnIndices, null);
    }

    /**
     * Performs the target-metadata check and, when a dialect parser is available, verifies that
     * every selected projection is a direct physical column rather than an expression.
     */
    public boolean canExportSql(StatementResult result, List<Integer> columnIndices, SqlDialect dialect) {
        if (result == null || result.mutationTarget() == null || columnIndices == null || columnIndices.isEmpty()) {
            return false;
        }
        ResultMutationTarget target = result.mutationTarget();
        String reason = target.reasonCode() == null ? "" : target.reasonCode().trim();
        if (!reason.isEmpty() && !"FOR_UPDATE_REQUIRED".equals(reason)
                && !"FOR_UPDATE_UNSUPPORTED".equals(reason)
                && !"NO_SAFE_ROW_KEY".equals(reason) && !"NON_TRANSACTIONAL_TABLE".equals(reason)) {
            return false;
        }
        Map<Integer, ResultMutationTarget.Column> columns = targetColumns(target);
        for (Integer index : columnIndices) {
            ResultMutationTarget.Column column = index == null ? null : columns.get(index);
            if (column == null || column.name() == null || column.name().trim().isEmpty()
                    || column.quotedName() == null || column.quotedName().trim().isEmpty()) {
                return false;
            }
        }
        if (dialect != null) {
            final List<String> sourceNames;
            try {
                sourceNames = dialect.resultColumnNames(result.sql());
            } catch (RuntimeException exception) {
                return false;
            }
            if (!sourceNames.isEmpty()) {
                if (sourceNames.size() != result.columns().size()) {
                    return false;
                }
                for (Integer index : columnIndices) {
                    String sourceName = sourceNames.get(index);
                    ResultMutationTarget.Column targetColumn = columns.get(index);
                    if (sourceName == null || sourceName.trim().isEmpty()
                            || !sameIdentifier(sourceName, targetColumn.name())) {
                        return false;
                    }
                }
            }
        }
        return !tableName(target.qualifiedName()).isEmpty();
    }

    private ExportSummary writeLoadedExcelTargets(List<ExportTarget> targets, OutputStream output,
                                                  ResultExportHeaderOptions options,
                                                  boolean includeSourceSql,
                                                  ExportObserver observer) throws IOException {
        long totalExpected = 0L;
        for (ExportTarget target : targets) {
            totalExpected += target.rowIndices().size();
        }
        ProgressReporter reporter = new ProgressReporter(observer, totalExpected);
        List<List<ExportTarget>> workbookGroups = groupExcelWorkbooks(targets);
        long[] writtenRows = new long[] { 0L };
        int[] totalSheets = new int[] { 0 };
        if (workbookGroups.size() <= 1) {
            writeLoadedExcelWorkbook(targets, output, options, includeSourceSql, observer, reporter,
                    writtenRows, totalSheets, true);
            return new ExportSummary(writtenRows[0], Math.max(1, totalSheets[0]));
        }
        ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8);
        Set<String> usedEntries = new HashSet<String>();
        for (int groupIndex = 0; groupIndex < workbookGroups.size(); groupIndex++) {
            checkCancelled(observer);
            List<ExportTarget> group = workbookGroups.get(groupIndex);
            String entryName = uniqueZipExcelEntryName(group, groupIndex, usedEntries);
            zip.putNextEntry(new ZipEntry(entryName));
            writeLoadedExcelWorkbook(group, new NonClosingOutputStream(zip), options, includeSourceSql, observer,
                    reporter, writtenRows, totalSheets, false);
            zip.closeEntry();
            int packPercent = ((groupIndex + 1) * 90) / workbookGroups.size();
            observer.onProgress(writtenRows[0], Math.max(1, totalSheets[0]), "packing", packPercent);
        }
        zip.finish();
        observer.onProgress(writtenRows[0], Math.max(1, totalSheets[0]), "packing", 100);
        return new ExportSummary(writtenRows[0], Math.max(1, totalSheets[0]));
    }

    private void writeLoadedExcelWorkbook(List<ExportTarget> targets, OutputStream output,
                                          ResultExportHeaderOptions options,
                                          boolean includeSourceSql,
                                          ExportObserver observer,
                                          ProgressReporter reporter,
                                          long[] writtenRows,
                                          int[] totalSheets,
                                          boolean reportPacking) throws IOException {
        SXSSFWorkbook workbook = new SXSSFWorkbook(100);
        workbook.setCompressTempFiles(true);
        try {
            ExcelStylePalette palette = new ExcelStylePalette(workbook, options);
            Set<String> usedSheetNames = new HashSet<String>();
            List<SqlSheetEntry> sqlEntries = new ArrayList<SqlSheetEntry>(targets.size());
            for (int index = 0; index < targets.size(); index++) {
                checkCancelled(observer);
                ExportTarget target = targets.get(index);
                StatementResult result = target.source();
                validateColumns(result.columns().size(), target.columnIndices());
                validateRows(result.rows().size(), target.rowIndices());
                if (target.columnIndices().size() > EXCEL_COLUMN_LIMIT) {
                    throw new IOException("结果字段数超过 Excel 限制");
                }
                List<String> names = new ArrayList<String>(target.columnIndices().size());
                for (Integer column : target.columnIndices()) {
                    names.add(result.columns().get(column));
                }
                List<String> remarks = resolveLoadedRemarks(result, target.columnRemarks(), target.columnIndices());
                HeaderLayout layout = options.buildHeaderLayout(names, remarks);
                String preferredName = target.sheetName().isEmpty() ? target.title() : target.sheetName();
                String baseSheetName = resolveExcelBaseName(preferredName, index, targets.size());
                SheetState state = new SheetState(workbook, palette, layout, options,
                        target.columnIndices().size(), baseSheetName, usedSheetNames);
                int baseSheets = totalSheets[0];
                sqlEntries.add(new SqlSheetEntry(state.firstSheetName(), result.sql()));
                for (Integer rowIndex : target.rowIndices()) {
                    checkCancelled(observer);
                    int beforeSheets = state.sheetCount();
                    state.write(valueAt(result.rows().get(rowIndex), target.columnIndices()));
                    writtenRows[0]++;
                    totalSheets[0] = baseSheets + state.sheetCount();
                    reporter.onRow(writtenRows[0], totalSheets[0], state.sheetCount() > beforeSheets);
                }
                totalSheets[0] = baseSheets + state.sheetCount();
            }
            if (includeSourceSql) {
                appendSourceSqlSheet(workbook, palette, sqlEntries, usedSheetNames);
            }
            checkCancelled(observer);
            if (reportPacking) {
                observer.onProgress(writtenRows[0], Math.max(1, totalSheets[0]), "packing", 50);
            }
            workbook.write(output);
            if (reportPacking) {
                observer.onProgress(writtenRows[0], Math.max(1, totalSheets[0]), "packing", 100);
            }
        } finally {
            workbook.dispose();
            workbook.close();
        }
    }

    private ExportSummary writeFullExcelTargets(DatabaseSession session, List<ExportTarget> targets, OutputStream output,
                                                ResultExportHeaderOptions options,
                                                boolean includeSourceSql,
                                                ExportObserver observer) throws SQLException, IOException {
        ProgressReporter reporter = new ProgressReporter(observer, -1L);
        List<List<ExportTarget>> workbookGroups = groupExcelWorkbooks(targets);
        long[] writtenRows = new long[] { 0L };
        int[] totalSheets = new int[] { 0 };
        if (workbookGroups.size() <= 1) {
            writeFullExcelWorkbook(session, targets, output, options, includeSourceSql, observer, reporter,
                    writtenRows, totalSheets, true);
            return new ExportSummary(writtenRows[0], Math.max(1, totalSheets[0]));
        }
        ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8);
        Set<String> usedEntries = new HashSet<String>();
        for (int groupIndex = 0; groupIndex < workbookGroups.size(); groupIndex++) {
            checkCancelled(observer);
            List<ExportTarget> group = workbookGroups.get(groupIndex);
            String entryName = uniqueZipExcelEntryName(group, groupIndex, usedEntries);
            zip.putNextEntry(new ZipEntry(entryName));
            writeFullExcelWorkbook(session, group, new NonClosingOutputStream(zip), options, includeSourceSql, observer,
                    reporter, writtenRows, totalSheets, false);
            zip.closeEntry();
            int packPercent = ((groupIndex + 1) * 90) / workbookGroups.size();
            observer.onProgress(writtenRows[0], Math.max(1, totalSheets[0]), "packing", packPercent);
        }
        zip.finish();
        observer.onProgress(writtenRows[0], Math.max(1, totalSheets[0]), "packing", 100);
        return new ExportSummary(writtenRows[0], Math.max(1, totalSheets[0]));
    }

    private void writeFullExcelWorkbook(DatabaseSession session, List<ExportTarget> targets, OutputStream output,
                                        ResultExportHeaderOptions options,
                                        boolean includeSourceSql,
                                        ExportObserver observer,
                                        ProgressReporter reporter,
                                        long[] writtenRows,
                                        int[] totalSheets,
                                        boolean reportPacking) throws SQLException, IOException {
        SXSSFWorkbook workbook = new SXSSFWorkbook(100);
        workbook.setCompressTempFiles(true);
        try {
            ExcelStylePalette palette = new ExcelStylePalette(workbook, options);
            Set<String> usedSheetNames = new HashSet<String>();
            List<SqlSheetEntry> sqlEntries = new ArrayList<SqlSheetEntry>(targets.size());
            for (int targetIndex = 0; targetIndex < targets.size(); targetIndex++) {
                checkCancelled(observer);
                ExportTarget target = targets.get(targetIndex);
                StatementResult source = target.source();
                try (StreamingQuery query = openStreamingQuery(session, source.sql(), observer)) {
                    ResultSet resultSet = query.resultSet();
                    ResultSetMetaData metadata = resultSet.getMetaData();
                    int count = metadata.getColumnCount();
                    if (count > EXCEL_COLUMN_LIMIT) {
                        throw new IOException("结果字段数超过 Excel 限制");
                    }
                    List<String> names = new ArrayList<String>(count);
                    for (int index = 1; index <= count; index++) {
                        names.add(metadata.getColumnLabel(index));
                    }
                    List<String> remarks = resolveFullRemarks(source, target.columnRemarks(), names);
                    HeaderLayout layout = options.buildHeaderLayout(names, remarks);
                    String preferredName = target.sheetName().isEmpty() ? target.title() : target.sheetName();
                    String baseSheetName = resolveExcelBaseName(preferredName, targetIndex, targets.size());
                    SheetState state = new SheetState(workbook, palette, layout, options, count,
                            baseSheetName, usedSheetNames);
                    int baseSheets = totalSheets[0];
                    sqlEntries.add(new SqlSheetEntry(state.firstSheetName(), source.sql()));
                    reporter.forceReport(writtenRows[0], baseSheets + state.sheetCount());
                    while (resultSet.next()) {
                        checkCancelled(observer);
                        List<String> values = new ArrayList<String>(count);
                        for (int index = 1; index <= count; index++) {
                            values.add(QueryRunner.displayValue(resultSet.getObject(index)));
                        }
                        int beforeSheets = state.sheetCount();
                        state.write(values);
                        writtenRows[0]++;
                        totalSheets[0] = baseSheets + state.sheetCount();
                        reporter.onRow(writtenRows[0], totalSheets[0], state.sheetCount() > beforeSheets);
                    }
                    totalSheets[0] = baseSheets + state.sheetCount();
                }
            }
            if (includeSourceSql) {
                appendSourceSqlSheet(workbook, palette, sqlEntries, usedSheetNames);
            }
            checkCancelled(observer);
            if (reportPacking) {
                observer.onProgress(writtenRows[0], Math.max(1, totalSheets[0]), "packing", 50);
            }
            workbook.write(output);
            if (reportPacking) {
                observer.onProgress(writtenRows[0], Math.max(1, totalSheets[0]), "packing", 100);
            }
        } finally {
            workbook.dispose();
            workbook.close();
        }
    }

    private ExportSummary writeLoadedCsvTargets(List<ExportTarget> targets, OutputStream output,
                                                ResultExportHeaderOptions options,
                                                ExportObserver observer) throws IOException {
        long totalExpected = 0L;
        for (ExportTarget target : targets) {
            totalExpected += target.rowIndices().size();
        }
        ProgressReporter reporter = new ProgressReporter(observer, totalExpected);
        long[] writtenRows = new long[] { 0L };
        if (targets.size() == 1) {
            writeSingleLoadedCsv(targets.get(0), output, options, observer, reporter, writtenRows);
            return new ExportSummary(writtenRows[0], 1);
        }
        ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8);
        Set<String> usedEntries = new HashSet<String>();
        for (int index = 0; index < targets.size(); index++) {
            checkCancelled(observer);
            ExportTarget target = targets.get(index);
            String entryName = uniqueZipCsvEntryName(target.title(), index, usedEntries);
            zip.putNextEntry(new ZipEntry(entryName));
            writeSingleLoadedCsv(target, new NonClosingOutputStream(zip), options, observer, reporter, writtenRows);
            zip.closeEntry();
        }
        observer.onProgress(writtenRows[0], targets.size(), "packing", 80);
        zip.finish();
        observer.onProgress(writtenRows[0], targets.size(), "packing", 100);
        return new ExportSummary(writtenRows[0], targets.size());
    }

    private void writeSingleLoadedCsv(ExportTarget target, OutputStream output,
                                      ResultExportHeaderOptions options,
                                      ExportObserver observer,
                                      ProgressReporter reporter,
                                      long[] writtenRows) throws IOException {
        StatementResult result = target.source();
        List<Integer> rowIndices = target.rowIndices();
        List<Integer> columnIndices = target.columnIndices();
        validateColumns(result.columns().size(), columnIndices);
        validateRows(result.rows().size(), rowIndices);
        List<String> names = new ArrayList<String>(columnIndices.size());
        for (Integer column : columnIndices) {
            names.add(result.columns().get(column));
        }
        List<String> remarks = resolveLoadedRemarks(result, target.columnRemarks(), columnIndices);
        HeaderLayout layout = options.buildHeaderLayout(names, remarks);
        try (CSVPrinter printer = new CSVPrinter(new OutputStreamWriter(output, StandardCharsets.UTF_8),
                CSVFormat.DEFAULT.builder().setRecordSeparator(System.lineSeparator()).get())) {
            printer.printRecord(layout.row1());
            if (layout.row2() != null) {
                printer.printRecord(layout.row2());
            }
            for (Integer rowIndex : rowIndices) {
                checkCancelled(observer);
                List<String> values = new ArrayList<String>(columnIndices.size());
                List<String> row = result.rows().get(rowIndex);
                for (Integer column : columnIndices) {
                    String value = column < row.size() ? row.get(column) : null;
                    values.add(value == null ? CsvService.NULL_VALUE : value);
                }
                printer.printRecord(values);
                writtenRows[0]++;
                reporter.onRow(writtenRows[0], 1, false);
            }
        }
    }

    private ExportSummary writeFullCsvTargets(DatabaseSession session, List<ExportTarget> targets, OutputStream output,
                                              ResultExportHeaderOptions options,
                                              ExportObserver observer) throws SQLException, IOException {
        ProgressReporter reporter = new ProgressReporter(observer, -1L);
        long[] writtenRows = new long[] { 0L };
        if (targets.size() == 1) {
            writeSingleFullCsv(session, targets.get(0), output, options, observer, reporter, writtenRows);
            return new ExportSummary(writtenRows[0], 1);
        }
        ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8);
        Set<String> usedEntries = new HashSet<String>();
        for (int index = 0; index < targets.size(); index++) {
            checkCancelled(observer);
            ExportTarget target = targets.get(index);
            String entryName = uniqueZipCsvEntryName(target.title(), index, usedEntries);
            zip.putNextEntry(new ZipEntry(entryName));
            writeSingleFullCsv(session, target, new NonClosingOutputStream(zip), options, observer, reporter, writtenRows);
            zip.closeEntry();
        }
        observer.onProgress(writtenRows[0], targets.size(), "packing", 80);
        zip.finish();
        observer.onProgress(writtenRows[0], targets.size(), "packing", 100);
        return new ExportSummary(writtenRows[0], targets.size());
    }

    private void writeSingleFullCsv(DatabaseSession session, ExportTarget target, OutputStream output,
                                    ResultExportHeaderOptions options,
                                    ExportObserver observer,
                                    ProgressReporter reporter,
                                    long[] writtenRows) throws SQLException, IOException {
        StatementResult source = target.source();
        try (StreamingQuery query = openStreamingQuery(session, source.sql(), observer);
             CSVPrinter printer = new CSVPrinter(new OutputStreamWriter(output, StandardCharsets.UTF_8),
                     CSVFormat.DEFAULT.builder().setRecordSeparator(System.lineSeparator()).get())) {
            ResultSet resultSet = query.resultSet();
            ResultSetMetaData metadata = resultSet.getMetaData();
            int columnCount = metadata.getColumnCount();
            List<String> names = new ArrayList<String>(columnCount);
            for (int index = 1; index <= columnCount; index++) {
                names.add(metadata.getColumnLabel(index));
            }
            if (options.mode() == ResultExportHeaderOptions.HeaderMode.NAME) {
                printer.printRecord(names);
            } else {
                List<String> remarks = resolveFullRemarks(source, target.columnRemarks(), names);
                HeaderLayout layout = options.buildHeaderLayout(names, remarks);
                printer.printRecord(layout.row1());
                if (layout.row2() != null) {
                    printer.printRecord(layout.row2());
                }
            }
            while (resultSet.next()) {
                checkCancelled(observer);
                List<String> values = new ArrayList<String>(columnCount);
                for (int index = 1; index <= columnCount; index++) {
                    String display = QueryRunner.displayValue(resultSet.getObject(index));
                    values.add(display == null ? CsvService.NULL_VALUE : display);
                }
                printer.printRecord(values);
                writtenRows[0]++;
                if (writtenRows[0] % PROGRESS_REPORT_ROW_INTERVAL == 0) {
                    printer.flush();
                }
                reporter.onRow(writtenRows[0], 1, false);
            }
        }
    }

    private ExportSummary writeLoadedSqlTargets(List<ExportTarget> targets, OutputStream output, SqlDialect dialect,
                                                boolean includeSourceSql, ExportObserver observer)
            throws IOException {
        long totalExpected = 0L;
        for (ExportTarget target : targets) {
            totalExpected += target.rowIndices().size();
        }
        ProgressReporter reporter = new ProgressReporter(observer, totalExpected);
        long[] writtenRows = new long[] { 0L };
        if (targets.size() == 1) {
            ExportTarget single = targets.get(0);
            try (Writer writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
                if (includeSourceSql) {
                    writeSourceSqlComment(writer, single.source().sql());
                }
                writeLoadedSqlSingle(single.source(), writer, single.rowIndices(), single.columnIndices(),
                        dialect, observer, reporter, writtenRows);
            }
            return new ExportSummary(writtenRows[0], 1);
        }
        List<ExportTarget> supported = new ArrayList<ExportTarget>();
        for (ExportTarget target : targets) {
            validateColumns(target.source().columns().size(), target.columnIndices());
            validateRows(target.source().rows().size(), target.rowIndices());
            if (canExportSql(target.source(), target.columnIndices(), dialect)) {
                supported.add(target);
            }
        }
        if (supported.isEmpty()) {
            throw new IOException("当前结果均无法可靠映射到单一目标表");
        }
        try (Writer writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
            for (int index = 0; index < supported.size(); index++) {
                checkCancelled(observer);
                ExportTarget target = supported.get(index);
                if (index > 0) {
                    writer.write('\n');
                }
                String label = target.title().isEmpty() ? ("结果 " + (index + 1)) : target.title();
                String table = unquoteIdentifier(tableName(target.source().mutationTarget().qualifiedName()));
                writer.write("-- === " + label + " (" + table + ") ===\n");
                if (includeSourceSql) {
                    writeSourceSqlComment(writer, target.source().sql());
                }
                writeLoadedSqlSingle(target.source(), writer, target.rowIndices(), target.columnIndices(),
                        dialect, observer, reporter, writtenRows);
            }
        }
        return new ExportSummary(writtenRows[0], supported.size());
    }

    private ExportSummary writeFullSqlTargets(DatabaseSession session, List<ExportTarget> targets, OutputStream output,
                                              SqlDialect dialect, boolean includeSourceSql,
                                              ExportObserver observer) throws SQLException, IOException {
        ProgressReporter reporter = new ProgressReporter(observer, -1L);
        long[] writtenRows = new long[] { 0L };
        if (targets.size() == 1) {
            ExportTarget single = targets.get(0);
            try (Writer writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
                if (includeSourceSql) {
                    writeSourceSqlComment(writer, single.source().sql());
                }
                writeFullSqlSingle(session, single.source(), writer, dialect, observer, reporter, writtenRows);
            }
            return new ExportSummary(writtenRows[0], 1);
        }
        List<ExportTarget> supported = new ArrayList<ExportTarget>();
        for (ExportTarget target : targets) {
            List<Integer> allCols = allColumnIndices(target.source());
            if (canExportSql(target.source(), allCols, dialect)) {
                supported.add(target);
            }
        }
        if (supported.isEmpty()) {
            throw new IOException("当前结果均无法可靠映射到单一目标表");
        }
        try (Writer writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
            for (int index = 0; index < supported.size(); index++) {
                checkCancelled(observer);
                ExportTarget target = supported.get(index);
                if (index > 0) {
                    writer.write('\n');
                }
                String label = target.title().isEmpty() ? ("结果 " + (index + 1)) : target.title();
                String table = unquoteIdentifier(tableName(target.source().mutationTarget().qualifiedName()));
                writer.write("-- === " + label + " (" + table + ") ===\n");
                if (includeSourceSql) {
                    writeSourceSqlComment(writer, target.source().sql());
                }
                writeFullSqlSingle(session, target.source(), writer, dialect, observer, reporter, writtenRows);
            }
        }
        return new ExportSummary(writtenRows[0], supported.size());
    }

    private static void writeSourceSqlComment(Writer writer, String sql) throws IOException {
        if (sql == null || sql.trim().isEmpty()) {
            return;
        }
        writer.write("-- 原始 SQL:\n");
        String normalized = sql.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        for (String line : lines) {
            writer.write("-- " + line + "\n");
        }
        writer.write('\n');
    }

    private void writeLoadedSqlSingle(StatementResult result, Writer writer, List<Integer> rowIndices,
                                      List<Integer> columnIndices, SqlDialect dialect,
                                      ExportObserver observer, ProgressReporter reporter,
                                      long[] writtenRows) throws IOException {
        validateColumns(result.columns().size(), columnIndices);
        validateRows(result.rows().size(), rowIndices);
        if (!canExportSql(result, columnIndices, dialect)) {
            throw new IOException("当前结果无法可靠映射到单一目标表");
        }
        Map<Integer, ResultMutationTarget.Column> targetColumns = targetColumns(result.mutationTarget());
        List<ResultMutationTarget.Column> columns = new ArrayList<ResultMutationTarget.Column>();
        for (Integer index : columnIndices) {
            columns.add(targetColumns.get(index));
        }
        writeSqlRows(writer, result.mutationTarget(), columns, rowIndices,
                row -> result.rows().get(row), dialect, observer, reporter, writtenRows);
    }

    private void writeFullSqlSingle(DatabaseSession session, StatementResult source, Writer writer,
                                    SqlDialect dialect, ExportObserver observer,
                                    ProgressReporter reporter, long[] writtenRows) throws SQLException, IOException {
        List<Integer> indices = allColumnIndices(source);
        if (!canExportSql(source, indices, dialect)) {
            throw new IOException("当前结果无法可靠映射到单一目标表");
        }
        Map<Integer, ResultMutationTarget.Column> targetColumns = targetColumns(source.mutationTarget());
        List<ResultMutationTarget.Column> columns = new ArrayList<ResultMutationTarget.Column>();
        for (Integer index : indices) {
            columns.add(targetColumns.get(index));
        }
        try (StreamingQuery query = openStreamingQuery(session, source.sql(), observer)) {
            ResultSet resultSet = query.resultSet();
            ResultSetMetaData metadata = resultSet.getMetaData();
            if (metadata.getColumnCount() != indices.size()) {
                throw new IOException("重新执行后的结果字段数已变化，无法生成 SQL 文件");
            }
            for (int index = 0; index < indices.size(); index++) {
                String label = metadata.getColumnLabel(index + 1);
                if (!source.columns().get(index).equals(label)) {
                    throw new IOException("重新执行后的结果字段已变化，无法生成 SQL 文件");
                }
            }
            while (resultSet.next()) {
                checkCancelled(observer);
                List<String> row = new ArrayList<String>(indices.size());
                for (int index = 1; index <= metadata.getColumnCount(); index++) {
                    row.add(QueryRunner.displayValue(resultSet.getObject(index)));
                }
                writeSqlRow(writer, source.mutationTarget(), columns, row, dialect);
                writtenRows[0]++;
                if (writtenRows[0] % PROGRESS_REPORT_ROW_INTERVAL == 0) {
                    writer.flush();
                }
                reporter.onRow(writtenRows[0], 1, false);
            }
        }
    }

    private void writeSqlRows(Writer writer, ResultMutationTarget target,
                              List<ResultMutationTarget.Column> columns, Iterable<Integer> rows,
                              RowValues values, SqlDialect dialect,
                              ExportObserver observer, ProgressReporter reporter,
                              long[] writtenRows) throws IOException {
        for (Integer rowIndex : rows) {
            checkCancelled(observer);
            writeSqlRow(writer, target, columns, values.values(rowIndex), dialect);
            writtenRows[0]++;
            reporter.onRow(writtenRows[0], 1, false);
        }
    }

    private void writeSqlRow(Writer writer, ResultMutationTarget target,
                             List<ResultMutationTarget.Column> columns, List<String> row,
                             SqlDialect dialect) throws IOException {
        StringBuilder sql = new StringBuilder("insert into ").append(identifier(dialect,
                unquoteIdentifier(tableName(target.qualifiedName())), tableName(target.qualifiedName()))).append('(');
        for (int index = 0; index < columns.size(); index++) {
            if (index > 0) {
                sql.append(", ");
            }
            ResultMutationTarget.Column column = columns.get(index);
            sql.append(identifier(dialect, column.name(), column.quotedName()));
        }
        sql.append(") values(");
        for (int index = 0; index < columns.size(); index++) {
            if (index > 0) {
                sql.append(", ");
            }
            String value = index < row.size() ? row.get(index) : null;
            sql.append(sqlLiteral(dialect, value, columns.get(index).jdbcType()));
        }
        writer.write(sql.append(");\n").toString());
    }

    private static List<Integer> allColumnIndices(StatementResult source) {
        List<Integer> indices = new ArrayList<Integer>(source.columns().size());
        for (int index = 0; index < source.columns().size(); index++) {
            indices.add(index);
        }
        return indices;
    }

    private static List<String> resolveLoadedRemarks(StatementResult result, List<String> overrideRemarks,
                                                     List<Integer> columnIndices) {
        List<ResultColumn> details = result.columnDetails();
        List<String> remarks = new ArrayList<String>(columnIndices.size());
        for (Integer columnIndex : columnIndices) {
            String value = "";
            if (details != null && columnIndex < details.size()) {
                String serverRemark = details.get(columnIndex).remarks();
                if (serverRemark != null && !serverRemark.trim().isEmpty()) {
                    value = serverRemark;
                }
            }
            if (value.isEmpty() && overrideRemarks != null && columnIndex < overrideRemarks.size()) {
                String clientRemark = overrideRemarks.get(columnIndex);
                if (clientRemark != null && !clientRemark.trim().isEmpty()) {
                    value = clientRemark;
                }
            }
            remarks.add(value);
        }
        return remarks;
    }

    private static List<String> resolveFullRemarks(StatementResult source, List<String> overrideRemarks,
                                                   List<String> runtimeColumnNames) {
        List<String> remarks = new ArrayList<String>(runtimeColumnNames.size());
        List<ResultColumn> details = source.columnDetails();
        boolean indexAligned = runtimeColumnNames.size() == source.columns().size();
        for (int index = 0; index < runtimeColumnNames.size(); index++) {
            String value = "";
            int matchedIndex = indexAligned ? index : findColumnIndex(source.columns(), runtimeColumnNames.get(index));
            if (matchedIndex >= 0) {
                if (details != null && matchedIndex < details.size()) {
                    String serverRemark = details.get(matchedIndex).remarks();
                    if (serverRemark != null && !serverRemark.trim().isEmpty()) {
                        value = serverRemark;
                    }
                }
                if (value.isEmpty() && overrideRemarks != null && matchedIndex < overrideRemarks.size()) {
                    String clientRemark = overrideRemarks.get(matchedIndex);
                    if (clientRemark != null && !clientRemark.trim().isEmpty()) {
                        value = clientRemark;
                    }
                }
            }
            remarks.add(value);
        }
        return remarks;
    }

    private static int findColumnIndex(List<String> columns, String targetName) {
        if (columns == null || targetName == null) {
            return -1;
        }
        for (int index = 0; index < columns.size(); index++) {
            if (targetName.equalsIgnoreCase(columns.get(index))) {
                return index;
            }
        }
        return -1;
    }

    private static String resolveExcelBaseName(String title, int targetIndex, int totalTargets) {
        String clean = title == null ? "" : title.trim();
        if (!clean.isEmpty()) {
            return clean;
        }
        return totalTargets <= 1 ? "结果" : "结果 " + (targetIndex + 1);
    }

    private static String uniqueZipCsvEntryName(String title, int index, Set<String> usedEntries) {
        String clean = title == null ? "" : title.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]+", "_").trim();
        if (clean.isEmpty()) {
            clean = "result-" + (index + 1);
        }
        String prefix = String.format(Locale.ROOT, "%02d_", index + 1);
        String candidate = prefix + clean + ".csv";
        int suffix = 2;
        while (!usedEntries.add(candidate.toLowerCase(Locale.ROOT))) {
            candidate = prefix + clean + "_" + suffix + ".csv";
            suffix++;
        }
        return candidate;
    }

    private static String uniqueZipExcelEntryName(List<ExportTarget> group, int groupIndex, Set<String> usedEntries) {
        String rawName = "";
        if (group != null) {
            for (ExportTarget target : group) {
                if (target != null && !target.sheetName().isEmpty()) {
                    rawName = target.sheetName();
                    break;
                }
            }
            if (rawName.isEmpty()) {
                if (group.size() == 1) {
                    rawName = group.get(0).title();
                } else {
                    rawName = "工作簿 " + (groupIndex + 1);
                }
            }
        }
        String clean = rawName == null ? "" : rawName.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]+", "_").trim();
        if (clean.isEmpty()) {
            clean = "workbook-" + (groupIndex + 1);
        }
        String prefix = String.format(Locale.ROOT, "%02d_", groupIndex + 1);
        String candidate = prefix + clean + ".xlsx";
        int suffix = 2;
        while (!usedEntries.add(candidate.toLowerCase(Locale.ROOT))) {
            candidate = prefix + clean + "_" + suffix + ".xlsx";
            suffix++;
        }
        return candidate;
    }

    private static String uniqueSheetName(String baseName, int partIndex, Set<String> usedSheetNames) {
        String sanitized = (baseName == null ? "" : baseName).replaceAll("[\\\\/*?:\\[\\]]+", "_").trim();
        while (sanitized.startsWith("'")) {
            sanitized = sanitized.substring(1).trim();
        }
        while (sanitized.endsWith("'")) {
            sanitized = sanitized.substring(0, sanitized.length() - 1).trim();
        }
        if (sanitized.isEmpty()) {
            sanitized = "结果";
        }
        String partSuffix = partIndex == 0 ? "" : "_" + (partIndex + 1);
        String candidate = trimSheetBase(sanitized, 31 - partSuffix.length()) + partSuffix;
        int dedup = 2;
        while (!usedSheetNames.add(candidate.toLowerCase(Locale.ROOT))) {
            String dedupSuffix = partSuffix + "_" + dedup;
            candidate = trimSheetBase(sanitized, 31 - dedupSuffix.length()) + dedupSuffix;
            dedup++;
        }
        return candidate;
    }

    private static String trimSheetBase(String text, int maxLength) {
        if (maxLength <= 0) {
            return "";
        }
        if (text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength).trim();
    }

    private static String sqlLiteral(SqlDialect dialect, String value, int jdbcType) {
        if (value == null) {
            return "NULL";
        }
        if ((jdbcType == Types.BINARY || jdbcType == Types.VARBINARY || jdbcType == Types.LONGVARBINARY
                || jdbcType == Types.BLOB) && value.matches("(?i)^0x[0-9a-f]+$")) {
            if (dialect.id().contains("oracle")) {
                return "HEXTORAW('" + value.substring(2) + "')";
            }
            if (dialect.id().contains("sqlite")) {
                return "X'" + value.substring(2) + "'";
            }
            return value;
        }
        if ((jdbcType == Types.TINYINT || jdbcType == Types.SMALLINT || jdbcType == Types.INTEGER
                || jdbcType == Types.BIGINT || jdbcType == Types.FLOAT || jdbcType == Types.REAL
                || jdbcType == Types.DOUBLE || jdbcType == Types.NUMERIC || jdbcType == Types.DECIMAL)
                && value.matches("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?")) {
            return value;
        }
        if (jdbcType == Types.BOOLEAN || jdbcType == Types.BIT) {
            if ("true".equalsIgnoreCase(value) || "1".equals(value)) {
                return dialect.id().contains("oracle") ? "1" : "TRUE";
            }
            if ("false".equalsIgnoreCase(value) || "0".equals(value)) {
                return dialect.id().contains("oracle") ? "0" : "FALSE";
            }
        }
        if (dialect.id().contains("oracle") && jdbcType == Types.DATE
                && value.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return "DATE '" + value + "'";
        }
        if (dialect.id().contains("oracle")
                && (jdbcType == Types.TIME || jdbcType == Types.TIMESTAMP || jdbcType == 2013 || jdbcType == 2014)
                && value.matches("\\d{4}-\\d{2}-\\d{2}[ T].*")) {
            return "TIMESTAMP '" + value.replace('T', ' ') + "'";
        }
        return dialect.sqlLiteral(value, jdbcType);
    }

    private static List<String> valueAt(List<String> row, List<Integer> indices) {
        List<String> values = new ArrayList<String>(indices.size());
        for (Integer index : indices) {
            values.add(index == null || index >= row.size() ? null : row.get(index));
        }
        return values;
    }

    private static Map<Integer, ResultMutationTarget.Column> targetColumns(ResultMutationTarget target) {
        Map<Integer, ResultMutationTarget.Column> result = new HashMap<Integer, ResultMutationTarget.Column>();
        for (ResultMutationTarget.Column column : target.columns()) {
            result.put(column.resultIndex(), column);
        }
        return result;
    }

    private static String tableName(String qualifiedName) {
        if (qualifiedName == null) {
            return "";
        }
        boolean single = false;
        boolean doubleQuote = false;
        boolean backtick = false;
        boolean bracket = false;
        int start = 0;
        for (int index = 0; index < qualifiedName.length(); index++) {
            char value = qualifiedName.charAt(index);
            if (value == '\'' && !doubleQuote && !backtick && !bracket) {
                single = !single;
            } else if (value == '"' && !single && !backtick && !bracket) {
                doubleQuote = !doubleQuote;
            } else if (value == '`' && !single && !doubleQuote && !bracket) {
                backtick = !backtick;
            } else if (value == '[' && !single && !doubleQuote && !backtick) {
                bracket = true;
            } else if (value == ']' && bracket) {
                bracket = false;
            } else if (value == '.' && !single && !doubleQuote && !backtick && !bracket) {
                start = index + 1;
            }
        }
        return qualifiedName.substring(Math.min(start, qualifiedName.length())).trim();
    }

    private static String identifier(SqlDialect dialect, String logicalName, String quotedName) {
        String value = logicalName == null ? "" : logicalName.trim();
        String quoted = quotedName == null ? "" : quotedName.trim();
        if (value.matches("[A-Za-z_][A-Za-z0-9_$]*")
                && !dialect.keywords().contains(value.toUpperCase(Locale.ROOT))) {
            String rawQuoted = unquoteIdentifier(quoted);
            // Preserve explicitly quoted mixed-case identifiers whose spelling is significant.
            if (quoted.isEmpty() || rawQuoted.equals(value)
                    && ((rawQuoted.equals(rawQuoted.toLowerCase(Locale.ROOT))
                    && unquotedLowercaseEquivalent(dialect))
                    || (rawQuoted.equals(rawQuoted.toUpperCase(Locale.ROOT))
                    && foldsUppercaseIdentifiers(dialect)))) {
                return value;
            }
        }
        return quoted.isEmpty() ? dialect.quoteIdentifier(value) : quoted;
    }

    private static boolean foldsUppercaseIdentifiers(SqlDialect dialect) {
        String id = dialect == null || dialect.id() == null ? "" : dialect.id().toLowerCase(Locale.ROOT);
        return id.contains("mysql") || id.contains("oracle");
    }

    private static boolean unquotedLowercaseEquivalent(SqlDialect dialect) {
        String id = dialect == null || dialect.id() == null ? "" : dialect.id().toLowerCase(Locale.ROOT);
        return id.contains("mysql") || id.contains("postgres") || id.contains("sqlite");
    }

    private static String unquoteIdentifier(String value) {
        if (value == null || value.length() < 2) {
            return value == null ? "" : value;
        }
        char first = value.charAt(0);
        char last = value.charAt(value.length() - 1);
        if ((first == '`' && last == '`') || (first == '"' && last == '"')) {
            return value.substring(1, value.length() - 1);
        }
        if (first == '[' && last == ']') {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static boolean sameIdentifier(String left, String right) {
        return unquoteIdentifier(left == null ? "" : left.trim())
                .equalsIgnoreCase(unquoteIdentifier(right == null ? "" : right.trim()));
    }

    private static void validateRows(int size, List<Integer> rows) {
        if (rows == null) {
            throw new IllegalArgumentException("导出行范围不能为空");
        }
        HashSet<Integer> seen = new HashSet<Integer>();
        for (Integer index : rows) {
            if (index == null || index < 0 || index >= size) {
                throw new IllegalArgumentException("导出行范围已过期");
            }
            if (!seen.add(index)) {
                throw new IllegalArgumentException("导出行范围不能重复");
            }
        }
    }

    private static void validateColumns(int size, List<Integer> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("至少选择一个导出字段");
        }
        HashSet<Integer> seen = new HashSet<Integer>();
        for (Integer index : columns) {
            if (index == null || index < 0 || index >= size) {
                throw new IllegalArgumentException("导出字段范围已过期");
            }
            if (!seen.add(index)) {
                throw new IllegalArgumentException("导出字段范围不能重复");
            }
        }
    }

    private static void appendSourceSqlSheet(SXSSFWorkbook workbook, ExcelStylePalette palette,
                                             List<SqlSheetEntry> entries, Set<String> usedSheetNames) {
        String sheetName = uniqueSheetName("SQL", 0, usedSheetNames);
        Sheet sheet = workbook.createSheet(sheetName);
        Row header = sheet.createRow(0);
        header.setHeightInPoints(22f);
        Cell nameHeader = header.createCell(0);
        nameHeader.setCellStyle(palette.headerRow1Style);
        nameHeader.setCellValue("Sheet 名称");
        Cell sqlHeader = header.createCell(1);
        sqlHeader.setCellStyle(palette.headerRow1Style);
        sqlHeader.setCellValue("原始 SQL");

        int rowIndex = 1;
        for (SqlSheetEntry entry : entries) {
            List<String> chunks = splitExcelTextChunks(entry.sql() == null ? "" : entry.sql());
            for (int i = 0; i < chunks.size(); i++) {
                if (rowIndex >= EXCEL_MAX_ROWS) {
                    break;
                }
                Row row = sheet.createRow(rowIndex++);
                String chunk = chunks.get(i);
                int lines = countLines(chunk);
                row.setHeightInPoints(Math.min(240f, Math.max(24f, lines * 15f + 8f)));

                Cell nameCell = row.createCell(0);
                nameCell.setCellStyle(palette.textStyle);
                nameCell.setCellValue(i == 0 ? ResultExportHeaderOptions.clampExcelLength(entry.sheetName()) : "");

                Cell sqlCell = row.createCell(1);
                sqlCell.setCellStyle(palette.sqlTextStyle);
                sqlCell.setCellValue(chunk);
            }
        }
        sheet.setColumnWidth(0, 28 * 256);
        sheet.setColumnWidth(1, 96 * 256);
        sheet.createFreezePane(0, 1);
    }

    private static List<String> splitExcelTextChunks(String text) {
        int limit = ResultExportHeaderOptions.EXCEL_CELL_TEXT_LIMIT;
        if (text == null || text.isEmpty()) {
            return Collections.singletonList("");
        }
        if (text.length() <= limit) {
            return Collections.singletonList(text);
        }
        List<String> chunks = new ArrayList<String>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + limit);
            if (end < text.length()) {
                int newline = text.lastIndexOf('\n', end - 1);
                if (newline > start) {
                    end = newline + 1;
                }
            }
            chunks.add(text.substring(start, end));
            start = end;
        }
        return chunks;
    }

    private static int countLines(String text) {
        if (text == null || text.isEmpty()) {
            return 1;
        }
        int lines = 1;
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) == '\n') {
                lines++;
            }
        }
        return lines;
    }

    private static final class SqlSheetEntry {
        private final String sheetName;
        private final String sql;

        private SqlSheetEntry(String sheetName, String sql) {
            this.sheetName = sheetName;
            this.sql = sql;
        }

        private String sheetName() {
            return sheetName;
        }

        private String sql() {
            return sql;
        }
    }

    private interface RowValues {
        List<String> values(int rowIndex);
    }

    private static final class NonClosingOutputStream extends FilterOutputStream {
        private NonClosingOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] bytes, int off, int len) throws IOException {
            out.write(bytes, off, len);
        }

        @Override
        public void close() throws IOException {
            out.flush();
        }
    }

    private static final class ExcelStylePalette {
        private final CellStyle textStyle;
        private final CellStyle sqlTextStyle;
        private final CellStyle headerRow1Style;
        private final CellStyle headerRow2Style;

        private ExcelStylePalette(SXSSFWorkbook workbook, ResultExportHeaderOptions options) {
            DataFormat dataFormat = workbook.createDataFormat();
            short textFormat = dataFormat.getFormat("@");
            boolean wrapHeader = options.longCommentPolicy() == LongCommentPolicy.FULL;

            this.textStyle = workbook.createCellStyle();
            this.textStyle.setDataFormat(textFormat);

            Font sqlFont = workbook.createFont();
            sqlFont.setFontName("Consolas");
            this.sqlTextStyle = workbook.createCellStyle();
            this.sqlTextStyle.setDataFormat(textFormat);
            this.sqlTextStyle.setFont(sqlFont);
            this.sqlTextStyle.setWrapText(true);
            this.sqlTextStyle.setVerticalAlignment(VerticalAlignment.TOP);

            Font boldFont = workbook.createFont();
            boldFont.setBold(true);

            this.headerRow1Style = workbook.createCellStyle();
            this.headerRow1Style.setDataFormat(textFormat);
            this.headerRow1Style.setFont(boldFont);
            this.headerRow1Style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            this.headerRow1Style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            this.headerRow1Style.setBorderBottom(BorderStyle.THIN);
            this.headerRow1Style.setBottomBorderColor(IndexedColors.GREY_40_PERCENT.getIndex());
            this.headerRow1Style.setVerticalAlignment(VerticalAlignment.CENTER);
            this.headerRow1Style.setWrapText(wrapHeader);

            this.headerRow2Style = workbook.createCellStyle();
            this.headerRow2Style.setDataFormat(textFormat);
            this.headerRow2Style.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());
            this.headerRow2Style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            this.headerRow2Style.setBorderBottom(BorderStyle.THIN);
            this.headerRow2Style.setBottomBorderColor(IndexedColors.GREY_40_PERCENT.getIndex());
            this.headerRow2Style.setVerticalAlignment(VerticalAlignment.CENTER);
            this.headerRow2Style.setWrapText(wrapHeader);
        }
    }

    private static final class SheetState {
        private final SXSSFWorkbook workbook;
        private final ExcelStylePalette palette;
        private final HeaderLayout layout;
        private final ResultExportHeaderOptions options;
        private final int columnCount;
        private final String baseSheetName;
        private final Set<String> usedSheetNames;
        private final int headerRowCount;
        private final int maxDataRows;
        private Sheet sheet;
        private String firstSheetName;
        private int nextRowIndex;
        private int dataRows;
        private int sheetNumber;

        private SheetState(SXSSFWorkbook workbook, ExcelStylePalette palette, HeaderLayout layout,
                           ResultExportHeaderOptions options, int columnCount, String baseSheetName,
                           Set<String> usedSheetNames) {
            this.workbook = workbook;
            this.palette = palette;
            this.layout = layout;
            this.options = options;
            this.columnCount = columnCount;
            this.baseSheetName = baseSheetName;
            this.usedSheetNames = usedSheetNames;
            this.headerRowCount = layout.row2() != null ? 2 : 1;
            this.maxDataRows = EXCEL_MAX_ROWS - this.headerRowCount;
            createSheet();
        }

        private String firstSheetName() {
            return firstSheetName;
        }

        private int sheetCount() {
            return sheetNumber;
        }

        private void createSheet() {
            int number = sheetNumber++;
            String name = uniqueSheetName(baseSheetName, number, usedSheetNames);
            if (firstSheetName == null) {
                firstSheetName = name;
            }
            sheet = workbook.createSheet(name);

            Row headerRow1 = sheet.createRow(0);
            for (int column = 0; column < columnCount; column++) {
                writeStyledCell(headerRow1, column, layout.row1().get(column), palette.headerRow1Style);
            }
            applyHeaderRowHeight(headerRow1, layout.row1());

            Row noteRow = headerRow1;
            if (layout.row2() != null) {
                Row headerRow2 = sheet.createRow(1);
                for (int column = 0; column < columnCount; column++) {
                    writeStyledCell(headerRow2, column, layout.row2().get(column), palette.headerRow2Style);
                }
                applyHeaderRowHeight(headerRow2, layout.row2());
                noteRow = headerRow2;
            }

            applyColumnWidths();
            attachHeaderNotes(noteRow);
            sheet.createFreezePane(0, headerRowCount);

            nextRowIndex = headerRowCount;
            dataRows = 0;
        }

        private void write(List<String> values) {
            if (dataRows >= maxDataRows) {
                createSheet();
            }
            Row row = sheet.createRow(nextRowIndex++);
            dataRows++;
            for (int column = 0; column < columnCount; column++) {
                String value = column < values.size() ? values.get(column) : null;
                writeStyledCell(row, column, ResultExportHeaderOptions.clampExcelLength(value), palette.textStyle);
            }
        }

        private void writeStyledCell(Row row, int column, String value, CellStyle style) {
            Cell cell = row.createCell(column);
            cell.setCellStyle(style);
            if (value != null) {
                cell.setCellValue(value);
            }
        }

        private void applyColumnWidths() {
            for (int column = 0; column < columnCount; column++) {
                int w1 = displayWidth(layout.row1().get(column));
                int w2 = layout.row2() != null ? displayWidth(layout.row2().get(column)) : 0;
                int charWidth = Math.max(12, Math.min(36, Math.max(w1, w2) + 4));
                sheet.setColumnWidth(column, charWidth * 256);
            }
        }

        private void applyHeaderRowHeight(Row row, List<String> texts) {
            if (options.longCommentPolicy() != LongCommentPolicy.FULL) {
                row.setHeightInPoints(22f);
                return;
            }
            int maxLines = 1;
            for (String text : texts) {
                int width = displayWidth(text);
                int lines = Math.max(1, (int) Math.ceil(width / 32.0));
                if (lines > maxLines) {
                    maxLines = lines;
                }
            }
            row.setHeightInPoints(Math.min(54f, Math.max(22f, maxLines * 15f + 6f)));
        }

        private void attachHeaderNotes(Row noteRow) {
            List<String> notes = layout.excelNotes();
            boolean hasAny = false;
            for (String note : notes) {
                if (note != null && !note.isEmpty()) {
                    hasAny = true;
                    break;
                }
            }
            if (!hasAny) {
                return;
            }
            CreationHelper helper = workbook.getCreationHelper();
            Drawing<?> drawing = sheet.createDrawingPatriarch();
            int rowIdx = noteRow.getRowNum();
            for (int column = 0; column < columnCount && column < notes.size(); column++) {
                String note = notes.get(column);
                if (note == null || note.isEmpty()) {
                    continue;
                }
                Cell cell = noteRow.getCell(column);
                if (cell == null) {
                    cell = noteRow.createCell(column);
                }
                ClientAnchor anchor = helper.createClientAnchor();
                anchor.setCol1(column);
                anchor.setCol2(Math.min(EXCEL_COLUMN_LIMIT - 1, column + 3));
                anchor.setRow1(rowIdx);
                anchor.setRow2(rowIdx + 4);
                Comment comment = drawing.createCellComment(anchor);
                comment.setString(helper.createRichTextString(note));
                cell.setCellComment(comment);
            }
        }

        private static int displayWidth(String value) {
            if (value == null || value.isEmpty()) {
                return 0;
            }
            int width = 0;
            for (int index = 0; index < value.length(); index++) {
                char ch = value.charAt(index);
                width += ch > 127 ? 2 : 1;
            }
            return width;
        }
    }

    private static void checkCancelled(ExportObserver observer) {
        if (observer.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new ExportCancelledException();
        }
    }

    /** 优先使用 PreparedStatement 启用 MySQL/OceanBase 服务端游标，避免百万行全量进入 JVM 堆内存。 */
    private static StreamingQuery openStreamingQuery(DatabaseSession session, String sql,
                                                     ExportObserver observer) throws SQLException {
        checkCancelled(observer);
        java.sql.Connection connection = session.jdbcConnection();
        try {
            PreparedStatement prepared = connection.prepareStatement(
                    sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
            try {
                prepared.setFetchSize(EXPORT_JDBC_FETCH_SIZE);
                observer.onStatementOpened(prepared);
                if (!prepared.execute()) {
                    prepared.close();
                    throw new SQLException("该语句没有返回结果集");
                }
                ResultSet resultSet = prepared.getResultSet();
                if (resultSet == null) {
                    prepared.close();
                    throw new SQLException("该语句没有返回结果集");
                }
                return new StreamingQuery(prepared, resultSet);
            } catch (SQLException | RuntimeException failure) {
                try { prepared.close(); } catch (SQLException suppressed) { failure.addSuppressed(suppressed); }
                if (observer.isCancelled() || Thread.currentThread().isInterrupted()) {
                    throw new ExportCancelledException();
                }
                throw failure;
            }
        } catch (UnsupportedOperationException fallback) {
            Statement statement = connection.createStatement();
            try {
                statement.setFetchSize(EXPORT_JDBC_FETCH_SIZE);
                observer.onStatementOpened(statement);
                if (!statement.execute(sql)) {
                    statement.close();
                    throw new SQLException("该语句没有返回结果集");
                }
                ResultSet resultSet = statement.getResultSet();
                if (resultSet == null) {
                    statement.close();
                    throw new SQLException("该语句没有返回结果集");
                }
                return new StreamingQuery(statement, resultSet);
            } catch (SQLException | RuntimeException failure) {
                try { statement.close(); } catch (SQLException suppressed) { failure.addSuppressed(suppressed); }
                if (observer.isCancelled() || Thread.currentThread().isInterrupted()) {
                    throw new ExportCancelledException();
                }
                throw failure;
            }
        }
    }

    private static final class StreamingQuery implements AutoCloseable {
        private final Statement statement;
        private final ResultSet resultSet;

        private StreamingQuery(Statement statement, ResultSet resultSet) {
            this.statement = statement;
            this.resultSet = resultSet;
        }

        private ResultSet resultSet() {
            return resultSet;
        }

        @Override
        public void close() throws SQLException {
            SQLException primary = null;
            try {
                resultSet.close();
            } catch (SQLException exception) {
                primary = exception;
            }
            try {
                statement.close();
            } catch (SQLException exception) {
                if (primary == null) {
                    primary = exception;
                } else {
                    primary.addSuppressed(exception);
                }
            }
            if (primary != null) {
                throw primary;
            }
        }
    }

    private static final class ProgressReporter {
        private final ExportObserver observer;
        private final long expectedTotal;
        private long lastReportedNanos;

        private ProgressReporter(ExportObserver observer, long expectedTotal) {
            this.observer = observer;
            this.expectedTotal = expectedTotal;
        }

        private void onRow(long rows, int sheetCount, boolean force) {
            if (!force && rows % PROGRESS_REPORT_ROW_INTERVAL != 0) {
                return;
            }
            long now = System.nanoTime();
            if (!force && lastReportedNanos != 0L && now - lastReportedNanos < PROGRESS_REPORT_MIN_NANOS) {
                return;
            }
            lastReportedNanos = now;
            observer.onProgress(rows, sheetCount, "streaming", computePercent(rows));
        }

        private void forceReport(long rows, int sheetCount) {
            lastReportedNanos = System.nanoTime();
            observer.onProgress(rows, sheetCount, "streaming", computePercent(rows));
        }

        private int computePercent(long rows) {
            if (expectedTotal <= 0L) {
                return -1;
            }
            return (int) Math.min(99L, Math.max(0L, (rows * 100L) / expectedTotal));
        }
    }
}
