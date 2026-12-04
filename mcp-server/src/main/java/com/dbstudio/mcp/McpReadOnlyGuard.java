package com.dbstudio.mcp;

import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.SqlDiagnostic;
import com.dbstudio.spi.SqlDialect;
import com.dbstudio.spi.SqlDmlRiskAnalyzer;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.StatementType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * MCP 只读 SQL 防护校验器。
 *
 * <p>首期 MCP 工具严格限定只读访问：拒绝空语句、多语句拼接、DML/DDL/事务语句、
 * 带锁查询（FOR UPDATE）、文件导出子句（INTO OUTFILE / DUMPFILE）以及写数据 CTE。</p>
 */
public final class McpReadOnlyGuard {
    private static final Set<String> ALLOWED_START_KEYWORDS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("SELECT", "WITH", "SHOW", "DESCRIBE", "DESC", "EXPLAIN", "PRAGMA")));

    private static final Set<String> WITH_MAIN_VERBS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("SELECT", "INSERT", "UPDATE", "DELETE", "MERGE", "REPLACE", "VALUES")));

    private static final Set<String> EXPLAIN_DISALLOWED_VERBS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("ANALYZE", "INSERT", "UPDATE", "DELETE", "MERGE", "REPLACE",
                    "CREATE", "ALTER", "DROP", "TRUNCATE", "CALL", "EXEC", "EXECUTE")));

    private static final Set<String> ALLOWED_SQLITE_PRAGMAS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("TABLE_INFO", "TABLE_XINFO", "INDEX_LIST", "INDEX_INFO",
                    "FOREIGN_KEY_LIST", "DATABASE_LIST", "COMPILE_OPTIONS")));

    private McpReadOnlyGuard() {
    }

    public static ValidationResult inspect(DatabaseProvider provider, String rawSql) {
        if (provider == null) throw new IllegalArgumentException("provider");
        SqlDialect dialect = provider.dialect();
        boolean backslashEscapes = isBackslashEscapeProvider(provider.id());
        if (rawSql == null || rawSql.trim().isEmpty()) {
            return ValidationResult.rejected("EMPTY_SQL", "SQL 不能为空");
        }
        List<SqlStatement> statements = dialect.split(rawSql);
        if (statements.isEmpty()) {
            return ValidationResult.rejected("EMPTY_SQL", "未解析到有效的 SQL 语句");
        }
        if (statements.size() > 1) {
            return ValidationResult.rejected("MULTI_STATEMENT_FORBIDDEN",
                    "MCP 只读查询仅支持单条语句，禁止同时执行多条 SQL",
                    null, Collections.<SqlDiagnostic>emptyList(), "", statements.size(), "");
        }
        SqlStatement statement = statements.get(0);
        String text = statement.text();
        List<SqlDiagnostic> diagnostics = dialect.syntaxDiagnostics(text);
        List<Token> topLevel = scanTopLevelTokens(text, backslashEscapes);
        String stmtType = statement.type().name();
        String firstKw = topLevel.isEmpty() ? "" : topLevel.get(0).word;

        if (statement.type() == StatementType.OTHER && !diagnostics.isEmpty()) {
            String firstMessage = diagnostics.get(0).message();
            String reason = firstMessage == null || firstMessage.trim().isEmpty()
                    ? "SQL 语法错误，请检查关键字拼写与语句结构"
                    : "SQL 语法错误: " + firstMessage;
            return ValidationResult.rejected("SQL_SYNTAX_ERROR", reason, statement, diagnostics, stmtType, 1, firstKw);
        }

        if (statement.type() != StatementType.QUERY) {
            return ValidationResult.rejected("NON_QUERY_FORBIDDEN",
                    "MCP 首期仅支持只读查询语句，已拒绝 " + stmtType + " 操作",
                    statement, diagnostics, stmtType, 1, firstKw);
        }

        if (containsInternalSemicolon(text, backslashEscapes)) {
            return ValidationResult.rejected("MULTI_STATEMENT_FORBIDDEN",
                    "MCP 只读查询仅支持单条语句，禁止语句内包含多段分号分隔命令",
                    statement, diagnostics, stmtType, 1, firstKw);
        }

        if (topLevel.isEmpty()) {
            return ValidationResult.rejected("EMPTY_SQL", "SQL 未包含有效关键词",
                    statement, diagnostics, stmtType, 1, "");
        }

        String firstKeyword = firstKw;
        if (!ALLOWED_START_KEYWORDS.contains(firstKeyword)) {
            return ValidationResult.rejected("UNSUPPORTED_READ_STATEMENT",
                    "MCP 只读模式不支持以 " + firstKeyword + " 开头的语句",
                    statement, diagnostics, stmtType, 1, firstKeyword);
        }

        if ("PRAGMA".equals(firstKeyword)) {
            if (!"sqlite".equalsIgnoreCase(provider.id())) {
                return ValidationResult.rejected("UNSUPPORTED_READ_STATEMENT",
                        "仅 SQLite 方言允许只读 PRAGMA 查询", statement, diagnostics, stmtType, 1, firstKeyword);
            }
            if (containsTopLevelEquals(text, backslashEscapes)) {
                return ValidationResult.rejected("NON_QUERY_FORBIDDEN",
                        "禁止执行带赋值的 PRAGMA 语句", statement, diagnostics, stmtType, 1, firstKeyword);
            }
            if (topLevel.size() < 2 || !ALLOWED_SQLITE_PRAGMAS.contains(topLevel.get(1).word)) {
                return ValidationResult.rejected("NON_QUERY_FORBIDDEN",
                        "仅支持只读结构检查类 PRAGMA（如 table_info、index_list 等）",
                        statement, diagnostics, stmtType, 1, firstKeyword);
            }
        }

        if (SqlDmlRiskAnalyzer.hasTopLevelForUpdate(text)) {
            return ValidationResult.rejected("LOCKING_QUERY_FORBIDDEN",
                    "MCP 只读模式禁止执行带 FOR UPDATE 的加锁查询", statement, diagnostics, stmtType, 1, firstKeyword);
        }

        if ("WITH".equals(firstKeyword)) {
            String mainVerb = findWithMainVerb(topLevel);
            if (!"SELECT".equals(mainVerb) && !"VALUES".equals(mainVerb)) {
                return ValidationResult.rejected("NON_QUERY_FORBIDDEN",
                        "WITH 公用表表达式在 MCP 只读模式下仅允许搭配 SELECT 查询",
                        statement, diagnostics, stmtType, 1, firstKeyword);
            }
        }

        if ("EXPLAIN".equals(firstKeyword)) {
            for (int i = 1; i < topLevel.size(); i++) {
                String word = topLevel.get(i).word;
                if (topLevel.get(i).followedByOpenParen) continue;
                if ("ANALYZE".equals(word)) {
                    return ValidationResult.rejected("NON_QUERY_FORBIDDEN",
                            "MCP 只读查询拒绝实际执行语句的 EXPLAIN ANALYZE，请改用 explain_sql 工具获取估算计划",
                            statement, diagnostics, stmtType, 1, firstKeyword);
                }
                if (EXPLAIN_DISALLOWED_VERBS.contains(word)) {
                    return ValidationResult.rejected("NON_QUERY_FORBIDDEN",
                            "MCP 只读模式禁止对 " + word + " 执行 EXPLAIN",
                            statement, diagnostics, stmtType, 1, firstKeyword);
                }
                if ("SELECT".equals(word) || "WITH".equals(word) || "SHOW".equals(word)) {
                    break;
                }
            }
        }

        for (int i = 0; i < topLevel.size(); i++) {
            String word = topLevel.get(i).word;
            if ("INTO".equals(word) && i + 1 < topLevel.size()) {
                String next = topLevel.get(i + 1).word;
                if ("OUTFILE".equals(next) || "DUMPFILE".equals(next)) {
                    return ValidationResult.rejected("FILE_EXPORT_FORBIDDEN",
                            "MCP 只读模式禁止使用 INTO " + next + " 写服务器端文件",
                            statement, diagnostics, stmtType, 1, firstKeyword);
                }
            }
        }

        return ValidationResult.allowed(statement, diagnostics, stmtType, 1, firstKeyword);
    }

    public static boolean isReadOnlyStatement(DatabaseProvider provider, SqlStatement statement) {
        if (provider == null || statement == null || statement.text() == null) {
            return false;
        }
        return inspect(provider, statement.text()).allowed();
    }

    public static SqlStatement requireReadOnlyQuery(DatabaseProvider provider, String rawSql) {
        ValidationResult result = inspect(provider, rawSql);
        if (!result.allowed()) {
            Map<String, Object> details = new LinkedHashMap<String, Object>();
            details.put("rejectionCode", result.rejectionCode());
            details.put("statementCount", Integer.valueOf(result.statementCount()));
            if (!result.statementType().isEmpty()) {
                details.put("statementType", result.statementType());
            }
            if (!result.firstKeyword().isEmpty()) {
                details.put("firstKeyword", result.firstKeyword());
            }
            if (!result.diagnostics().isEmpty()) {
                List<Map<String, Object>> diagList = new ArrayList<Map<String, Object>>(result.diagnostics().size());
                for (SqlDiagnostic d : result.diagnostics()) {
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("code", d.code());
                    item.put("category", d.category());
                    item.put("severity", d.severity());
                    item.put("message", d.message());
                    item.put("startOffset", d.startOffset());
                    item.put("endOffset", d.endOffset());
                    diagList.add(item);
                }
                details.put("diagnostics", diagList);
            }
            throw new McpToolException(result.rejectionCode(), result.rejectionReason(), details, null);
        }
        return result.statement();
    }

    private static String findWithMainVerb(List<Token> topLevel) {
        for (int i = 1; i < topLevel.size(); i++) {
            Token token = topLevel.get(i);
            if (token.afterCteParen && !token.followedByOpenParen && WITH_MAIN_VERBS.contains(token.word)) {
                return token.word;
            }
        }
        return null;
    }

    private static boolean isBackslashEscapeProvider(String providerId) {
        return "mysql".equalsIgnoreCase(providerId);
    }

    private static boolean containsInternalSemicolon(String sql, boolean backslashEscapes) {
        int semicolonPos = -1;
        for (int index = 0; index < sql.length();) {
            char current = sql.charAt(index);
            char next = index + 1 < sql.length() ? sql.charAt(index + 1) : '\0';
            if (current == '-' && next == '-') { index = lineCommentEnd(sql, index + 2); continue; }
            if (backslashEscapes && current == '#') { index = lineCommentEnd(sql, index + 1); continue; }
            if (current == '/' && next == '*') { index = blockCommentEnd(sql, index + 2); continue; }
            if ((current == 'q' || current == 'Q') && next == '\'' && index + 2 < sql.length()) {
                index = oracleQuotedEnd(sql, index); continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                index = quotedEnd(sql, index, current, backslashEscapes); continue;
            }
            if (current == '[') { index = bracketEnd(sql, index); continue; }
            if (current == ';') {
                if (semicolonPos >= 0) return true;
                semicolonPos = index;
                index++;
                continue;
            }
            if (!Character.isWhitespace(current) && semicolonPos >= 0) {
                return true;
            }
            index++;
        }
        return false;
    }

    private static boolean containsTopLevelEquals(String sql, boolean backslashEscapes) {
        int depth = 0;
        for (int index = 0; index < sql.length();) {
            char current = sql.charAt(index);
            char next = index + 1 < sql.length() ? sql.charAt(index + 1) : '\0';
            if (current == '-' && next == '-') { index = lineCommentEnd(sql, index + 2); continue; }
            if (backslashEscapes && current == '#') { index = lineCommentEnd(sql, index + 1); continue; }
            if (current == '/' && next == '*') { index = blockCommentEnd(sql, index + 2); continue; }
            if ((current == 'q' || current == 'Q') && next == '\'' && index + 2 < sql.length()) {
                index = oracleQuotedEnd(sql, index); continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                index = quotedEnd(sql, index, current, backslashEscapes); continue;
            }
            if (current == '[') { index = bracketEnd(sql, index); continue; }
            if (current == '(') { depth++; index++; continue; }
            if (current == ')') { if (depth > 0) depth--; index++; continue; }
            if (depth == 0 && current == '=') return true;
            index++;
        }
        return false;
    }

    private static List<Token> scanTopLevelTokens(String sql, boolean backslashEscapes) {
        List<Token> tokens = new ArrayList<Token>();
        int depth = 0;
        boolean seenTopLevelCloseParen = false;
        for (int index = 0; index < sql.length();) {
            char current = sql.charAt(index);
            char next = index + 1 < sql.length() ? sql.charAt(index + 1) : '\0';
            if (current == '-' && next == '-') { index = lineCommentEnd(sql, index + 2); continue; }
            if (backslashEscapes && current == '#') { index = lineCommentEnd(sql, index + 1); continue; }
            if (current == '/' && next == '*') { index = blockCommentEnd(sql, index + 2); continue; }
            if ((current == 'q' || current == 'Q') && next == '\'' && index + 2 < sql.length()) {
                index = oracleQuotedEnd(sql, index); continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                index = quotedEnd(sql, index, current, backslashEscapes); continue;
            }
            if (current == '[') { index = bracketEnd(sql, index); continue; }
            if (current == '(') { depth++; index++; continue; }
            if (current == ')') {
                if (depth > 0) depth--;
                if (depth == 0) seenTopLevelCloseParen = true;
                index++;
                continue;
            }
            if (!isWordStart(current)) { index++; continue; }
            int end = index + 1;
            while (end < sql.length() && isWordPart(sql.charAt(end))) end++;
            if (depth == 0) {
                boolean followedByParen = nextNonWhitespaceIs(sql, end, '(');
                tokens.add(new Token(sql.substring(index, end).toUpperCase(Locale.ROOT),
                        seenTopLevelCloseParen, followedByParen));
            }
            index = end;
        }
        return tokens;
    }

    private static boolean nextNonWhitespaceIs(String sql, int start, char expected) {
        int index = start;
        while (index < sql.length() && Character.isWhitespace(sql.charAt(index))) index++;
        return index < sql.length() && sql.charAt(index) == expected;
    }

    private static int lineCommentEnd(String sql, int start) {
        int index = start;
        while (index < sql.length() && sql.charAt(index) != '\n' && sql.charAt(index) != '\r') index++;
        return index;
    }

    private static int blockCommentEnd(String sql, int start) {
        int end = sql.indexOf("*/", start);
        return end < 0 ? sql.length() : end + 2;
    }

    private static int quotedEnd(String sql, int start, char quote, boolean backslashEscapes) {
        int index = start + 1;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            if (backslashEscapes && quote != '"' && current == '\\' && index + 1 < sql.length()) {
                index += 2;
                continue;
            }
            if (current == quote) {
                if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        return sql.length();
    }

    private static int oracleQuotedEnd(String sql, int start) {
        char open = sql.charAt(start + 2);
        char close = open == '[' ? ']' : open == '{' ? '}' : open == '(' ? ')' : open == '<' ? '>' : open;
        int end = sql.indexOf(close + "'", start + 3);
        return end < 0 ? sql.length() : end + 2;
    }

    private static int bracketEnd(String sql, int start) {
        int index = start + 1;
        while (index < sql.length()) {
            if (sql.charAt(index) == ']') {
                if (index + 1 < sql.length() && sql.charAt(index + 1) == ']') {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        return sql.length();
    }

    private static boolean isWordStart(char value) {
        return Character.isLetter(value) || value == '_';
    }

    private static boolean isWordPart(char value) {
        return Character.isLetterOrDigit(value) || value == '_' || value == '$';
    }

    private static final class Token {
        private final String word;
        private final boolean afterCteParen;
        private final boolean followedByOpenParen;

        private Token(String word, boolean afterCteParen, boolean followedByOpenParen) {
            this.word = word;
            this.afterCteParen = afterCteParen;
            this.followedByOpenParen = followedByOpenParen;
        }
    }

    public static final class ValidationResult {
        private final boolean allowed;
        private final String rejectionCode;
        private final String rejectionReason;
        private final SqlStatement statement;
        private final List<SqlDiagnostic> diagnostics;
        private final String statementType;
        private final int statementCount;
        private final String firstKeyword;

        private ValidationResult(boolean allowed, String rejectionCode, String rejectionReason,
                                 SqlStatement statement, List<SqlDiagnostic> diagnostics,
                                 String statementType, int statementCount, String firstKeyword) {
            this.allowed = allowed;
            this.rejectionCode = rejectionCode == null ? "" : rejectionCode;
            this.rejectionReason = rejectionReason == null ? "" : rejectionReason;
            this.statement = statement;
            this.diagnostics = diagnostics == null ? Collections.<SqlDiagnostic>emptyList()
                    : Collections.unmodifiableList(new ArrayList<SqlDiagnostic>(diagnostics));
            this.statementType = statementType == null ? "" : statementType;
            this.statementCount = Math.max(0, statementCount);
            this.firstKeyword = firstKeyword == null ? "" : firstKeyword;
        }

        public static ValidationResult allowed(SqlStatement statement, List<SqlDiagnostic> diagnostics) {
            return allowed(statement, diagnostics,
                    statement == null ? "" : statement.type().name(), statement == null ? 0 : 1, "");
        }

        public static ValidationResult allowed(SqlStatement statement, List<SqlDiagnostic> diagnostics,
                                               String statementType, int statementCount, String firstKeyword) {
            return new ValidationResult(true, "", "", statement, diagnostics, statementType, statementCount, firstKeyword);
        }

        public static ValidationResult rejected(String code, String reason) {
            return new ValidationResult(false, code, reason, null, Collections.<SqlDiagnostic>emptyList(), "", 0, "");
        }

        public static ValidationResult rejected(String code, String reason,
                                                SqlStatement statement, List<SqlDiagnostic> diagnostics) {
            return rejected(code, reason, statement, diagnostics,
                    statement == null ? "" : statement.type().name(), statement == null ? 0 : 1, "");
        }

        public static ValidationResult rejected(String code, String reason,
                                                SqlStatement statement, List<SqlDiagnostic> diagnostics,
                                                String statementType, int statementCount, String firstKeyword) {
            return new ValidationResult(false, code, reason, statement, diagnostics,
                    statementType, statementCount, firstKeyword);
        }

        public boolean allowed() { return allowed; }
        public String rejectionCode() { return rejectionCode; }
        public String rejectionReason() { return rejectionReason; }
        public SqlStatement statement() { return statement; }
        public List<SqlDiagnostic> diagnostics() { return diagnostics; }
        public String statementType() { return statementType; }
        public int statementCount() { return statementCount; }
        public String firstKeyword() { return firstKeyword; }
    }
}
