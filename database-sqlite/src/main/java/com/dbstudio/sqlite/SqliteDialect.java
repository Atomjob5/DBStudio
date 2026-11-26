package com.dbstudio.sqlite;

import com.alibaba.druid.DbType;
import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLExpr;
import com.alibaba.druid.sql.ast.SQLLimit;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.expr.SQLAllColumnExpr;
import com.alibaba.druid.sql.ast.expr.SQLAggregateExpr;
import com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr;
import com.alibaba.druid.sql.ast.expr.SQLIntegerExpr;
import com.alibaba.druid.sql.ast.expr.SQLPropertyExpr;
import com.alibaba.druid.sql.ast.statement.SQLDeleteStatement;
import com.alibaba.druid.sql.ast.statement.SQLExprTableSource;
import com.alibaba.druid.sql.ast.statement.SQLSelectItem;
import com.alibaba.druid.sql.ast.statement.SQLSelectQueryBlock;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import com.alibaba.druid.sql.ast.statement.SQLUpdateStatement;
import com.dbstudio.spi.DatabaseObject;
import com.dbstudio.spi.ResultEditPlan;
import com.dbstudio.spi.ResultMutationSource;
import com.dbstudio.spi.SqlCommentSupport;
import com.dbstudio.spi.SqlDiagnostic;
import com.dbstudio.spi.SqlDialect;
import com.dbstudio.spi.SqlDmlRiskAnalyzer;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.SqlSyntaxDiagnosticSupport;
import com.dbstudio.spi.SqlTextCompactor;
import com.dbstudio.spi.SqlTextFormatter;
import com.dbstudio.spi.StatementType;
import com.dbstudio.spi.TransactionEffect;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SQLite SQL 方言适配器：处理触发器拆分、词法格式化/压缩、安全诊断与原生分页。 */
public final class SqliteDialect implements SqlDialect {
    private static final Pattern FIRST_WORD = Pattern.compile(
            "(?is)^\\s*(?:/\\*.*?\\*/\\s*)*(?:--[^\\r\\n]*(?:[\\r\\n]+|$)\\s*)*([a-z]+)");
    private static final Pattern TRIGGER_PREFIX = Pattern.compile(
            "(?is)^(?:\\s|/\\*.*?\\*/|--[^\\r\\n]*(?:[\\r\\n]+|$))*CREATE\\s+(?:TEMP(?:ORARY)?\\s+)?TRIGGER\\b.*");
    private static final Pattern SQLITE_SYNTAX_EXEMPT_PREFIX = Pattern.compile(
            "(?is)^\\s*(?:/\\*.*?\\*/\\s*)*(?:--[^\\r\\n]*(?:[\\r\\n]+|$)\\s*)*"
                    + "(?:PRAGMA|VACUUM|ATTACH|DETACH|REINDEX|ANALYZE|EXPLAIN|REPLACE|"
                    + "BEGIN|COMMIT|END|ROLLBACK|SAVEPOINT|RELEASE|"
                    + "CREATE\\s+(?:TEMP(?:ORARY)?\\s+)?TRIGGER|CREATE\\s+VIRTUAL\\s+TABLE)\\b.*");
    private static final Pattern SQLITE_SYNTAX_EXEMPT_CLAUSE = Pattern.compile(
            "(?is).*\\b(?:INSERT\\s+OR\\s+(?:ABORT|FAIL|IGNORE|REPLACE|ROLLBACK)|ON\\s+CONFLICT|"
                    + "WITHOUT\\s+ROWID|AUTOINCREMENT|GLOB|RETURNING)\\b.*");
    private static final Set<String> KEYWORDS = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(
            "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE", "REPLACE",
            "CREATE", "ALTER", "DROP", "TABLE", "VIEW", "INDEX", "TRIGGER", "TEMP", "TEMPORARY",
            "JOIN", "LEFT", "RIGHT", "FULL", "INNER", "OUTER", "CROSS", "NATURAL", "ON", "USING",
            "GROUP", "BY", "ORDER", "HAVING", "LIMIT", "OFFSET", "UNION", "INTERSECT", "EXCEPT",
            "ALL", "DISTINCT", "AS", "AND", "OR", "NOT", "NULL", "IS", "IN", "EXISTS", "BETWEEN",
            "LIKE", "GLOB", "REGEXP", "MATCH", "CASE", "WHEN", "THEN", "ELSE", "END", "WITH",
            "RECURSIVE", "OVER", "PARTITION", "ROWS", "RANGE", "GROUPS", "FILTER", "CONFLICT",
            "DO", "NOTHING", "RETURNING", "ABORT", "FAIL", "IGNORE", "ROLLBACK", "COMMIT", "BEGIN",
            "TRANSACTION", "DEFERRED", "IMMEDIATE", "EXCLUSIVE", "SAVEPOINT", "RELEASE", "TO",
            "PRAGMA", "EXPLAIN", "QUERY", "PLAN", "VACUUM", "REINDEX", "ANALYZE", "ATTACH", "DETACH",
            "PRIMARY", "KEY", "AUTOINCREMENT", "UNIQUE", "CHECK", "DEFAULT", "COLLATE", "NOCASE",
            "FOREIGN", "REFERENCES", "CASCADE", "RESTRICT", "WITHOUT", "ROWID", "STRICT",
            "GENERATED", "ALWAYS", "STORED", "VIRTUAL", "IF", "COUNT", "SUM", "AVG", "MIN", "MAX",
            "COALESCE", "IFNULL", "NULLIF", "IIF", "PRINTF", "SUBSTR", "INSTR", "LENGTH", "LOWER",
            "UPPER", "TRIM", "JSON_EXTRACT", "GROUP_CONCAT", "SQLITE_VERSION", "CURRENT_DATE",
            "CURRENT_TIME", "CURRENT_TIMESTAMP", "ROW_NUMBER", "RANK")));

    @Override
    public String id() {
        return "sqlite";
    }

    @Override
    public String quoteIdentifier(String identifier) {
        return SqliteMetadataAdapter.quote(identifier);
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
        State state = State.NORMAL;
        int start = 0;
        boolean triggerHeader = false;
        boolean triggerChecked = false;
        int triggerBodyDepth = 0;
        int caseDepth = 0;

        for (int index = 0; index < script.length(); index++) {
            char current = script.charAt(index);
            char next = index + 1 < script.length() ? script.charAt(index + 1) : '\0';
            switch (state) {
                case NORMAL:
                    if (current == '\'') {
                        state = State.SINGLE_QUOTE;
                    } else if (current == '"') {
                        state = State.DOUBLE_QUOTE;
                    } else if (current == '`') {
                        state = State.BACKTICK;
                    } else if (current == '[') {
                        state = State.BRACKET;
                    } else if (current == '-' && next == '-') {
                        state = State.LINE_COMMENT;
                        index++;
                    } else if (current == '/' && next == '*') {
                        state = State.BLOCK_COMMENT;
                        index++;
                    } else if (isWordStart(current)) {
                        int wordStart = index;
                        while (index + 1 < script.length() && isWordPart(script.charAt(index + 1))) {
                            index++;
                        }
                        String word = script.substring(wordStart, index + 1).toUpperCase(Locale.ROOT);
                        if (!triggerChecked && "CREATE".equals(word)) {
                            triggerChecked = true;
                        }
                        if (triggerChecked && !triggerHeader && triggerBodyDepth == 0 && "TRIGGER".equals(word)) {
                            if (TRIGGER_PREFIX.matcher(script.substring(start, index + 1)).matches()) {
                                triggerHeader = true;
                            }
                        } else if (triggerHeader && "BEGIN".equals(word)) {
                            triggerHeader = false;
                            triggerBodyDepth = 1;
                            caseDepth = 0;
                        } else if (triggerBodyDepth > 0) {
                            if ("CASE".equals(word)) {
                                caseDepth++;
                            } else if ("END".equals(word)) {
                                if (caseDepth > 0) caseDepth--;
                                else triggerBodyDepth--;
                            }
                        }
                    } else if (current == ';' && triggerBodyDepth == 0) {
                        addStatement(statements, script, start, index);
                        start = index + 1;
                        triggerHeader = false;
                        triggerChecked = false;
                        caseDepth = 0;
                    }
                    break;
                case SINGLE_QUOTE:
                    if (current == '\'' && next == '\'') index++;
                    else if (current == '\'') state = State.NORMAL;
                    break;
                case DOUBLE_QUOTE:
                    if (current == '"' && next == '"') index++;
                    else if (current == '"') state = State.NORMAL;
                    break;
                case BACKTICK:
                    if (current == '`' && next == '`') index++;
                    else if (current == '`') state = State.NORMAL;
                    break;
                case BRACKET:
                    if (current == ']') state = State.NORMAL;
                    break;
                case LINE_COMMENT:
                    if (current == '\r' || current == '\n') state = State.NORMAL;
                    break;
                case BLOCK_COMMENT:
                    if (current == '*' && next == '/') {
                        state = State.NORMAL;
                        index++;
                    }
                    break;
            }
        }
        addStatement(statements, script, start, script.length());
        return Collections.unmodifiableList(statements);
    }

    @Override
    public Optional<SqlStatement> currentStatement(String script, int cursorOffset) {
        SqlCommentSupport.CursorLine line = SqlCommentSupport.cursorLine(
                script, cursorOffset, SqlCommentSupport.Dialect.SQLITE);
        List<SqlStatement> statements = split(script);
        return SqlCommentSupport.statementOnCursorLine(
                script, SqlCommentSupport.Dialect.SQLITE, statements, cursorOffset, line);
    }

    @Override
    public StatementType classify(String sql) {
        if (sql == null) return StatementType.OTHER;
        Matcher matcher = FIRST_WORD.matcher(sql);
        if (!matcher.find()) return StatementType.OTHER;
        String keyword = matcher.group(1).toUpperCase(Locale.ROOT);
        if (Arrays.asList("SELECT", "WITH", "PRAGMA", "EXPLAIN", "VALUES").contains(keyword)) {
            return StatementType.QUERY;
        }
        if (Arrays.asList("INSERT", "REPLACE").contains(keyword)) return StatementType.INSERT;
        if ("UPDATE".equals(keyword)) return StatementType.UPDATE;
        if ("DELETE".equals(keyword)) return StatementType.DELETE;
        if (Arrays.asList("CREATE", "ALTER", "DROP", "VACUUM", "REINDEX", "ANALYZE", "ATTACH", "DETACH")
                .contains(keyword)) {
            return StatementType.DDL;
        }
        if (Arrays.asList("BEGIN", "COMMIT", "END", "ROLLBACK", "SAVEPOINT", "RELEASE").contains(keyword)) {
            return StatementType.TRANSACTION;
        }
        return StatementType.OTHER;
    }

    @Override
    public TransactionEffect transactionEffect(SqlStatement statement, boolean producedResultSet) {
        StatementType type = statement.type();
        String upper = statement.text().trim().toUpperCase(Locale.ROOT);
        if (type == StatementType.DDL) {
            if (upper.startsWith("VACUUM") || upper.startsWith("ATTACH") || upper.startsWith("DETACH")) {
                return TransactionEffect.NONE;
            }
            // SQLite 支持事务内 DDL（可被提交或回滚）
            return TransactionEffect.DIRTY;
        }
        if (type == StatementType.TRANSACTION) {
            if (upper.startsWith("COMMIT") || upper.startsWith("END")) {
                return TransactionEffect.END;
            }
            if (upper.startsWith("ROLLBACK")) {
                return upper.matches("(?is)^ROLLBACK\\s+(?:TRANSACTION\\s+)?TO\\b.*")
                        ? TransactionEffect.DIRTY : TransactionEffect.END;
            }
            return TransactionEffect.DIRTY;
        }
        if (type == StatementType.QUERY && upper.startsWith("PRAGMA")) {
            return TransactionEffect.NONE;
        }
        return SqlDialect.super.transactionEffect(statement, producedResultSet);
    }

    @Override
    public boolean requiresWhereClauseConfirmation(SqlStatement statement) {
        if (statement == null || statement.text() == null || statement.text().trim().isEmpty()) return false;
        try {
            SQLStatement parsed = SQLUtils.parseSingleStatement(statement.text(), DbType.sqlite);
            if (parsed instanceof SQLUpdateStatement) {
                return ((SQLUpdateStatement) parsed).getWhere() == null
                        && SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(statement.text(), false);
            }
            if (parsed instanceof SQLDeleteStatement) {
                return ((SQLDeleteStatement) parsed).getWhere() == null
                        && SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(statement.text(), false);
            }
            return SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(statement.text(), false);
        } catch (RuntimeException ignored) {
            return SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(statement.text(), false);
        }
    }

    @Override
    public String format(String sql) {
        return SqlTextFormatter.format(sql, SqlCommentSupport.Dialect.SQLITE);
    }

    @Override
    public List<SqlDiagnostic> syntaxDiagnostics(String script) {
        return SqlSyntaxDiagnosticSupport.analyze(script, split(script), new SqlSyntaxDiagnosticSupport.StatementParser() {
            @Override
            public void parse(String value) {
                // 先通过词法校验检查未闭合字符串、引号、方括号和块注释，避免漏报。
                SqlTextFormatter.format(value, SqlCommentSupport.Dialect.SQLITE);
                if (isDruidExemptSqliteStatement(value)) {
                    return;
                }
                SQLUtils.parseSingleStatement(value, DbType.sqlite);
            }
        });
    }

    @Override
    public String compact(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            return sql == null ? "" : sql;
        }
        // 校验注释/字符串/括号完整性
        SqlTextFormatter.format(sql, SqlCommentSupport.Dialect.SQLITE);
        if (!hasBracketIdentifier(sql) && !containsBackslashQuote(sql) && !isDruidExemptSqliteStatement(sql)) {
            try {
                String formatted = SQLUtils.format(sql, DbType.sqlite, new SQLUtils.FormatOption(true, false));
                String compacted = SqlTextCompactor.preserveComments(sql, formatted);
                if (compacted != null && !compacted.trim().isEmpty()) {
                    return compacted;
                }
            } catch (RuntimeException ignored) {
                // 回退到保真 SQLite 空白折叠
            }
        }
        return compactSqliteWhitespace(sql);
    }

    @Override
    public String previewQuery(DatabaseObject object, int maxRows) {
        return "SELECT *\nFROM " + qualifiedName(object.catalog(), object.schema(), object.name())
                + "\nLIMIT " + Math.max(1, maxRows) + ";";
    }

    @Override
    public PagePlan pageQuery(String sql, int offset, int limit) {
        if (sql == null || offset < 0 || limit < 1) return PagePlan.fallback(sql, offset, limit);
        try {
            SQLStatement parsed = SQLUtils.parseSingleStatement(sql, DbType.sqlite);
            if (!(parsed instanceof SQLSelectStatement)) return PagePlan.fallback(sql, offset, limit);
            SQLSelectStatement select = (SQLSelectStatement) parsed;
            if (select.getSelect().getWithSubQuery() != null) return PagePlan.fallback(sql, offset, limit);
            SQLSelectQueryBlock block = select.getSelect().getQueryBlock();
            if (block == null) return PagePlan.fallback(sql, offset, limit);
            boolean selectOwnedLimit = block.getLimit() == null && select.getSelect().getLimit() != null;
            SQLLimit existing = selectOwnedLimit ? select.getSelect().getLimit() : block.getLimit();
            String originalRendered = SQLUtils.toSQLString(select, DbType.sqlite);
            String originalSql = SqlTextCompactor.preserveComments(sql, originalRendered);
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
            SQLLimit next = new SQLLimit(new SQLIntegerExpr((int) effectiveOffset), new SQLIntegerExpr(fetch));
            next.setOffsetClause(true);
            if (selectOwnedLimit) {
                select.getSelect().setLimit(next);
            } else {
                block.setLimit(next);
            }
            String rewritten = SqlTextCompactor.preserveComments(sql, SQLUtils.toSQLString(select, DbType.sqlite));
            if (rewritten.equals(originalSql)) return PagePlan.fallback(sql, offset, limit);
            return PagePlan.nativePage(rewritten, limit);
        } catch (RuntimeException ignored) {
            return PagePlan.fallback(sql, offset, limit);
        }
    }

    @Override
    public String sqlLiteral(String value, int jdbcType) {
        if (value == null) return "NULL";
        if ((jdbcType == Types.BINARY || jdbcType == Types.VARBINARY || jdbcType == Types.LONGVARBINARY
                || jdbcType == Types.BLOB) && value.matches("(?i)^0x[0-9a-f]+$")) {
            return "X'" + value.substring(2) + "'";
        }
        return SqlDialect.super.sqlLiteral(value, jdbcType);
    }

    @Override
    public List<String> resultColumnNames(String sql) {
        try {
            SQLStatement statement = SQLUtils.parseSingleStatement(sql, DbType.sqlite);
            if (!(statement instanceof SQLSelectStatement)) return Collections.emptyList();
            SQLSelectQueryBlock block = ((SQLSelectStatement) statement).getSelect().getQueryBlock();
            if (block == null || block.selectItemHasAllColumn()) return Collections.emptyList();
            List<String> names = new ArrayList<String>(block.getSelectList().size());
            for (SQLSelectItem item : block.getSelectList()) {
                names.add(normalizedIdentifier(sourceColumnName(item.getExpr())));
            }
            return Collections.unmodifiableList(names);
        } catch (RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    @Override
    public List<String> resultColumnNames(String sql, int columnCount) {
        try {
            SQLStatement statement = SQLUtils.parseSingleStatement(sql, DbType.sqlite);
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

    @Override
    public Optional<ResultMutationSource> resultMutationSource(String sql) {
        try {
            SQLStatement statement = SQLUtils.parseSingleStatement(sql, DbType.sqlite);
            if (!(statement instanceof SQLSelectStatement)) return Optional.empty();
            SQLSelectStatement selectStatement = (SQLSelectStatement) statement;
            if (selectStatement.getSelect().getWithSubQuery() != null) return Optional.empty();
            SQLSelectQueryBlock block = selectStatement.getSelect().getQueryBlock();
            if (block == null || !(block.getFrom() instanceof SQLExprTableSource)) return Optional.empty();
            SQLExprTableSource source = (SQLExprTableSource) block.getFrom();
            String table = normalizedIdentifier(source.getTableName());
            if (table.isEmpty()) return Optional.empty();
            String catalog = normalizedIdentifier(source.getCatalog());
            if (catalog.isEmpty()) catalog = normalizedIdentifier(source.getSchema());
            return Optional.of(new ResultMutationSource(catalog, "", table,
                    normalizedIdentifier(source.getAlias()), false));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public ResultEditPlan resultEditPlan(String sql) {
        try {
            SQLStatement statement = SQLUtils.parseSingleStatement(sql, DbType.sqlite);
            if (!(statement instanceof SQLSelectStatement)) {
                return ResultEditPlan.readOnly("NOT_QUERY", "只有查询结果支持编辑");
            }
            SQLSelectStatement select = (SQLSelectStatement) statement;
            if (select.getSelect().getWithSubQuery() != null) {
                return ResultEditPlan.readOnly("CTE_NOT_SUPPORTED", "CTE 查询结果暂不支持编辑");
            }
            SQLSelectQueryBlock block = select.getSelect().getQueryBlock();
            if (block == null) {
                return ResultEditPlan.readOnly("SET_QUERY_NOT_SUPPORTED", "UNION 等集合查询结果暂不支持编辑");
            }
            if (block.getGroupBy() != null || block.isDistinct() || hasAggregate(block)) {
                return ResultEditPlan.readOnly("AGGREGATE_NOT_SUPPORTED", "聚合或去重查询结果暂不支持编辑");
            }
            if (!(block.getFrom() instanceof SQLExprTableSource)) {
                return ResultEditPlan.readOnly("JOIN_NOT_SUPPORTED", "联表或派生表查询结果暂不支持编辑");
            }
            Optional<ResultMutationSource> source = resultMutationSource(sql);
            if (!source.isPresent()) {
                return ResultEditPlan.readOnly("UNSUPPORTED_QUERY_SHAPE", "当前查询形态无法安全定位单一基表");
            }
            return ResultEditPlan.readOnly(source.get(), "FOR_UPDATE_UNSUPPORTED",
                    "SQLite 不支持 FOR UPDATE，结果集保持只读");
        } catch (RuntimeException exception) {
            return ResultEditPlan.readOnly("SQL_PARSE_FAILED", "SQL 无法安全解析，结果保持只读");
        }
    }

    private static boolean hasAggregate(SQLSelectQueryBlock block) {
        for (SQLSelectItem item : block.getSelectList()) {
            if (item.getExpr() instanceof SQLAggregateExpr) return true;
        }
        return false;
    }

    private static boolean isWildcard(SQLSelectItem item) {
        SQLExpr expr = item.getExpr();
        return expr instanceof SQLAllColumnExpr
                || (expr instanceof SQLPropertyExpr && "*".equals(((SQLPropertyExpr) expr).getName()));
    }

    private static String sourceColumnName(SQLExpr expression) {
        if (expression instanceof SQLIdentifierExpr) return ((SQLIdentifierExpr) expression).getName();
        if (expression instanceof SQLPropertyExpr) return ((SQLPropertyExpr) expression).getName();
        return "";
    }

    private static String normalizedIdentifier(String value) {
        if (value == null) return "";
        String normalized = value.trim();
        if (normalized.length() >= 2) {
            char first = normalized.charAt(0);
            char last = normalized.charAt(normalized.length() - 1);
            if (first == '"' && last == '"') {
                return normalized.substring(1, normalized.length() - 1).replace("\"\"", "\"");
            }
            if (first == '`' && last == '`') {
                return normalized.substring(1, normalized.length() - 1).replace("``", "`");
            }
            if (first == '[' && last == ']') {
                return normalized.substring(1, normalized.length() - 1);
            }
        }
        return normalized;
    }

    private static int probeLimit(int limit) {
        return limit >= Integer.MAX_VALUE ? Integer.MAX_VALUE : Math.max(2, limit + 1);
    }

    private static Long integerValue(SQLExpr expression) {
        if (!(expression instanceof SQLIntegerExpr)) return null;
        Number value = ((SQLIntegerExpr) expression).getNumber();
        if (value == null) return null;
        long result = value.longValue();
        return result >= 0 && result <= Integer.MAX_VALUE ? result : null;
    }

    private static boolean isDruidExemptSqliteStatement(String sql) {
        return SQLITE_SYNTAX_EXEMPT_PREFIX.matcher(sql).matches()
                || SQLITE_SYNTAX_EXEMPT_CLAUSE.matcher(sql).matches()
                || hasBracketIdentifier(sql);
    }

    private static boolean hasBracketIdentifier(String sql) {
        boolean single = false;
        boolean dbl = false;
        boolean backtick = false;
        for (int index = 0; index < sql.length(); index++) {
            char current = sql.charAt(index);
            char next = index + 1 < sql.length() ? sql.charAt(index + 1) : '\0';
            if (!single && !dbl && !backtick) {
                if (current == '-' && next == '-') {
                    while (index < sql.length() && sql.charAt(index) != '\r' && sql.charAt(index) != '\n') index++;
                    continue;
                }
                if (current == '/' && next == '*') {
                    int close = sql.indexOf("*/", index + 2);
                    index = close < 0 ? sql.length() : close + 1;
                    continue;
                }
                if (current == '[') return true;
                if (current == '\'') single = true;
                else if (current == '"') dbl = true;
                else if (current == '`') backtick = true;
            } else if (single && current == '\'') {
                if (next == '\'') index++;
                else single = false;
            } else if (dbl && current == '"') {
                if (next == '"') index++;
                else dbl = false;
            } else if (backtick && current == '`') {
                if (next == '`') index++;
                else backtick = false;
            }
        }
        return false;
    }

    private static boolean containsBackslashQuote(String sql) {
        return sql.indexOf("\\'") >= 0 || sql.indexOf("\\\"") >= 0;
    }

    private static String compactSqliteWhitespace(String sql) {
        StringBuilder result = new StringBuilder(sql.length());
        boolean whitespace = false;
        for (int index = 0; index < sql.length();) {
            char current = sql.charAt(index);
            char next = index + 1 < sql.length() ? sql.charAt(index + 1) : '\0';
            if (Character.isWhitespace(current)) {
                whitespace = true;
                index++;
                continue;
            }
            if (whitespace && result.length() > 0 && result.charAt(result.length() - 1) != '\n') {
                result.append(' ');
            }
            whitespace = false;
            if (current == '\'' || current == '"' || current == '`') {
                int end = sqliteQuotedEnd(sql, index, current);
                result.append(sql, index, end);
                index = end;
                continue;
            }
            if (current == '[') {
                int close = sql.indexOf(']', index + 1);
                int end = close < 0 ? sql.length() : close + 1;
                result.append(sql, index, end);
                index = end;
                continue;
            }
            if (current == '/' && next == '*') {
                int close = sql.indexOf("*/", index + 2);
                int end = close < 0 ? sql.length() : close + 2;
                result.append(sql, index, end);
                index = end;
                continue;
            }
            if (current == '-' && next == '-') {
                int end = index + 2;
                while (end < sql.length() && sql.charAt(end) != '\r' && sql.charAt(end) != '\n') end++;
                result.append(sql, index, end);
                index = end;
                if (index < sql.length()) {
                    result.append('\n');
                    while (index < sql.length() && (sql.charAt(index) == '\r' || sql.charAt(index) == '\n')) index++;
                }
                continue;
            }
            result.append(current);
            index++;
        }
        while (result.length() > 0 && Character.isWhitespace(result.charAt(result.length() - 1))) {
            result.setLength(result.length() - 1);
        }
        return result.toString();
    }

    private static int sqliteQuotedEnd(String sql, int start, char quote) {
        for (int index = start + 1; index < sql.length(); index++) {
            char current = sql.charAt(index);
            if (current == quote) {
                if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) {
                    index++;
                    continue;
                }
                return index + 1;
            }
        }
        return sql.length();
    }

    private void addStatement(List<SqlStatement> statements, String script, int rawStart, int rawEnd) {
        int start = rawStart;
        int end = rawEnd;
        while (start < end && Character.isWhitespace(script.charAt(start))) start++;
        while (end > start && Character.isWhitespace(script.charAt(end - 1))) end--;
        if (start < end) {
            String text = script.substring(start, end);
            if (SqlCommentSupport.hasExecutableContent(text, SqlCommentSupport.Dialect.SQLITE)) {
                statements.add(new SqlStatement(text, start, end, classify(text)));
            }
        }
    }

    private static boolean isWordStart(char value) {
        return Character.isLetter(value) || value == '_';
    }

    private static boolean isWordPart(char value) {
        return Character.isLetterOrDigit(value) || value == '_';
    }

    private enum State {
        NORMAL,
        SINGLE_QUOTE,
        DOUBLE_QUOTE,
        BACKTICK,
        BRACKET,
        LINE_COMMENT,
        BLOCK_COMMENT
    }
}
