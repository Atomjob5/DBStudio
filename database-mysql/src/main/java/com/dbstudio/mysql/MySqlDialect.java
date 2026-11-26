package com.dbstudio.mysql;

import com.alibaba.druid.DbType;
import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLExpr;
import com.alibaba.druid.sql.ast.SQLLimit;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.expr.SQLAllColumnExpr;
import com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr;
import com.alibaba.druid.sql.ast.expr.SQLAggregateExpr;
import com.alibaba.druid.sql.ast.expr.SQLIntegerExpr;
import com.alibaba.druid.sql.ast.expr.SQLPropertyExpr;
import com.alibaba.druid.sql.ast.statement.SQLDeleteStatement;
import com.alibaba.druid.sql.ast.statement.SQLSelectItem;
import com.alibaba.druid.sql.ast.statement.SQLExprTableSource;
import com.alibaba.druid.sql.ast.statement.SQLSelectQueryBlock;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import com.alibaba.druid.sql.ast.statement.SQLUpdateStatement;
import com.dbstudio.spi.ResultMutationSource;
import com.dbstudio.spi.ResultEditPlan;
import com.dbstudio.spi.SqlDiagnostic;
import com.dbstudio.spi.SqlCommentSupport;
import com.dbstudio.spi.SqlDialect;
import com.dbstudio.spi.SqlDmlRiskAnalyzer;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.SqlSyntaxDiagnosticSupport;
import com.dbstudio.spi.SqlTextCompactor;
import com.dbstudio.spi.SqlTextFormatter;
import com.dbstudio.spi.StatementType;
import com.dbstudio.spi.DatabaseObject;
import com.dbstudio.spi.TransactionEffect;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class MySqlDialect implements SqlDialect {
    private static final Pattern FIRST_WORD = Pattern.compile("(?is)^\\s*(?:/\\*.*?\\*/\\s*)*(?:--[^\\r\\n]*[\\r\\n]+\\s*)*([a-z]+)");
    private static final Set<String> KEYWORDS = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(
            "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE",
            "CREATE", "ALTER", "DROP", "TRUNCATE", "TABLE", "VIEW", "INDEX", "DATABASE", "SCHEMA",
            "JOIN", "LEFT", "RIGHT", "INNER", "OUTER", "ON", "GROUP", "BY", "ORDER", "HAVING",
            "LIMIT", "OFFSET", "UNION", "ALL", "DISTINCT", "AS", "AND", "OR", "NOT", "NULL",
            "IS", "IN", "EXISTS", "BETWEEN", "LIKE", "CASE", "WHEN", "THEN", "ELSE", "END",
            "WITH", "RECURSIVE", "OVER", "PARTITION", "ROWS", "RANGE", "PROCEDURE", "FUNCTION",
            "TRIGGER", "BEGIN", "DECLARE", "IF", "ELSEIF", "WHILE", "LOOP", "RETURN", "CALL",
            "COMMIT", "ROLLBACK", "START", "TRANSACTION", "EXPLAIN", "SHOW", "DESCRIBE",
            "COUNT", "SUM", "AVG", "MIN", "MAX", "NOW", "CURRENT_DATE", "CURRENT_TIMESTAMP",
            "COALESCE", "IFNULL", "CONCAT", "JSON_EXTRACT", "ROW_NUMBER", "RANK")));

    @Override
    public String id() {
        return "mysql";
    }

    @Override
    public String quoteIdentifier(String identifier) {
        return MySqlMetadataAdapter.quote(identifier);
    }

    @Override
    public Set<String> keywords() {
        return KEYWORDS;
    }

    @Override
    public List<SqlStatement> split(String script) {
        if (script == null || script.trim().isEmpty()) {
            return Collections.emptyList();
        }

        List<SqlStatement> statements = new ArrayList<SqlStatement>();
        String delimiter = ";";
        State state = State.NORMAL;
        int start = 0;
        int index = 0;
        boolean lineStart = true;

        while (index < script.length()) {
            if (state == State.NORMAL && lineStart) {
                DelimiterDirective directive = delimiterDirective(script, index);
                if (directive != null && onlyWhitespace(script, start, index)) {
                    delimiter = directive.delimiter();
                    index = directive.nextOffset();
                    start = index;
                    lineStart = true;
                    continue;
                }
            }

            char current = script.charAt(index);
            char next = index + 1 < script.length() ? script.charAt(index + 1) : '\0';

            switch (state) {
                case NORMAL:
                    if (current == '\'' ) {
                        state = State.SINGLE_QUOTE;
                    } else if (current == '"') {
                        state = State.DOUBLE_QUOTE;
                    } else if (current == '`') {
                        state = State.BACKTICK;
                    } else if (current == '#') {
                        state = State.LINE_COMMENT;
                    } else if (current == '-' && next == '-' && isDashComment(script, index + 2)) {
                        state = State.LINE_COMMENT;
                        index++;
                    } else if (current == '/' && next == '*') {
                        state = State.BLOCK_COMMENT;
                        index++;
                    } else if (script.startsWith(delimiter, index)) {
                        addStatement(statements, script, start, index);
                        index += delimiter.length();
                        start = index;
                        lineStart = false;
                        continue;
                    }
                    break;
                case SINGLE_QUOTE:
                    if (current == '\\') {
                        index++;
                    } else if (current == '\'' && next == '\'') {
                        index++;
                    } else if (current == '\'') {
                        state = State.NORMAL;
                    }
                    break;
                case DOUBLE_QUOTE:
                    if (current == '\\') {
                        index++;
                    } else if (current == '"' && next == '"') {
                        index++;
                    } else if (current == '"') {
                        state = State.NORMAL;
                    }
                    break;
                case BACKTICK:
                    if (current == '`' && next == '`') {
                        index++;
                    } else if (current == '`') {
                        state = State.NORMAL;
                    }
                    break;
                case LINE_COMMENT:
                    if (current == '\n' || current == '\r') {
                        state = State.NORMAL;
                    }
                    break;
                case BLOCK_COMMENT:
                    if (current == '*' && next == '/') {
                        state = State.NORMAL;
                        index++;
                    }
                    break;
            }

            lineStart = current == '\n' || current == '\r';
            index++;
        }
        addStatement(statements, script, start, script.length());
        return Collections.unmodifiableList(new ArrayList<SqlStatement>(statements));
    }

    @Override
    public Optional<SqlStatement> currentStatement(String script, int cursorOffset) {
        SqlCommentSupport.CursorLine line = SqlCommentSupport.cursorLine(
                script, cursorOffset, SqlCommentSupport.Dialect.MYSQL);
        List<SqlStatement> statements = split(script);
        return SqlCommentSupport.statementOnCursorLine(
                script, SqlCommentSupport.Dialect.MYSQL, statements, cursorOffset, line);
    }

    @Override
    public StatementType classify(String sql) {
        if (sql == null) {
            return StatementType.OTHER;
        }
        java.util.regex.Matcher matcher = FIRST_WORD.matcher(sql);
        if (!matcher.find()) {
            return StatementType.OTHER;
        }
        String keyword = matcher.group(1).toUpperCase(Locale.ROOT);
        if (Arrays.asList("SELECT", "SHOW", "DESCRIBE", "DESC", "EXPLAIN", "WITH").contains(keyword)) return StatementType.QUERY;
        if (Arrays.asList("INSERT", "REPLACE").contains(keyword)) return StatementType.INSERT;
        if ("UPDATE".equals(keyword)) return StatementType.UPDATE;
        if ("DELETE".equals(keyword)) return StatementType.DELETE;
        if (Arrays.asList("CREATE", "ALTER", "DROP", "TRUNCATE", "RENAME").contains(keyword)) return StatementType.DDL;
        if (Arrays.asList("COMMIT", "ROLLBACK", "START", "BEGIN", "SAVEPOINT", "RELEASE").contains(keyword)) return StatementType.TRANSACTION;
        return StatementType.OTHER;
    }

    @Override
    public boolean requiresWhereClauseConfirmation(SqlStatement statement) {
        if (statement == null || statement.text() == null || statement.text().trim().isEmpty()) return false;
        try {
            SQLStatement parsed = SQLUtils.parseSingleStatement(statement.text(), DbType.mysql);
            if (parsed instanceof SQLUpdateStatement) {
                return ((SQLUpdateStatement) parsed).getWhere() == null
                        && SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(statement.text());
            }
            if (parsed instanceof SQLDeleteStatement) {
                return ((SQLDeleteStatement) parsed).getWhere() == null
                        && SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(statement.text());
            }
            return SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(statement.text());
        } catch (RuntimeException ignored) {
            return SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(statement.text());
        }
    }

    @Override
    public String format(String sql) {
        return SqlTextFormatter.format(sql, true);
    }

    @Override
    public List<SqlDiagnostic> syntaxDiagnostics(String script) {
        return SqlSyntaxDiagnosticSupport.analyze(script, split(script), value ->
                SQLUtils.parseSingleStatement(value, DbType.mysql));
    }

    @Override
    public String compact(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            return sql == null ? "" : sql;
        }
        try {
            return SqlTextCompactor.preserveComments(
                    sql, SQLUtils.format(sql, DbType.mysql, new SQLUtils.FormatOption(true, false)));
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("无法压缩当前 SQL：" + exception.getMessage(), exception);
        }
    }

    @Override
    public String previewQuery(DatabaseObject object, int maxRows) {
        return "SELECT *\nFROM " + qualifiedName(object.catalog(), object.schema(), object.name())
                + "\nLIMIT " + Math.max(1, maxRows) + ";";
    }

    @Override public PagePlan pageQuery(String sql, int offset, int limit) {
        if (sql == null || offset < 0 || limit < 1) return PagePlan.fallback(sql, offset, limit);
        String upper = sql.toUpperCase(Locale.ROOT);
        if (upper.matches("(?s).*\\b(?:FOR\\s+(?:UPDATE|SHARE)|LOCK\\s+IN\\s+SHARE\\s+MODE)\\b.*")
                || upper.matches("(?s).*\\b(?:WITH\\s+TIES|PERCENT)\\b.*")) {
            return PagePlan.fallback(sql, offset, limit);
        }
        try {
            SQLStatement parsed = SQLUtils.parseSingleMysqlStatement(sql);
            if (!(parsed instanceof SQLSelectStatement)) return PagePlan.fallback(sql, offset, limit);
            SQLSelectStatement select = (SQLSelectStatement) parsed;
            if (select.getSelect().getWithSubQuery() != null) return PagePlan.fallback(sql, offset, limit);
            SQLSelectQueryBlock block = select.getSelect().getQueryBlock();
            if (block == null || block.isForUpdate() || block.isForShare()) return PagePlan.fallback(sql, offset, limit);
            // Keep a rendered copy before changing the AST. If the formatter
            // drops a trailing or otherwise unsupported comment, the comment
            // preserving fallback must not be mistaken for the paged query.
            String originalRendered = SQLUtils.toSQLString(select, DbType.mysql);
            String originalSql = SqlTextCompactor.preserveComments(sql, originalRendered);
            SQLLimit existing = block.getLimit();
            long baseOffset = 0;
            long baseCount = Long.MAX_VALUE;
            if (existing != null) {
                Long parsedOffset = integerValue(existing.getOffset());
                Long parsedCount = integerValue(existing.getRowCount());
                if (parsedCount == null || (existing.getOffset() != null && parsedOffset == null)) {
                    return PagePlan.fallback(sql, offset, limit);
                }
                baseOffset = parsedOffset == null ? 0 : parsedOffset;
                baseCount = parsedCount;
            }
            if (baseOffset < 0 || baseCount < 0 || offset >= baseCount) return PagePlan.empty(sql, limit);
            long effectiveOffset = baseOffset + offset;
            if (effectiveOffset < 0 || effectiveOffset > Integer.MAX_VALUE) return PagePlan.fallback(sql, offset, limit);
            long remaining = baseCount == Long.MAX_VALUE ? Long.MAX_VALUE : baseCount - offset;
            int fetch = (int) Math.min((long) probeLimit(limit), remaining);
            block.setLimit(new SQLLimit(new SQLIntegerExpr((int) effectiveOffset), new SQLIntegerExpr(fetch)));
            String rewritten = SqlTextCompactor.preserveComments(sql, SQLUtils.toSQLString(select, DbType.mysql));
            if (rewritten.equals(originalSql)) return PagePlan.fallback(sql, offset, limit);
            return PagePlan.nativePage(rewritten, limit);
        } catch (RuntimeException ignored) {
            return PagePlan.fallback(sql, offset, limit);
        }
    }

    private static int probeLimit(int limit) {
        return limit >= Integer.MAX_VALUE ? Integer.MAX_VALUE : Math.max(2, limit + 1);
    }

    private static Long integerValue(SQLExpr expression) {
        if (expression == null) return null;
        if (!(expression instanceof SQLIntegerExpr)) return null;
        Number value = ((SQLIntegerExpr) expression).getNumber();
        if (value == null) return null;
        long result = value.longValue();
        return result >= 0 && result <= Integer.MAX_VALUE ? result : null;
    }

    @Override
    public TransactionEffect transactionEffect(SqlStatement statement, boolean producedResultSet) {
        TransactionEffect base = SqlDialect.super.transactionEffect(statement, producedResultSet);
        if (base != TransactionEffect.NONE || statement.type() != StatementType.QUERY) return base;
        String upper = statement.text().toUpperCase(Locale.ROOT);
        return upper.matches("(?s).*\\bFOR\\s+(UPDATE|SHARE)\\b.*")
                || upper.matches("(?s).*\\bLOCK\\s+IN\\s+SHARE\\s+MODE\\b.*")
                ? TransactionEffect.DIRTY : TransactionEffect.NONE;
    }

    @Override
    public List<String> resultColumnNames(String sql) {
        try {
            SQLStatement statement = SQLUtils.parseSingleMysqlStatement(sql);
            if (!(statement instanceof SQLSelectStatement)) return Collections.emptyList();
            SQLSelectQueryBlock block = ((SQLSelectStatement) statement).getSelect().getQueryBlock();
            if (block == null || block.selectItemHasAllColumn()) return Collections.emptyList();
            List<String> names = new ArrayList<String>(block.getSelectList().size());
            for (SQLSelectItem item : block.getSelectList()) names.add(sourceColumnName(item.getExpr()));
            return Collections.unmodifiableList(names);
        } catch (RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    @Override
    public List<String> resultColumnNames(String sql, int columnCount) {
        try {
            SQLStatement statement = SQLUtils.parseSingleMysqlStatement(sql);
            if (!(statement instanceof SQLSelectStatement) || columnCount <= 0) return Collections.emptyList();
            SQLSelectQueryBlock block = ((SQLSelectStatement) statement).getSelect().getQueryBlock();
            if (block == null) return Collections.emptyList();
            List<SQLSelectItem> selectList = block.getSelectList();
            int wildcardCount = 0;
            int wildcardIndex = -1;
            for (int index = 0; index < selectList.size(); index++) {
                if (isWildcard(selectList.get(index))) {
                    wildcardCount++;
                    wildcardIndex = index;
                }
            }
            if (wildcardCount == 0) return resultColumnNames(sql);
            if (wildcardCount != 1) return Collections.emptyList();
            int itemCount = selectList.size();
            int trailing = itemCount - 1 - wildcardIndex;
            if (columnCount < itemCount - 1) return Collections.emptyList();
            List<String> names = new ArrayList<String>(Collections.nCopies(columnCount, ""));
            for (int index = 0; index < wildcardIndex; index++) {
                names.set(index, normalizedIdentifier(sourceColumnName(selectList.get(index).getExpr())));
            }
            for (int offset = 0; offset < trailing; offset++) {
                names.set(columnCount - trailing + offset,
                        normalizedIdentifier(sourceColumnName(selectList.get(wildcardIndex + 1 + offset).getExpr())));
            }
            return Collections.unmodifiableList(names);
        } catch (RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    private static boolean isWildcard(SQLSelectItem item) {
        SQLExpr expr = item.getExpr();
        return expr instanceof SQLAllColumnExpr
                || (expr instanceof SQLPropertyExpr && "*".equals(((SQLPropertyExpr) expr).getName()));
    }

    @Override
    public Optional<ResultMutationSource> resultMutationSource(String sql) {
        try {
            SQLStatement statement = SQLUtils.parseSingleMysqlStatement(sql);
            if (!(statement instanceof SQLSelectStatement)) return Optional.empty();
            SQLSelectStatement selectStatement = (SQLSelectStatement) statement;
            if (selectStatement.getSelect().getWithSubQuery() != null) return Optional.empty();
            SQLSelectQueryBlock block = selectStatement.getSelect().getQueryBlock();
            if (block == null || !(block.getFrom() instanceof SQLExprTableSource)) return Optional.empty();
            SQLExprTableSource source = (SQLExprTableSource) block.getFrom();
            String table = normalizedIdentifier(source.getTableName());
            if (table.isEmpty()) return Optional.empty();
            // MySQL 将表名前的限定符视为 JDBC Catalog（数据库），而不是 Oracle 式 Schema；
            // Druid 会通过 getSchema() 暴露两段式名称，这里统一归一化差异。
            String catalog = normalizedIdentifier(source.getCatalog());
            if (catalog.isEmpty()) catalog = normalizedIdentifier(source.getSchema());
            return Optional.of(new ResultMutationSource(catalog, "", table,
                    normalizedIdentifier(source.getAlias()), block.isForUpdate()));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    @Override public ResultEditPlan resultEditPlan(String sql) {
        try {
            SQLStatement statement = SQLUtils.parseSingleMysqlStatement(sql);
            if (!(statement instanceof SQLSelectStatement)) return ResultEditPlan.readOnly(
                    "NOT_QUERY", "只有查询结果支持编辑");
            SQLSelectStatement select = (SQLSelectStatement) statement;
            if (select.getSelect().getWithSubQuery() != null) return ResultEditPlan.readOnly(
                    "CTE_NOT_SUPPORTED", "CTE 查询结果暂不支持编辑");
            SQLSelectQueryBlock block = select.getSelect().getQueryBlock();
            if (block == null) return ResultEditPlan.readOnly(
                    "SET_QUERY_NOT_SUPPORTED", "UNION 等集合查询结果暂不支持编辑");
            if (block.getGroupBy() != null || block.isDistinct() || hasAggregate(block)) {
                return ResultEditPlan.readOnly("AGGREGATE_NOT_SUPPORTED", "聚合或去重查询结果暂不支持编辑");
            }
            if (!(block.getFrom() instanceof SQLExprTableSource)) return ResultEditPlan.readOnly(
                    "JOIN_NOT_SUPPORTED", "联表或派生表查询结果暂不支持编辑");
            Optional<ResultMutationSource> source = resultMutationSource(sql);
            if (!source.isPresent()) return ResultEditPlan.readOnly(
                    "UNSUPPORTED_QUERY_SHAPE", "当前查询形态无法安全定位单一基表");
            return source.get().editableForUpdate() ? ResultEditPlan.editable(source.get())
                    : ResultEditPlan.readOnly(source.get(), "FOR_UPDATE_REQUIRED", "需要显式执行单表 FOR UPDATE 查询");
        } catch (RuntimeException exception) {
            return ResultEditPlan.readOnly("SQL_PARSE_FAILED", "SQL 无法安全解析，结果保持只读");
        }
    }

    private static boolean hasAggregate(SQLSelectQueryBlock block) {
        for (SQLSelectItem item : block.getSelectList()) if (item.getExpr() instanceof SQLAggregateExpr) return true;
        return false;
    }

    @Override public String appendResultLocatorColumns(String sql, List<String> expressions, List<String> aliases) {
        if (expressions == null || expressions.isEmpty() || expressions.size() != aliases.size()) return sql;
        SQLStatement statement = SQLUtils.parseSingleMysqlStatement(sql);
        if (!(statement instanceof SQLSelectStatement)) return sql;
        SQLSelectQueryBlock block = ((SQLSelectStatement) statement).getSelect().getQueryBlock();
        if (block == null) return sql;
        qualifyBareWildcards(block);
        for (int index = 0; index < expressions.size(); index++) {
            block.addSelectItem(SQLUtils.toSQLExpr(expressions.get(index), com.alibaba.druid.DbType.mysql),
                    aliases.get(index));
        }
        return SQLUtils.toSQLString(statement, com.alibaba.druid.DbType.mysql);
    }

    private static void qualifyBareWildcards(SQLSelectQueryBlock block) {
        if (!(block.getFrom() instanceof SQLExprTableSource)) return;
        SQLExprTableSource source = (SQLExprTableSource) block.getFrom();
        String alias = source.getAlias();
        String qualifier = alias == null || alias.trim().isEmpty()
                ? SQLUtils.toSQLString(source.getExpr(), DbType.mysql) : alias;
        for (SQLSelectItem item : block.getSelectList()) {
            if (item.getExpr() instanceof SQLAllColumnExpr) {
                item.setExpr(SQLUtils.toSQLExpr(qualifier + ".*", DbType.mysql));
            }
        }
    }

    @Override public String appendResultLocatorPredicate(String sql, List<String> predicates) {
        if (predicates == null || predicates.isEmpty()) return "";
        SQLStatement statement = SQLUtils.parseSingleMysqlStatement(sql);
        if (!(statement instanceof SQLSelectStatement)) return "";
        SQLSelectQueryBlock block = ((SQLSelectStatement) statement).getSelect().getQueryBlock();
        if (block == null) return "";
        block.addCondition(SQLUtils.toSQLExpr(String.join(" AND ", predicates), DbType.mysql));
        block.setLimit(null);
        return SQLUtils.toSQLString(statement, DbType.mysql);
    }

    private static String sourceColumnName(SQLExpr expression) {
        if (expression instanceof SQLIdentifierExpr) return ((SQLIdentifierExpr) expression).getName();
        if (expression instanceof SQLPropertyExpr) return ((SQLPropertyExpr) expression).getName();
        return "";
    }

    private static String normalizedIdentifier(String value) {
        if (value == null) return "";
        String normalized = value.trim();
        if (normalized.length() >= 2 && normalized.charAt(0) == '`'
                && normalized.charAt(normalized.length() - 1) == '`') {
            normalized = normalized.substring(1, normalized.length() - 1).replace("``", "`");
        }
        return normalized;
    }

    private void addStatement(List<SqlStatement> statements, String script, int rawStart, int rawEnd) {
        int start = rawStart;
        int end = rawEnd;
        while (start < end && Character.isWhitespace(script.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(script.charAt(end - 1))) {
            end--;
        }
        if (start < end) {
            String text = script.substring(start, end);
            if (SqlCommentSupport.hasExecutableContent(text, SqlCommentSupport.Dialect.MYSQL)) {
                statements.add(new SqlStatement(text, start, end, classify(text)));
            }
        }
    }

    private static DelimiterDirective delimiterDirective(String script, int offset) {
        int cursor = offset;
        while (cursor < script.length() && (script.charAt(cursor) == ' ' || script.charAt(cursor) == '\t')) {
            cursor++;
        }
        String keyword = "DELIMITER";
        if (cursor + keyword.length() > script.length()
                || !script.regionMatches(true, cursor, keyword, 0, keyword.length())) {
            return null;
        }
        cursor += keyword.length();
        if (cursor >= script.length() || !Character.isWhitespace(script.charAt(cursor))) {
            return null;
        }
        while (cursor < script.length() && (script.charAt(cursor) == ' ' || script.charAt(cursor) == '\t')) {
            cursor++;
        }
        int valueStart = cursor;
        while (cursor < script.length() && script.charAt(cursor) != '\r' && script.charAt(cursor) != '\n') {
            cursor++;
        }
        String delimiter = script.substring(valueStart, cursor).trim();
        if (delimiter.isEmpty()) {
            return null;
        }
        while (cursor < script.length() && (script.charAt(cursor) == '\r' || script.charAt(cursor) == '\n')) {
            cursor++;
        }
        return new DelimiterDirective(delimiter, cursor);
    }

    private static boolean onlyWhitespace(String script, int start, int end) {
        for (int i = start; i < end; i++) {
            if (!Character.isWhitespace(script.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDashComment(String script, int offset) {
        return offset >= script.length() || Character.isWhitespace(script.charAt(offset));
    }

    private enum State {
        NORMAL,
        SINGLE_QUOTE,
        DOUBLE_QUOTE,
        BACKTICK,
        LINE_COMMENT,
        BLOCK_COMMENT
    }

    private static final class DelimiterDirective {
        private final String delimiter;
        private final int nextOffset;

        private DelimiterDirective(String delimiter, int nextOffset) {
            this.delimiter = delimiter;
            this.nextOffset = nextOffset;
        }

        private String delimiter() { return delimiter; }
        private int nextOffset() { return nextOffset; }
    }
}
