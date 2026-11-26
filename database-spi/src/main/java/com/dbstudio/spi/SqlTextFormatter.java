package com.dbstudio.spi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Formats SQL by changing whitespace between original lexical fragments only. */
public final class SqlTextFormatter {
    private static final Set<String> CLAUSES = new HashSet<String>(Arrays.asList(
            "from", "where", "group", "having", "order", "union", "intersect", "minus", "except",
            "join", "left", "right", "full", "inner", "cross", "set", "values", "returning",
            "limit", "offset", "fetch", "connect", "start"));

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
        StringBuilder output = new StringBuilder(source.length() + 32);
        int depth = 0;
        Token previous = null;
        for (Token token : tokens) {
            String gap = source.substring(previous == null ? 0 : previous.end, token.start);
            if (previous != null) {
                if (token.text.equals(")")) depth = Math.max(0, depth - 1);
                boolean lineComment = previous.kind == Kind.LINE_COMMENT;
                boolean clause = token.kind == Kind.WORD && CLAUSES.contains(token.text.toLowerCase(Locale.ROOT))
                        && !gap.isEmpty() && previous.kind != Kind.LINE_COMMENT
                        && !previous.text.equals(".");
                boolean nextStatement = previous.text.equals(";") && !gap.isEmpty();
                if (lineComment || clause || nextStatement) {
                    gap = "\n" + indent(depth);
                }
            }
            output.append(gap).append(token.text);
            if (token.text.equals("(")) depth++;
            previous = token;
        }
        output.append(source.substring(previous.end));
        String result = output.toString();
        requireSameFragments(tokens, tokenize(result, dialect, mysql));
        if (mysql && source.indexOf('\\') >= 0) {
            requireSameFragments(tokens, tokenize(result, dialect, false));
        }
        return result;
    }

    private static void requireSameFragments(List<Token> expected, List<Token> actual) {
        if (expected.size() != actual.size()) throw unsafeFormat();
        for (int index = 0; index < expected.size(); index++) {
            if (expected.get(index).kind != actual.get(index).kind
                    || !expected.get(index).text.equals(actual.get(index).text)) throw unsafeFormat();
        }
    }

    private static String indent(int depth) {
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < Math.min(depth, 64); index++) result.append("  ");
        return result.toString();
    }

    private static List<Token> tokenize(String sql, SqlCommentSupport.Dialect dialect, boolean backslashEscapes) {
        boolean mysql = dialect == SqlCommentSupport.Dialect.MYSQL;
        boolean oracle = dialect == SqlCommentSupport.Dialect.ORACLE;
        boolean sqlite = dialect == SqlCommentSupport.Dialect.SQLITE;
        List<Token> tokens = new ArrayList<Token>();
        for (int index = 0; index < sql.length();) {
            if (Character.isWhitespace(sql.charAt(index))) { index++; continue; }
            int start = index;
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
            } else index++;
            tokens.add(new Token(kind, start, index, sql.substring(start, index)));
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

    private static final class Token {
        final Kind kind;
        final int start;
        final int end;
        final String text;
        Token(Kind kind, int start, int end, String text) {
            this.kind = kind; this.start = start; this.end = end; this.text = text;
        }
    }
}
