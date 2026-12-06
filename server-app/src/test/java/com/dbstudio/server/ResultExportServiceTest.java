package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dbstudio.desktop.csv.CsvService;
import com.dbstudio.desktop.query.ResultColumn;
import com.dbstudio.desktop.query.ResultMutationTarget;
import com.dbstudio.desktop.query.StatementResult;
import com.dbstudio.server.ResultExportHeaderOptions.HeaderMode;
import com.dbstudio.server.ResultExportHeaderOptions.LongCommentPolicy;
import com.dbstudio.spi.SqlDialect;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.StatementType;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.apache.poi.ss.usermodel.Comment;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class ResultExportServiceTest {
    private final ResultExportService service = new ResultExportService(new CsvService());

    @Test
    void writesExcelValuesAsRawTextAndLeavesNullCellsBlank() throws Exception {
        StatementResult result = result();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        service.writeLoaded(result, output, "excel", Arrays.asList(0, 1), Arrays.asList(0, 1, 2), dialect());

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(output.toByteArray()))) {
            assertEquals("001", workbook.getSheetAt(0).getRow(1).getCell(0).getStringCellValue());
            assertEquals("a,b\nline", workbook.getSheetAt(0).getRow(1).getCell(1).getStringCellValue());
            assertEquals("=SUM(A1)", workbook.getSheetAt(0).getRow(1).getCell(2).getStringCellValue());
            assertEquals(org.apache.poi.ss.usermodel.CellType.BLANK,
                    workbook.getSheetAt(0).getRow(2).getCell(2).getCellType());
            assertEquals("@", workbook.getSheetAt(0).getRow(1).getCell(0).getCellStyle().getDataFormatString());
        }
    }

    @Test
    void writesInsertWithoutCatalogOrSchemaUsingPhysicalNames() throws Exception {
        StatementResult result = result();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        service.writeLoaded(result, output, "sql", Arrays.asList(0), Arrays.asList(0, 1), dialect());

        String text = new String(output.toByteArray(), StandardCharsets.UTF_8);
        assertEquals("insert into sample(id, name) values(001, 'a,b\nline');\n", text);
        assertTrue(!text.contains("catalog") && !text.contains("schema"));
    }

    @Test
    void writesSqliteSqlWhenForUpdateUnsupportedAndFormatsHexBlobLiteral() throws Exception {
        List<ResultMutationTarget.Column> columns = Arrays.asList(
                new ResultMutationTarget.Column(0, "id", "\"id\"", Types.INTEGER),
                new ResultMutationTarget.Column(1, "payload", "\"payload\"", Types.BLOB));
        ResultMutationTarget target = new ResultMutationTarget("\"main\".\"sample\"", columns,
                Collections.<ResultMutationTarget.Key>emptyList(), false, "readOnly",
                "FOR_UPDATE_UNSUPPORTED", "SQLite 不支持 FOR UPDATE，结果集保持只读",
                "NONE", false, false, null, false);
        StatementResult result = new StatementResult("select", StatementType.QUERY,
                Arrays.asList("id", "payload"), Collections.emptyList(), target,
                Collections.singletonList(Arrays.asList("1", "0xABCD")),
                -1, false, Duration.ZERO, null);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        service.writeLoaded(result, output, "sql", Collections.singletonList(0), Arrays.asList(0, 1), sqliteDialect());

        String text = new String(output.toByteArray(), StandardCharsets.UTF_8);
        assertEquals("insert into sample(id, payload) values(1, X'ABCD');\n", text);
    }

    @Test
    void writesAllHeaderModesAndSmartLongCommentWithExcelNote() throws Exception {
        StatementResult result = commentedResult();
        List<Integer> rows = Collections.singletonList(0);
        List<Integer> cols = Arrays.asList(0, 1, 2);

        // 1. COMMENT mode falls back to column name when remark is empty, and smart-trims + attaches Excel note
        ByteArrayOutputStream commentExcel = new ByteArrayOutputStream();
        ResultExportHeaderOptions commentOpts = new ResultExportHeaderOptions(
                HeaderMode.COMMENT, LongCommentPolicy.SMART, 20, true);
        service.writeLoaded(result, commentExcel, "excel", rows, cols, dialect(), commentOpts,
                Collections.<String>emptyList());
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(commentExcel.toByteArray()))) {
            XSSFSheet sheet = workbook.getSheetAt(0);
            assertEquals("id", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("状态", sheet.getRow(0).getCell(1).getStringCellValue());
            assertEquals("订单异常风控拦截及人工复核处理规则详细说…", sheet.getRow(0).getCell(2).getStringCellValue());
            Comment statusNote = sheet.getRow(0).getCell(1).getCellComment();
            assertTrue(statusNote != null);
            assertEquals("状态 (A-草稿, C-已确认, E-已生效)", statusNote.getString().getString());
            assertEquals("99", sheet.getRow(1).getCell(0).getStringCellValue());
        }

        // 2. NAME_COMMENT mode
        ByteArrayOutputStream nameCommentCsv = new ByteArrayOutputStream();
        ResultExportHeaderOptions nameCommentOpts = new ResultExportHeaderOptions(
                HeaderMode.NAME_COMMENT, LongCommentPolicy.SMART, 20, true);
        service.writeLoaded(result, nameCommentCsv, "csv", rows, cols, dialect(), nameCommentOpts,
                Collections.<String>emptyList());
        String csvText = new String(nameCommentCsv.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(csvText.startsWith("id,status (状态),policy (订单异常风控拦截及人工复核处理规则详细说…)"));

        // 3. TWO_ROWS mode with client-side override remarks
        ByteArrayOutputStream twoRowsExcel = new ByteArrayOutputStream();
        ResultExportHeaderOptions twoRowsOpts = new ResultExportHeaderOptions(
                HeaderMode.TWO_ROWS, LongCommentPolicy.TRUNCATE, 10, false);
        service.writeLoaded(result, twoRowsExcel, "excel", rows, cols, dialect(), twoRowsOpts,
                Arrays.asList("主键编号", "", ""));
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(twoRowsExcel.toByteArray()))) {
            XSSFSheet sheet = workbook.getSheetAt(0);
            assertEquals("主键编号", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals("状态 (A-草稿,…", sheet.getRow(1).getCell(1).getStringCellValue());
            assertTrue(sheet.getRow(1).getCell(1).getCellComment() == null);
            assertEquals("99", sheet.getRow(2).getCell(0).getStringCellValue());
        }

        // 4. FULL policy cleans newlines in CSV
        ByteArrayOutputStream fullCsv = new ByteArrayOutputStream();
        ResultExportHeaderOptions fullOpts = new ResultExportHeaderOptions(
                HeaderMode.COMMENT, LongCommentPolicy.FULL, 20, false);
        service.writeLoaded(result, fullCsv, "csv", rows, cols, dialect(), fullOpts,
                Collections.<String>emptyList());
        String fullText = new String(fullCsv.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(fullText.contains("状态 (A-草稿, C-已确认, E-已生效)"));
    }

    @Test
    void writesMultiResultExcelZipCsvAndSqlTargets() throws Exception {
        StatementResult r1 = result();
        StatementResult r2 = new StatementResult("select 1", StatementType.QUERY,
                Arrays.asList("cnt"), Collections.emptyList(), null,
                Collections.singletonList(Collections.singletonList("42")),
                -1, false, Duration.ZERO, null);
        List<ResultExportService.ExportTarget> targets = Arrays.asList(
                new ResultExportService.ExportTarget(r1, "订单表/结果?", Arrays.asList(0, 1), Arrays.asList(0, 1),
                        Arrays.asList("主键", "名称")),
                new ResultExportService.ExportTarget(r2, "统计结果", Collections.singletonList(0),
                        Collections.singletonList(0), Collections.singletonList("总数量"))
        );
        ResultExportHeaderOptions opts = new ResultExportHeaderOptions(
                HeaderMode.NAME_COMMENT, LongCommentPolicy.SMART, 20, true);

        // Multi-result Excel creates 2 distinct sheets with sanitized names
        ByteArrayOutputStream excelOut = new ByteArrayOutputStream();
        service.writeLoadedTargets(targets, excelOut, "excel", dialect(), opts);
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excelOut.toByteArray()))) {
            assertEquals(2, workbook.getNumberOfSheets());
            assertEquals("订单表_结果_", workbook.getSheetName(0));
            assertEquals("统计结果", workbook.getSheetName(1));
            assertEquals("id (主键)", workbook.getSheetAt(0).getRow(0).getCell(0).getStringCellValue());
            assertEquals("cnt (总数量)", workbook.getSheetAt(1).getRow(0).getCell(0).getStringCellValue());
        }

        // Multi-result CSV packs entries into ZIP
        ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
        service.writeLoadedTargets(targets, zipOut, "csv", dialect(), opts);
        Map<String, String> entries = new LinkedHashMap<String, String>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipOut.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[1024];
                int read;
                while ((read = zip.read(chunk)) >= 0) {
                    buf.write(chunk, 0, read);
                }
                entries.put(entry.getName(), new String(buf.toByteArray(), StandardCharsets.UTF_8));
            }
        }
        assertEquals(2, entries.size());
        assertTrue(entries.keySet().stream().anyMatch(name -> name.endsWith(".csv")));
        assertTrue(entries.values().stream().anyMatch(body -> body.contains("cnt (总数量)") && body.contains("42")));

        // Multi-result SQL skips non-single-table r2 and writes section comment for r1
        ByteArrayOutputStream sqlOut = new ByteArrayOutputStream();
        service.writeLoadedTargets(targets, sqlOut, "sql", dialect(), opts);
        String sqlText = new String(sqlOut.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(sqlText.contains("-- === 订单表/结果? (sample) ==="));
        assertTrue(sqlText.contains("insert into sample(id, name)"));
        assertTrue(!sqlText.contains("统计结果"));
    }

    @Test
    void writesCustomSheetNamesAndAppendsSourceSqlForExcelAndSqlButNotCsv() throws Exception {
        StatementResult r1 = result();
        StatementResult r2 = commentedResult();
        ResultExportHeaderOptions opts = ResultExportHeaderOptions.defaultOptions();
        List<ResultExportService.ExportTarget> targets = Arrays.asList(
                new ResultExportService.ExportTarget(r1, "结果 1", "订单明细", Arrays.asList(0), Arrays.asList(0, 1),
                        Collections.<String>emptyList()),
                new ResultExportService.ExportTarget(r2, "结果 2", "SQL", Arrays.asList(0), Arrays.asList(0, 1),
                        Collections.<String>emptyList()));

        // Excel uses custom sheet names and appends SQL_2 when data sheet occupies "SQL"
        ByteArrayOutputStream excelOut = new ByteArrayOutputStream();
        service.writeLoadedTargets(targets, excelOut, "excel", dialect(), opts, true);
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excelOut.toByteArray()))) {
            assertEquals(3, workbook.getNumberOfSheets());
            assertEquals("订单明细", workbook.getSheetName(0));
            assertEquals("SQL", workbook.getSheetName(1));
            assertEquals("SQL_2", workbook.getSheetName(2));
            XSSFSheet sqlSheet = workbook.getSheetAt(2);
            assertEquals("Sheet 名称", sqlSheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("原始 SQL", sqlSheet.getRow(0).getCell(1).getStringCellValue());
            assertEquals("订单明细", sqlSheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals("select", sqlSheet.getRow(1).getCell(1).getStringCellValue());
            assertEquals("SQL", sqlSheet.getRow(2).getCell(0).getStringCellValue());
            assertEquals("select id, status, policy from sample", sqlSheet.getRow(2).getCell(1).getStringCellValue());
        }

        // Single-target INSERT SQL prepends source SQL comment
        ByteArrayOutputStream sqlOut = new ByteArrayOutputStream();
        service.writeLoadedTargets(Collections.singletonList(targets.get(0)), sqlOut, "sql", dialect(), opts, true);
        String sqlText = new String(sqlOut.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(sqlText.startsWith("-- 原始 SQL:\n-- select\n\ninsert into sample(id, name)"));

        // Single-target CSV ignores includeSourceSql
        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        service.writeLoadedTargets(Collections.singletonList(targets.get(0)), csvOut, "csv", dialect(), opts, true);
        String csvText = new String(csvOut.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(!csvText.contains("原始 SQL"));
    }

    @Test
    void splitsExcelTargetsIntoMultipleWorkbooksInsideZipWithPerWorkbookSqlSheet() throws Exception {
        StatementResult r1 = result();
        StatementResult r2 = commentedResult();
        ResultExportHeaderOptions opts = ResultExportHeaderOptions.defaultOptions();
        List<ResultExportService.ExportTarget> targets = Arrays.asList(
                new ResultExportService.ExportTarget(r1, "结果 1", "订单主表", 0, Arrays.asList(0), Arrays.asList(0, 1),
                        Collections.<String>emptyList()),
                new ResultExportService.ExportTarget(r2, "结果 2", "", 1, Arrays.asList(0), Arrays.asList(0, 1),
                        Collections.<String>emptyList()),
                new ResultExportService.ExportTarget(r1, "结果 3", "汇总统计", 1, Arrays.asList(1), Arrays.asList(0, 1),
                        Collections.<String>emptyList()),
                new ResultExportService.ExportTarget(r1, "结果 4", "", 2, Arrays.asList(0), Arrays.asList(0, 1),
                        Collections.<String>emptyList()),
                new ResultExportService.ExportTarget(r2, "结果 5", "", 2, Arrays.asList(0), Arrays.asList(0, 1),
                        Collections.<String>emptyList()));

        ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
        ResultExportService.ExportSummary summary = service.writeLoadedTargets(
                targets, zipOut, "excel", dialect(), opts, true, ResultExportService.ExportObserver.NOOP);
        assertEquals(5L, summary.rows());
        assertEquals(5, summary.sheetCount());

        java.util.LinkedHashMap<String, byte[]> entries = new java.util.LinkedHashMap<String, byte[]>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipOut.toByteArray()), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[4096];
                int read;
                while ((read = zip.read(chunk)) != -1) {
                    buf.write(chunk, 0, read);
                }
                entries.put(entry.getName(), buf.toByteArray());
            }
        }
        assertEquals(
                Arrays.asList("01_订单主表.xlsx", "02_汇总统计.xlsx", "03_工作簿 3.xlsx"),
                new java.util.ArrayList<String>(entries.keySet()));

        try (XSSFWorkbook wb1 = new XSSFWorkbook(new ByteArrayInputStream(entries.get("01_订单主表.xlsx")))) {
            assertEquals(2, wb1.getNumberOfSheets());
            assertEquals("订单主表", wb1.getSheetName(0));
            assertEquals("SQL", wb1.getSheetName(1));
            assertEquals("订单主表", wb1.getSheetAt(1).getRow(1).getCell(0).getStringCellValue());
            org.junit.jupiter.api.Assertions.assertNull(wb1.getSheetAt(1).getRow(2));
        }

        try (XSSFWorkbook wb2 = new XSSFWorkbook(new ByteArrayInputStream(entries.get("02_汇总统计.xlsx")))) {
            assertEquals(3, wb2.getNumberOfSheets());
            assertEquals("结果 2", wb2.getSheetName(0));
            assertEquals("汇总统计", wb2.getSheetName(1));
            assertEquals("SQL", wb2.getSheetName(2));
            assertEquals("结果 2", wb2.getSheetAt(2).getRow(1).getCell(0).getStringCellValue());
            assertEquals("汇总统计", wb2.getSheetAt(2).getRow(2).getCell(0).getStringCellValue());
        }
    }

    private StatementResult commentedResult() {
        List<ResultColumn> details = Arrays.asList(
                new ResultColumn("id", "id", "", "", "", "BIGINT", ""),
                new ResultColumn("status", "status", "", "", "", "VARCHAR", "状态 (A-草稿,\nC-已确认, E-已生效)"),
                new ResultColumn("policy", "policy", "", "", "", "VARCHAR",
                        "订单异常风控拦截及人工复核处理规则详细说明超长测试文本"));
        return new StatementResult("select id, status, policy from sample", StatementType.QUERY,
                Arrays.asList("id", "status", "policy"), details, null,
                Collections.singletonList(Arrays.asList("99", "C", "LOW")),
                -1, false, Duration.ZERO, null);
    }

    private SqlDialect sqliteDialect() {
        return new SqlDialect() {
            @Override public String id() { return "sqlite"; }
            @Override public String quoteIdentifier(String identifier) { return "\"" + identifier + "\""; }
            @Override public Set<String> keywords() { return Collections.emptySet(); }
            @Override public List<SqlStatement> split(String script) { return Collections.emptyList(); }
            @Override public Optional<SqlStatement> currentStatement(String script, int cursorOffset) { return Optional.empty(); }
            @Override public StatementType classify(String sql) { return StatementType.OTHER; }
            @Override public String format(String sql) { return sql; }
        };
    }

    private StatementResult result() {
        List<ResultMutationTarget.Column> columns = Arrays.asList(
                new ResultMutationTarget.Column(0, "id", "`id`", Types.BIGINT),
                new ResultMutationTarget.Column(1, "name", "`name`", Types.VARCHAR),
                new ResultMutationTarget.Column(2, "formula", "`formula`", Types.VARCHAR));
        ResultMutationTarget target = new ResultMutationTarget("`catalog`.`schema`.`sample`", columns,
                Collections.<ResultMutationTarget.Key>emptyList());
        return new StatementResult("select", StatementType.QUERY,
                Arrays.asList("id", "name", "formula"), Collections.emptyList(), target,
                Arrays.asList(Arrays.asList("001", "a,b\nline", "=SUM(A1)"), Arrays.asList("002", "plain", null)),
                -1, false, Duration.ZERO, null);
    }

    private SqlDialect dialect() {
        return new SqlDialect() {
            @Override public String id() { return "mysql"; }
            @Override public String quoteIdentifier(String identifier) { return "`" + identifier + "`"; }
            @Override public Set<String> keywords() { return Collections.emptySet(); }
            @Override public List<SqlStatement> split(String script) { return Collections.emptyList(); }
            @Override public Optional<SqlStatement> currentStatement(String script, int cursorOffset) { return Optional.empty(); }
            @Override public StatementType classify(String sql) { return StatementType.OTHER; }
            @Override public String format(String sql) { return sql; }
        };
    }
}
