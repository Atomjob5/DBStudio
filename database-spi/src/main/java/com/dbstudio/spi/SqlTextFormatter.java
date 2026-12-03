package com.dbstudio.spi;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Formats SQL in PL/SQL Developer style while changing whitespace between original lexical fragments only. */
public final class SqlTextFormatter {
    private static final int MAX_INDENT = 64;
    private static final int INLINE_CASE_MAX_LENGTH = 60;

    private static final Set<String> JOIN_MODIFIERS = new HashSet<String>(Arrays.asList(
            "left", "right", "full", "inner", "cross", "natural"));

    private static final Set<String> SET_OPERATORS = new HashSet<String>(Arrays.asList(
            "union", "intersect", "minus", "except"));

    private static final Set<String> KEYWORDS_WITH_SPACE_BEFORE_PAREN = new HashSet<String>(Arrays.asList(
            "in", "not", "and", "or", "on", "where", "having", "when", "then", "else", "case",
            "as", "values", "set", "using", "exists", "any", "all", "some", "from", "join",
            "select", "into", "table", "over", "within", "check", "constraint", "references",
            "if", "elsif", "elseif", "while", "return", "returning", "distinct", "is", "like",
            "between", "escape", "cast", "with", "except", "intersect", "union", "minus",
            "filter", "partition", "order", "group", "by", "row", "rows", "range"));

    private static final Set<String> BINARY_OPERATORS = new HashSet<String>(Arrays.asList(
            "=", "!=", "<>", "^=", "<=", ">=", "<", ">", ":=", "||", "=>", "::", "&&",
            "<<", ">>", "->>", "->", "+", "-", "*", "/", "%"));

    private static final Set<String> COMPOUND_SYMBOLS = new HashSet<String>(Arrays.asList(
            "<=", ">=", "<>", "!=", "^=", ":=", "||", "=>", "..", "::", "&&", "<<", ">>", "->>", "->"));

    private SqlTextFormatter() { }

    public static String format(String source, boolean mysql) {
        return format(source, mysql ? SqlCommentSupport.Dialect.MYSQL : SqlCommentSupport.Dialect.ORACLE);
    }

    public static String format(String source, SqlCommentSupport.Dialect dialect) {
        if (source == null || source.trim().isEmpty()) return source == null ? "" : source;
        boolean mysql = dialect == SqlCommentSupport.Dialect.MYSQL;
        List<Token> tokens = tokenize(source, dialect, mysql);
        // The server SQL mode is not available here. Refuse ambiguous MySQL
        // backslash quoting rather than changing text inside a different literal.
        if (mysql && source.indexOf('\\') >= 0) {
            requireSameFragments(tokens, tokenize(source, dialect, false));
        }
        if (tokens.isEmpty()) return source;

        String result = render(tokens, dialect);
        requireSameFragments(tokens, tokenize(result, dialect, mysql));
        if (mysql && source.indexOf('\\') >= 0) {
            requireSameFragments(tokens, tokenize(result, dialect, false));
        }
        return result;
    }

    private static String render(List<Token> tokens, SqlCommentSupport.Dialect dialect) {
        boolean mysql = dialect == SqlCommentSupport.Dialect.MYSQL;
        boolean oracle = dialect == SqlCommentSupport.Dialect.ORACLE;

        StringBuilder out = new StringBuilder(tokens.size() * 8 + 32);
        Deque<Block> stack = new ArrayDeque<Block>();
        stack.push(new Block(BlockKind.ROOT, 0));

        int lineLength = 0;
        boolean atLineStart = true;
        int pendingNewlineIndent = -1;
        boolean suppressNextSpace = false;

        int n = tokens.size();
        for (int i = 0; i < n; i++) {
            Token curr = tokens.get(i);
            Token prev = i > 0 ? tokens.get(i - 1) : null;
            Token next = i + 1 < n ? tokens.get(i + 1) : null;
            Block block = stack.peek();

            if (curr.kind == Kind.LINE_COMMENT) {
                boolean standalone = prev == null
                        || prev.text.equals(";")
                        || prev.kind == Kind.LINE_COMMENT
                        || (prev.kind == Kind.COMMENT && curr.hadNewlineBefore)
                        || (curr.hadNewlineBefore && pendingNewlineIndent >= 0);
                if (prev != null && !atLineStart) {
                    if (standalone) {
                        int indent = pendingNewlineIndent >= 0 ? pendingNewlineIndent : block.baseIndent;
                        out.append('\n').append(spaces(indent));
                        lineLength = indent;
                        atLineStart = true;
                    } else if (!(mysql && curr.text.startsWith("#") && !curr.hadSpaceBefore)) {
                        out.append(' ');
                        lineLength += 1;
                    }
                } else if (atLineStart && pendingNewlineIndent >= 0) {
                    out.append(spaces(pendingNewlineIndent));
                    lineLength = pendingNewlineIndent;
                } else if (prev == null) {
                    // leading line comment at column 0
                }
                if (atLineStart && out.length() > 0 && out.charAt(out.length() - 1) == '\n' && pendingNewlineIndent < 0) {
                    out.append(spaces(block.baseIndent));
                    lineLength = block.baseIndent;
                }
                out.append(curr.text);
                lineLength += curr.text.length();
                atLineStart = false;
                // Always break after a line comment; preserve pending list/clause indent if any.
                if (pendingNewlineIndent < 0) {
                    pendingNewlineIndent = block.currentLineIndent();
                }
                suppressNextSpace = false;
                continue;
            }

            if (curr.kind == Kind.COMMENT) {
                boolean standalone = prev == null
                        || prev.text.equals(";")
                        || prev.kind == Kind.LINE_COMMENT
                        || (curr.hadNewlineBefore && (pendingNewlineIndent >= 0 || prev.kind == Kind.COMMENT));
                if (pendingNewlineIndent >= 0) {
                    if (standalone || curr.hadNewlineBefore) {
                        out.append('\n').append(spaces(pendingNewlineIndent));
                        lineLength = pendingNewlineIndent;
                        atLineStart = true;
                    } else if (!atLineStart) {
                        out.append(' ');
                        lineLength += 1;
                    }
                    if (!standalone && !curr.hadNewlineBefore) {
                        // Keep pendingNewlineIndent for the token after inline comment
                    } else {
                        pendingNewlineIndent = -1;
                    }
                } else if (prev != null && standalone) {
                    out.append('\n').append(spaces(block.baseIndent));
                    lineLength = block.baseIndent;
                    atLineStart = true;
                } else if (prev != null && !atLineStart) {
                    if (!prev.text.equals("(")) {
                        out.append(' ');
                        lineLength += 1;
                    }
                }
                out.append(curr.text);
                lineLength += curr.text.length();
                atLineStart = false;
                if (standalone && next != null) {
                    pendingNewlineIndent = block.currentLineIndent();
                }
                suppressNextSpace = false;
                continue;
            }

            // Handle pending newline from previous token (';', ',', LINE_COMMENT, etc.)
            if (pendingNewlineIndent >= 0) {
                int indent = pendingNewlineIndent;
                pendingNewlineIndent = -1;
                // Adjust indent if curr closes a block or dedents a clause
                if (curr.text.equals(")") && (block.kind == BlockKind.SUBQUERY || block.kind == BlockKind.CREATE_TABLE_COLS)) {
                    indent = block.parentBaseIndent;
                } else if (curr.kind == Kind.WORD && curr.lower.equals("end")
                        && (block.kind == BlockKind.CASE_BLOCK || block.kind == BlockKind.PLSQL_BLOCK)) {
                    indent = block.kind == BlockKind.CASE_BLOCK ? block.baseIndent : block.parentBaseIndent;
                } else if (curr.kind == Kind.WORD && isPlsqlDedent(curr.lower) && block.kind == BlockKind.PLSQL_BLOCK) {
                    indent = block.parentBaseIndent;
                } else if (curr.kind == Kind.WORD && curr.lower.equals("begin")
                        && block.kind == BlockKind.PLSQL_BLOCK && block.clause == Clause.DECLARE) {
                    indent = block.parentBaseIndent;
                } else if ((block.kind == BlockKind.ROOT || block.kind == BlockKind.SUBQUERY || block.kind == BlockKind.PLSQL_BLOCK)
                        && curr.kind == Kind.WORD) {
                    int clauseIndent = computeClauseBreakIndent(tokens, i, prev, next, block, false);
                    if (clauseIndent >= 0) {
                        indent = clauseIndent;
                    }
                }
                out.append('\n').append(spaces(indent));
                lineLength = indent;
                atLineStart = true;
                suppressNextSpace = true;
            }

            // Determine structural block transitions and clause line breaks before emitting curr
            if (curr.text.equals("(")) {
                Token nextNonComment = nextNonComment(tokens, i + 1);
                boolean isSubquery = nextNonComment != null && nextNonComment.kind == Kind.WORD
                        && (nextNonComment.lower.equals("select") || nextNonComment.lower.equals("with"));
                boolean isCreateTableCols = !isSubquery && block.isCreateTableHeader
                        && (block.kind == BlockKind.ROOT || block.kind == BlockKind.PLSQL_BLOCK);

                if (prev != null && !atLineStart && !suppressNextSpace) {
                    if (needsSpaceBeforeOpenParen(prev, curr, tokens, i)) {
                        out.append(' ');
                        lineLength += 1;
                    }
                }
                out.append('(');
                lineLength += 1;
                atLineStart = false;
                suppressNextSpace = false;

                if (isSubquery) {
                    int subIndent = block.baseIndent + 2;
                    Block sub = new Block(BlockKind.SUBQUERY, subIndent);
                    sub.parentBaseIndent = block.baseIndent;
                    stack.push(sub);
                    pendingNewlineIndent = subIndent;
                } else if (isCreateTableCols) {
                    block.isCreateTableHeader = false;
                    int colIndent = block.baseIndent + 2;
                    Block ddl = new Block(BlockKind.CREATE_TABLE_COLS, colIndent);
                    ddl.parentBaseIndent = block.baseIndent;
                    stack.push(ddl);
                    pendingNewlineIndent = colIndent;
                } else {
                    Block parens = new Block(BlockKind.PARENS, block.baseIndent);
                    parens.parentBaseIndent = block.baseIndent;
                    stack.push(parens);
                }
                continue;
            }

            if (curr.text.equals(")")) {
                if (stack.size() > 1 && (block.kind == BlockKind.PARENS
                        || block.kind == BlockKind.SUBQUERY
                        || block.kind == BlockKind.CREATE_TABLE_COLS)) {
                    Block popped = stack.pop();
                    block = stack.peek();
                    if ((popped.kind == BlockKind.SUBQUERY || popped.kind == BlockKind.CREATE_TABLE_COLS)
                            && !atLineStart) {
                        out.append('\n').append(spaces(popped.parentBaseIndent));
                        lineLength = popped.parentBaseIndent;
                        atLineStart = true;
                    }
                }
                out.append(')');
                lineLength += 1;
                atLineStart = false;
                suppressNextSpace = false;
                continue;
            }

            if (curr.text.equals(";")) {
                out.append(';');
                lineLength += 1;
                atLineStart = false;
                suppressNextSpace = false;
                block.resetStatement();
                if (next != null) {
                    pendingNewlineIndent = block.baseIndent;
                }
                continue;
            }

            if (curr.text.equals(",")) {
                out.append(',');
                lineLength += 1;
                atLineStart = false;
                suppressNextSpace = false;
                if (block.kind == BlockKind.CREATE_TABLE_COLS) {
                    pendingNewlineIndent = block.baseIndent;
                } else if (block.kind == BlockKind.ROOT || block.kind == BlockKind.SUBQUERY
                        || block.kind == BlockKind.PLSQL_BLOCK) {
                    if (block.clause == Clause.SELECT) {
                        pendingNewlineIndent = block.baseIndent + 7;
                    } else if (block.clause == Clause.FROM) {
                        pendingNewlineIndent = block.baseIndent + 5;
                    } else if (block.clause == Clause.GROUP_BY || block.clause == Clause.ORDER_BY) {
                        pendingNewlineIndent = block.baseIndent + 9;
                    } else if (block.clause == Clause.SET) {
                        pendingNewlineIndent = block.baseIndent + 4;
                    } else if (block.clause == Clause.WITH) {
                        pendingNewlineIndent = block.baseIndent;
                    }
                }
                continue;
            }

            // Oracle standalone '/' script delimiter
            if (oracle && curr.text.equals("/") && prev != null && prev.text.equals(";")
                    && (next == null || next.hadNewlineBefore || curr.hadNewlineBefore)) {
                if (!atLineStart) {
                    out.append('\n');
                    lineLength = 0;
                    atLineStart = true;
                }
                out.append('/');
                lineLength += 1;
                atLineStart = false;
                if (next != null) {
                    pendingNewlineIndent = block.baseIndent;
                }
                continue;
            }

            // Check CASE / END
            if (curr.kind == Kind.WORD && curr.lower.equals("case")) {
                boolean inlineCase = isShortInlineCase(tokens, i);
                int caseIndent = block.currentItemIndent(lineLength);
                if (prev != null && !atLineStart && !suppressNextSpace) {
                    if (needsSpaceBetween(prev, curr, mysql)) {
                        out.append(' ');
                        lineLength += 1;
                    }
                }
                out.append(curr.text);
                lineLength += curr.text.length();
                atLineStart = false;
                suppressNextSpace = false;

                Block caseBlock = new Block(inlineCase ? BlockKind.CASE_INLINE : BlockKind.CASE_BLOCK,
                        inlineCase ? block.baseIndent : caseIndent);
                caseBlock.parentBaseIndent = block.baseIndent;
                stack.push(caseBlock);
                continue;
            }

            if (curr.kind == Kind.WORD && curr.lower.equals("end")) {
                if (block.kind == BlockKind.CASE_INLINE) {
                    stack.pop();
                    block = stack.peek();
                } else if (block.kind == BlockKind.CASE_BLOCK) {
                    if (!atLineStart) {
                        out.append('\n').append(spaces(block.baseIndent));
                        lineLength = block.baseIndent;
                        atLineStart = true;
                    }
                    out.append(curr.text);
                    lineLength += curr.text.length();
                    atLineStart = false;
                    suppressNextSpace = false;
                    stack.pop();
                    continue;
                } else if (block.kind == BlockKind.PLSQL_BLOCK) {
                    if (!atLineStart) {
                        out.append('\n').append(spaces(block.parentBaseIndent));
                        lineLength = block.parentBaseIndent;
                        atLineStart = true;
                    }
                    out.append(curr.text);
                    lineLength += curr.text.length();
                    atLineStart = false;
                    suppressNextSpace = false;
                    stack.pop();
                    continue;
                }
            }

            if (block.kind == BlockKind.CASE_BLOCK && curr.kind == Kind.WORD
                    && (curr.lower.equals("when") || curr.lower.equals("else"))) {
                if (!atLineStart) {
                    int indent = block.baseIndent + 2;
                    out.append('\n').append(spaces(indent));
                    lineLength = indent;
                    atLineStart = true;
                }
                out.append(curr.text);
                lineLength += curr.text.length();
                atLineStart = false;
                suppressNextSpace = false;
                continue;
            }

            // PL/SQL block keywords at ROOT or PLSQL_BLOCK
            if ((block.kind == BlockKind.ROOT || block.kind == BlockKind.PLSQL_BLOCK)
                    && curr.kind == Kind.WORD) {
                if (curr.lower.equals("declare") && prev == null || (curr.lower.equals("declare") && prev != null && prev.text.equals(";"))) {
                    emitBreakIfNeeded(out, atLineStart, block.baseIndent);
                    out.append(curr.text);
                    lineLength = block.baseIndent + curr.text.length();
                    atLineStart = false;
                    suppressNextSpace = false;
                    Block pl = new Block(BlockKind.PLSQL_BLOCK, block.baseIndent + 2);
                    pl.parentBaseIndent = block.baseIndent;
                    pl.clause = Clause.DECLARE;
                    stack.push(pl);
                    pendingNewlineIndent = pl.baseIndent;
                    continue;
                }
                if (curr.lower.equals("begin") && isPlsqlBeginStart(prev, block)) {
                    if (block.kind == BlockKind.PLSQL_BLOCK && block.clause == Clause.DECLARE) {
                        if (!atLineStart) {
                            out.append('\n').append(spaces(block.parentBaseIndent));
                            lineLength = block.parentBaseIndent;
                            atLineStart = true;
                        }
                        out.append(curr.text);
                        lineLength = block.parentBaseIndent + curr.text.length();
                        atLineStart = false;
                        block.clause = Clause.NONE;
                        pendingNewlineIndent = block.baseIndent;
                        continue;
                    } else {
                        if (prev != null && !atLineStart) {
                            out.append('\n').append(spaces(block.baseIndent));
                            lineLength = block.baseIndent;
                            atLineStart = true;
                        }
                        out.append(curr.text);
                        lineLength = block.baseIndent + curr.text.length();
                        atLineStart = false;
                        Block pl = new Block(BlockKind.PLSQL_BLOCK, block.baseIndent + 2);
                        pl.parentBaseIndent = block.baseIndent;
                        stack.push(pl);
                        pendingNewlineIndent = pl.baseIndent;
                        continue;
                    }
                }
                if (block.kind == BlockKind.PLSQL_BLOCK && (curr.lower.equals("exception")
                        || curr.lower.equals("elsif") || curr.lower.equals("else"))) {
                    if (!atLineStart) {
                        out.append('\n').append(spaces(block.parentBaseIndent));
                        lineLength = block.parentBaseIndent;
                        atLineStart = true;
                    }
                    out.append(curr.text);
                    lineLength = block.parentBaseIndent + curr.text.length();
                    atLineStart = false;
                    if (curr.lower.equals("exception") || curr.lower.equals("else")) {
                        pendingNewlineIndent = block.baseIndent;
                    }
                    continue;
                }
                if (block.kind == BlockKind.PLSQL_BLOCK && curr.lower.equals("then")
                        && block.inIfHeader) {
                    block.inIfHeader = false;
                    if (!atLineStart) {
                        out.append(' ');
                        lineLength += 1;
                    }
                    out.append(curr.text);
                    lineLength += curr.text.length();
                    atLineStart = false;
                    Block pl = new Block(BlockKind.PLSQL_BLOCK, block.baseIndent + 2);
                    pl.parentBaseIndent = block.baseIndent;
                    stack.push(pl);
                    pendingNewlineIndent = pl.baseIndent;
                    continue;
                }
                if (block.kind == BlockKind.PLSQL_BLOCK && curr.lower.equals("if")
                        && (prev == null || prev.text.equals(";") || prev.kind == Kind.LINE_COMMENT
                        || (prev.kind == Kind.WORD && (prev.lower.equals("begin") || prev.lower.equals("then") || prev.lower.equals("else") || prev.lower.equals("loop"))))) {
                    block.inIfHeader = true;
                }
                if (block.kind == BlockKind.PLSQL_BLOCK && curr.lower.equals("loop")
                        && (prev == null || !prev.lower.equals("end"))) {
                    if (!atLineStart) {
                        out.append(' ');
                        lineLength += 1;
                    }
                    out.append(curr.text);
                    lineLength += curr.text.length();
                    atLineStart = false;
                    Block pl = new Block(BlockKind.PLSQL_BLOCK, block.baseIndent + 2);
                    pl.parentBaseIndent = block.baseIndent;
                    stack.push(pl);
                    pendingNewlineIndent = pl.baseIndent;
                    continue;
                }
            }

            // Track CREATE TABLE header for DDL column formatting
            if ((block.kind == BlockKind.ROOT || block.kind == BlockKind.PLSQL_BLOCK) && curr.kind == Kind.WORD) {
                if (curr.lower.equals("create") && (prev == null || prev.text.equals(";"))) {
                    block.sawCreate = true;
                } else if (block.sawCreate && curr.lower.equals("table")) {
                    block.isCreateTableHeader = true;
                } else if (block.isCreateTableHeader && (curr.lower.equals("as") || curr.lower.equals("select"))) {
                    block.isCreateTableHeader = false;
                    block.sawCreate = false;
                }
            }

            // Top-level SQL clause formatting (ROOT, SUBQUERY, PLSQL_BLOCK)
            if ((block.kind == BlockKind.ROOT || block.kind == BlockKind.SUBQUERY || block.kind == BlockKind.PLSQL_BLOCK)
                    && curr.kind == Kind.WORD) {
                int breakIndent = computeClauseBreakIndent(tokens, i, prev, next, block, atLineStart);
                if (breakIndent >= 0) {
                    out.append('\n').append(spaces(breakIndent));
                    lineLength = breakIndent;
                    atLineStart = true;
                    suppressNextSpace = true;
                }
                updateClauseState(tokens, i, prev, next, block);
            }

            // Emit space if needed on the same line
            if (prev != null && !atLineStart && !suppressNextSpace) {
                if (needsSpaceBetween(prev, curr, mysql)) {
                    out.append(' ');
                    lineLength += 1;
                }
            }
            if (atLineStart && out.length() == 0) {
                // First token in file
            }
            out.append(curr.text);
            lineLength += curr.text.length();
            atLineStart = false;
            suppressNextSpace = false;
        }

        // Trim any accidental trailing spaces before newlines or end
        return out.toString();
    }

    private static void emitBreakIfNeeded(StringBuilder out, boolean atLineStart, int indent) {
        if (!atLineStart) {
            out.append('\n').append(spaces(indent));
        }
    }

    private static boolean isPlsqlDedent(String lower) {
        return lower.equals("exception") || lower.equals("elsif") || lower.equals("else");
    }

    private static boolean isPlsqlBeginStart(Token prev, Block block) {
        if (prev == null) return true;
        if (prev.text.equals(";")) return true;
        if (block.kind == BlockKind.PLSQL_BLOCK && block.clause == Clause.DECLARE) return true;
        if (prev.kind == Kind.WORD && (prev.lower.equals("as") || prev.lower.equals("is")
                || prev.lower.equals("then") || prev.lower.equals("else") || prev.lower.equals("loop"))) {
            return true;
        }
        return false;
    }

    private static int computeClauseBreakIndent(List<Token> tokens, int i, Token prev, Token next,
                                                Block block, boolean atLineStart) {
        if (prev == null || atLineStart) return -1;
        // Never break after '.' (e.g., t.from, t.select, t.order)
        if (prev.text.equals(".")) return -1;

        Token curr = tokens.get(i);
        String word = curr.lower;

        // BETWEEN ... AND: keep AND inline
        if (word.equals("and") && block.betweenPending) {
            return -1;
        }

        // AND / OR inside WHERE, HAVING, ON
        if ((word.equals("and") || word.equals("or"))
                && (block.clause == Clause.WHERE || block.clause == Clause.HAVING || block.clause == Clause.ON)) {
            return block.baseIndent + 2;
        }

        // JOIN and compound JOIN modifiers (LEFT [OUTER] JOIN, RIGHT [OUTER] JOIN, etc.)
        // Only break before the FIRST keyword of the join phrase, never before LEFT(...) function calls
        if (JOIN_MODIFIERS.contains(word) && isJoinPhraseStart(tokens, i)) {
            return block.baseIndent;
        }
        if (word.equals("straight_join")) {
            return block.baseIndent;
        }
        if (word.equals("join")) {
            if (prev.kind == Kind.WORD && (JOIN_MODIFIERS.contains(prev.lower) || prev.lower.equals("outer"))) {
                return -1;
            }
            return block.baseIndent;
        }

        // ON in JOIN or MERGE USING
        if (word.equals("on") && (block.clause == Clause.JOIN || block.clause == Clause.MERGE_USING)) {
            return block.baseIndent + 2;
        }

        // USING in MERGE or JOIN
        if (word.equals("using") && (block.clause == Clause.MERGE || block.clause == Clause.JOIN)) {
            return block.clause == Clause.MERGE ? block.baseIndent : block.baseIndent + 2;
        }

        // FROM: do not break after DELETE (keep "DELETE FROM t"), nor after DISTINCT ("IS DISTINCT FROM")
        if (word.equals("from")) {
            if (prev.kind == Kind.WORD && (prev.lower.equals("delete") || prev.lower.equals("distinct"))) {
                return -1;
            }
            return block.baseIndent;
        }

        // SELECT after CTE ')' or INSERT INTO ... (...)
        if (word.equals("select")) {
            if (prev.text.equals(")") || (prev.kind == Kind.WORD && SET_OPERATORS.contains(prev.lower))
                    || (prev.kind == Kind.WORD && prev.lower.equals("all") && i >= 2
                    && tokens.get(i - 2).kind == Kind.WORD && SET_OPERATORS.contains(tokens.get(i - 2).lower))) {
                return block.baseIndent;
            }
            if (block.clause == Clause.INSERT) {
                return block.baseIndent;
            }
            return -1;
        }

        // DML after CTE ')'
        if ((word.equals("insert") || word.equals("update") || word.equals("delete") || word.equals("merge"))
                && prev.text.equals(")")) {
            return block.baseIndent;
        }

        // WHERE, HAVING, GROUP BY, ORDER BY
        if (word.equals("where") || word.equals("having")) {
            return block.baseIndent;
        }
        if ((word.equals("group") || word.equals("order")) && next != null && next.kind == Kind.WORD && next.lower.equals("by")) {
            return block.baseIndent;
        }

        // SET in UPDATE or MERGE
        if (word.equals("set")) {
            if (prev.kind == Kind.WORD && (prev.lower.equals("character") || prev.lower.equals("char"))) {
                return -1;
            }
            if (block.clause == Clause.MERGE_WHEN) {
                return -1; // keep "WHEN MATCHED THEN UPDATE SET" or break? Breaking before UPDATE is handled below
            }
            return block.baseIndent;
        }

        // VALUES in INSERT / MERGE
        if (word.equals("values")) {
            return block.baseIndent;
        }

        // INTO in MERGE? Keep "MERGE INTO t" on one line; keep "INSERT INTO t" on one line
        // RETURNING
        if (word.equals("returning")) {
            return block.baseIndent;
        }

        // Set operators: UNION [ALL], INTERSECT [ALL], MINUS, EXCEPT [ALL]
        if (SET_OPERATORS.contains(word)) {
            return block.baseIndent;
        }

        // START WITH, CONNECT BY
        if (word.equals("start") && next != null && next.kind == Kind.WORD && next.lower.equals("with")) {
            return block.baseIndent;
        }
        if (word.equals("connect") && next != null && next.kind == Kind.WORD && next.lower.equals("by")) {
            return block.baseIndent;
        }

        // FOR UPDATE / FOR SHARE
        if (word.equals("for") && next != null && next.kind == Kind.WORD
                && (next.lower.equals("update") || next.lower.equals("share"))) {
            return block.baseIndent;
        }

        // FETCH FIRST / FETCH NEXT
        if (word.equals("fetch") && next != null && next.kind == Kind.WORD
                && (next.lower.equals("first") || next.lower.equals("next"))) {
            return block.baseIndent;
        }

        // LIMIT / OFFSET
        if (word.equals("limit")) {
            return block.baseIndent;
        }
        if (word.equals("offset") && block.clause != Clause.LIMIT) {
            return block.baseIndent;
        }

        // MERGE WHEN [NOT] MATCHED
        if (word.equals("when") && (block.clause == Clause.MERGE || block.clause == Clause.MERGE_USING
                || block.clause == Clause.ON || block.clause == Clause.MERGE_WHEN || block.clause == Clause.SET)) {
            if (next != null && next.kind == Kind.WORD && (next.lower.equals("matched") || next.lower.equals("not"))) {
                return block.baseIndent;
            }
        }

        return -1;
    }

    private static void updateClauseState(List<Token> tokens, int i, Token prev, Token next, Block block) {
        Token curr = tokens.get(i);
        String word = curr.lower;

        if (prev != null && prev.text.equals(".")) return;

        if (word.equals("between")) {
            block.betweenPending = true;
            return;
        }
        if (word.equals("and") && block.betweenPending) {
            block.betweenPending = false;
            return;
        }

        if (word.equals("with")) {
            if (prev == null || prev.text.equals(";") || prev.text.equals("(")) {
                block.clause = Clause.WITH;
            }
        } else if (word.equals("select")) {
            block.clause = Clause.SELECT;
        } else if (word.equals("insert")) {
            block.clause = Clause.INSERT;
        } else if (word.equals("merge")) {
            block.clause = Clause.MERGE;
        } else if (word.equals("using") && block.clause == Clause.MERGE) {
            block.clause = Clause.MERGE_USING;
        } else if (word.equals("when") && (block.clause == Clause.MERGE || block.clause == Clause.MERGE_USING
                || block.clause == Clause.ON || block.clause == Clause.MERGE_WHEN || block.clause == Clause.SET)
                && next != null && next.kind == Kind.WORD && (next.lower.equals("matched") || next.lower.equals("not"))) {
            block.clause = Clause.MERGE_WHEN;
        } else if (word.equals("from")) {
            if (prev == null || !(prev.kind == Kind.WORD && (prev.lower.equals("delete") || prev.lower.equals("distinct")))) {
                block.clause = Clause.FROM;
            }
        } else if (word.equals("join") || word.equals("straight_join")
                || (JOIN_MODIFIERS.contains(word) && isJoinPhraseStart(tokens, i))) {
            block.clause = Clause.JOIN;
        } else if (word.equals("on") && (block.clause == Clause.JOIN || block.clause == Clause.MERGE_USING)) {
            block.clause = Clause.ON;
        } else if (word.equals("where")) {
            block.clause = Clause.WHERE;
        } else if (word.equals("group") && next != null && next.kind == Kind.WORD && next.lower.equals("by")) {
            block.clause = Clause.GROUP_BY;
        } else if (word.equals("having")) {
            block.clause = Clause.HAVING;
        } else if (word.equals("order") && next != null && next.kind == Kind.WORD && next.lower.equals("by")) {
            block.clause = Clause.ORDER_BY;
        } else if (word.equals("set")) {
            if (prev == null || !(prev.kind == Kind.WORD && (prev.lower.equals("character") || prev.lower.equals("char")))) {
                block.clause = Clause.SET;
            }
        } else if (word.equals("values")) {
            block.clause = Clause.VALUES;
        } else if (word.equals("limit")) {
            block.clause = Clause.LIMIT;
        } else if (SET_OPERATORS.contains(word)) {
            block.clause = Clause.OTHER;
        } else if (word.equals("returning") || word.equals("for") && next != null && next.kind == Kind.WORD
                && (next.lower.equals("update") || next.lower.equals("share"))) {
            block.clause = Clause.OTHER;
        }
    }

    private static boolean isJoinPhraseStart(List<Token> tokens, int i) {
        int idx = i;
        Token first = tokens.get(idx);
        if (!JOIN_MODIFIERS.contains(first.lower)) return false;

        // Function call like LEFT(col, 3) or RIGHT(col, 3) is never a JOIN
        if (idx + 1 < tokens.size() && tokens.get(idx + 1).text.equals("(")) return false;

        // Look ahead up to 3 words (e.g. NATURAL LEFT OUTER JOIN)
        int limit = Math.min(tokens.size(), idx + 5);
        for (int j = idx + 1; j < limit; j++) {
            Token t = tokens.get(j);
            if (t.kind == Kind.COMMENT || t.kind == Kind.LINE_COMMENT) continue;
            if (t.kind != Kind.WORD) return false;
            if (t.lower.equals("join")) return true;
            if (JOIN_MODIFIERS.contains(t.lower) || t.lower.equals("outer")) continue;
            return false;
        }
        return false;
    }

    private static boolean isShortInlineCase(List<Token> tokens, int caseIndex) {
        int depthParens = 0;
        int depthCase = 1;
        int whenCount = 0;
        int length = 4; // "case"
        for (int j = caseIndex + 1; j < tokens.size(); j++) {
            Token t = tokens.get(j);
            if (t.kind == Kind.COMMENT || t.kind == Kind.LINE_COMMENT) return false;
            length += t.text.length() + 1;
            if (length > INLINE_CASE_MAX_LENGTH) return false;
            if (t.text.equals("(")) depthParens++;
            else if (t.text.equals(")")) {
                if (depthParens == 0) return false;
                depthParens--;
            } else if (depthParens == 0 && t.kind == Kind.WORD) {
                if (t.lower.equals("case")) return false; // nested case -> block
                if (t.lower.equals("when") && depthCase == 1) {
                    whenCount++;
                    if (whenCount > 1) return false;
                } else if (t.lower.equals("end")) {
                    depthCase--;
                    if (depthCase == 0) return true;
                }
            }
        }
        return false;
    }

    private static Token nextNonComment(List<Token> tokens, int start) {
        for (int i = start; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (t.kind != Kind.COMMENT && t.kind != Kind.LINE_COMMENT) return t;
        }
        return null;
    }

    private static boolean needsSpaceBeforeOpenParen(Token prev, Token curr, List<Token> tokens, int currIndex) {
        if (prev.text.equals("(") || prev.text.equals(".") || prev.text.equals(":")) return false;
        if (prev.kind == Kind.SYMBOL && BINARY_OPERATORS.contains(prev.text)) return true;
        if (prev.text.equals(",")) return true;
        if (prev.kind == Kind.WORD) {
            return KEYWORDS_WITH_SPACE_BEFORE_PAREN.contains(prev.lower);
        }
        return false;
    }

    private static boolean needsSpaceBetween(Token prev, Token curr, boolean mysql) {
        // Always separate if concatenation would alter lexical tokenization
        if (needsSeparationToPreserveTokens(prev, curr, mysql)) return true;

        // Preserve adjacent MySQL '#' comment without inserting a space
        if (mysql && curr.kind == Kind.LINE_COMMENT && curr.text.startsWith("#") && !curr.hadSpaceBefore) {
            return false;
        }

        String p = prev.text;
        String c = curr.text;

        if (p.equals("(") || p.equals(".") || c.equals(".") || c.equals(",") || c.equals(";")) {
            return false;
        }
        if (p.equals(")") && c.equals(")")) return false;

        // Compact Oracle (+) outer join operator
        if (p.equals("(") && c.equals("+")) return false;
        if (p.equals("+") && c.equals(")")) return false;

        // Bind variables / host variables / dblinks when originally attached
        if (!curr.hadSpaceBefore) {
            if (p.equals(":") || p.equals("&") || p.equals("@") || p.equals("@@") || c.equals("@")) {
                return false;
            }
            if ((p.equals("-") || p.equals("+")) && isUnarySignContext(prev)) {
                return false;
            }
        }

        // Wildcard t.* or COUNT(*)
        if (p.equals(".") && c.equals("*")) return false;
        if (p.equals("(") && c.equals("*")) return false;
        if (p.equals("*") && c.equals(")")) return false;

        // Binary / comparison operators get spaces around them
        if (BINARY_OPERATORS.contains(p) || BINARY_OPERATORS.contains(c)) {
            // Unary minus/plus after '(' or ',' or operator
            if ((c.equals("-") || c.equals("+")) && !curr.hadSpaceBefore) {
                return true;
            }
            return true;
        }

        return true;
    }

    private static boolean isUnarySignContext(Token prev) {
        return false;
    }

    private static boolean needsSeparationToPreserveTokens(Token prev, Token curr, boolean mysql) {
        if (prev.kind == Kind.WORD && curr.kind == Kind.WORD) return true;
        if (prev.kind == Kind.WORD && curr.kind == Kind.QUOTED) {
            if (prev.lower.equals("q") || prev.lower.equals("n") || prev.lower.equals("nq")) {
                return true;
            }
        }
        if (prev.kind == Kind.SYMBOL && curr.kind == Kind.SYMBOL) {
            String pair = prev.text + curr.text;
            if (pair.startsWith("/*") || pair.startsWith("--") || COMPOUND_SYMBOLS.contains(pair)) {
                return true;
            }
            // Check 2-char prefix of any 3-char compound symbol
            if (pair.equals("->")) return true;
        }
        if (mysql && prev.kind == Kind.SYMBOL && curr.kind == Kind.LINE_COMMENT
                && prev.text.equals("-") && curr.text.startsWith("--")) {
            return true;
        }
        return false;
    }

    private static String spaces(int count) {
        int clamped = Math.max(0, Math.min(count, MAX_INDENT));
        if (clamped == 0) return "";
        char[] chars = new char[clamped];
        Arrays.fill(chars, ' ');
        return new String(chars);
    }

    private static void requireSameFragments(List<Token> expected, List<Token> actual) {
        if (expected.size() != actual.size()) throw unsafeFormat();
        for (int index = 0; index < expected.size(); index++) {
            if (expected.get(index).kind != actual.get(index).kind
                    || !expected.get(index).text.equals(actual.get(index).text)) throw unsafeFormat();
        }
    }

    private static List<Token> tokenize(String sql, SqlCommentSupport.Dialect dialect, boolean backslashEscapes) {
        boolean mysql = dialect == SqlCommentSupport.Dialect.MYSQL;
        boolean oracle = dialect == SqlCommentSupport.Dialect.ORACLE;
        boolean sqlite = dialect == SqlCommentSupport.Dialect.SQLITE;
        List<Token> tokens = new ArrayList<Token>();
        int prevEnd = 0;
        for (int index = 0; index < sql.length();) {
            if (Character.isWhitespace(sql.charAt(index))) { index++; continue; }
            int start = index;
            boolean hadSpaceBefore = start == 0 || start > prevEnd;
            boolean hadNewlineBefore = false;
            for (int k = prevEnd; k < start; k++) {
                char ws = sql.charAt(k);
                if (ws == '\n' || ws == '\r') {
                    hadNewlineBefore = true;
                    break;
                }
            }
            char current = sql.charAt(index);
            Kind kind = Kind.SYMBOL;
            if (sql.startsWith("/*", index)) {
                int close = sql.indexOf("*/", index + 2);
                if (close < 0) throw unsafeFormat();
                index = close + 2;
                kind = Kind.COMMENT;
            } else if (lineComment(sql, index, mysql)) {
                index += current == '#' ? 1 : 2;
                while (index < sql.length() && sql.charAt(index) != '\n' && sql.charAt(index) != '\r') index++;
                kind = Kind.LINE_COMMENT;
            } else if (oracle && oracleQuotePrefix(sql, index) > 0) {
                int prefix = oracleQuotePrefix(sql, index);
                char opening = sql.charAt(index + prefix);
                char closing = opening == '[' ? ']' : opening == '{' ? '}' : opening == '(' ? ')'
                        : opening == '<' ? '>' : opening;
                index += prefix + 1;
                while (index + 1 < sql.length() && !(sql.charAt(index) == closing && sql.charAt(index + 1) == '\'')) index++;
                if (index + 1 >= sql.length()) throw unsafeFormat();
                index += 2;
                kind = Kind.QUOTED;
            } else if (sqlite && current == '[') {
                int close = sql.indexOf(']', index + 1);
                if (close < 0) throw unsafeFormat();
                index = close + 1;
                kind = Kind.QUOTED;
            } else if (current == '\'' || current == '"' || (mysql || sqlite) && current == '`') {
                index = quotedEnd(sql, index, current, backslashEscapes);
                kind = Kind.QUOTED;
            } else if (wordCharacter(current, oracle)) {
                index++;
                while (index < sql.length() && wordCharacter(sql.charAt(index), oracle)) index++;
                kind = Kind.WORD;
            } else if (sql.startsWith("->>", index)) {
                index += 3;
            } else if (index + 1 < sql.length() && COMPOUND_SYMBOLS.contains(sql.substring(index, index + 2))) {
                index += 2;
            } else {
                index++;
            }
            tokens.add(new Token(kind, start, index, sql.substring(start, index), hadSpaceBefore, hadNewlineBefore));
            prevEnd = index;
        }
        return tokens;
    }

    private static boolean lineComment(String sql, int index, boolean mysql) {
        if (mysql && sql.charAt(index) == '#') return true;
        if (!sql.startsWith("--", index)) return false;
        return !mysql || index + 2 == sql.length() || Character.isWhitespace(sql.charAt(index + 2))
                || Character.isISOControl(sql.charAt(index + 2));
    }

    private static int oracleQuotePrefix(String sql, int index) {
        int q = index;
        if ((sql.charAt(index) == 'n' || sql.charAt(index) == 'N') && index + 1 < sql.length()) q++;
        if ((sql.charAt(q) == 'q' || sql.charAt(q) == 'Q') && q + 2 < sql.length()
                && sql.charAt(q + 1) == '\'') return q - index + 2;
        return 0;
    }

    private static int quotedEnd(String sql, int start, char quote, boolean backslashEscapes) {
        for (int index = start + 1; index < sql.length(); index++) {
            char current = sql.charAt(index);
            if (backslashEscapes && current == '\\' && index + 1 < sql.length()) { index++; continue; }
            if (current != quote) continue;
            if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) { index++; continue; }
            return index + 1;
        }
        throw unsafeFormat();
    }

    private static boolean wordCharacter(char value, boolean oracle) {
        return Character.isLetterOrDigit(value) || value == '_' || value == '$' || oracle && value == '#';
    }

    private static IllegalArgumentException unsafeFormat() {
        return new IllegalArgumentException("无法安全格式化当前 SQL，请检查字符串、注释或转义方式");
    }

    private enum Kind { WORD, QUOTED, COMMENT, LINE_COMMENT, SYMBOL }

    private enum BlockKind { ROOT, SUBQUERY, CREATE_TABLE_COLS, PARENS, CASE_INLINE, CASE_BLOCK, PLSQL_BLOCK }

    private enum Clause {
        NONE, DECLARE, WITH, SELECT, INSERT, MERGE, MERGE_USING, MERGE_WHEN,
        FROM, JOIN, ON, WHERE, GROUP_BY, HAVING, ORDER_BY, SET, VALUES, LIMIT, OTHER
    }

    private static final class Block {
        final BlockKind kind;
        final int baseIndent;
        int parentBaseIndent;
        Clause clause = Clause.NONE;
        boolean betweenPending;
        boolean sawCreate;
        boolean isCreateTableHeader;
        boolean inIfHeader;

        Block(BlockKind kind, int baseIndent) {
            this.kind = kind;
            this.baseIndent = baseIndent;
            this.parentBaseIndent = baseIndent;
        }

        void resetStatement() {
            clause = Clause.NONE;
            betweenPending = false;
            sawCreate = false;
            isCreateTableHeader = false;
            inIfHeader = false;
        }

        int currentLineIndent() {
            switch (clause) {
                case SELECT: return baseIndent + 7;
                case FROM: return baseIndent + 5;
                case GROUP_BY:
                case ORDER_BY: return baseIndent + 9;
                case SET: return baseIndent + 4;
                case WHERE:
                case HAVING:
                case ON: return baseIndent + 2;
                default: return baseIndent;
            }
        }

        int currentItemIndent(int lineLength) {
            return Math.max(baseIndent, lineLength);
        }
    }

    private static final class Token {
        final Kind kind;
        final int start;
        final int end;
        final String text;
        final String lower;
        final boolean hadSpaceBefore;
        final boolean hadNewlineBefore;

        Token(Kind kind, int start, int end, String text, boolean hadSpaceBefore, boolean hadNewlineBefore) {
            this.kind = kind;
            this.start = start;
            this.end = end;
            this.text = text;
            this.lower = kind == Kind.WORD ? text.toLowerCase(Locale.ROOT) : "";
            this.hadSpaceBefore = hadSpaceBefore;
            this.hadNewlineBefore = hadNewlineBefore;
        }
    }
}
