package com.dbstudio.desktop.query;

import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.StatementType;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Classification for history only; never used to authorize execution. */
public final class HistorySqlSupport {
    private HistorySqlSupport() { }

    public static String categories(List<SqlStatement> statements) {
        Set<String> categories = new LinkedHashSet<String>();
        for (SqlStatement statement : statements) categories.add(category(statement));
        if (categories.isEmpty()) categories.add("OTHER");
        return String.join(",", categories);
    }

    private static String category(SqlStatement statement) {
        List<String> words = topLevelWords(statement.text());
        String keyword = words.isEmpty() ? "" : words.get(0);
        if ("WITH".equals(keyword)) {
            keyword = "";
            for (String word : words.subList(1, words.size())) {
                if ("SELECT".equals(word) || "INSERT".equals(word) || "UPDATE".equals(word)
                        || "DELETE".equals(word) || "MERGE".equals(word) || "REPLACE".equals(word)) {
                    keyword = word;
                    break;
                }
            }
        }
        if ("INSERT".equals(keyword) || "UPDATE".equals(keyword) || "DELETE".equals(keyword)
                || "MERGE".equals(keyword) || "REPLACE".equals(keyword)) return "DATA_CHANGE";
        if ("CREATE".equals(keyword) || "ALTER".equals(keyword) || "DROP".equals(keyword)
                || "TRUNCATE".equals(keyword) || "RENAME".equals(keyword)
                || "GRANT".equals(keyword) || "REVOKE".equals(keyword)) return "STRUCTURE_CHANGE";
        if ("SELECT".equals(keyword) || "SHOW".equals(keyword) || "DESC".equals(keyword)
                || "DESCRIBE".equals(keyword) || "EXPLAIN".equals(keyword)) return "QUERY";
        if ("WITH".equals(words.isEmpty() ? "" : words.get(0))) return "OTHER";
        StatementType type = statement.type();
        if (type == StatementType.QUERY) return "QUERY";
        if (type.modifiesData()) return "DATA_CHANGE";
        return type == StatementType.DDL ? "STRUCTURE_CHANGE" : "OTHER";
    }

    // Ignore comments, quoted text and CTE bodies when locating the outer statement.
    private static List<String> topLevelWords(String sql) {
        List<String> words = new ArrayList<String>();
        int depth = 0;
        for (int i = 0; i < sql.length();) {
            char c = sql.charAt(i);
            if ((c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') || c == '#') {
                while (i < sql.length() && sql.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2); i = end < 0 ? sql.length() : end + 2;
            } else if (c == '\'' || c == '"' || c == '`') {
                char quote = c; i++;
                while (i < sql.length()) {
                    char value = sql.charAt(i++);
                    if (value == '\\' && i < sql.length()) { i++; continue; }
                    if (value == quote) {
                        if (i < sql.length() && sql.charAt(i) == quote) { i++; continue; }
                        break;
                    }
                }
            } else if (c == '(') { depth++; i++; }
            else if (c == ')') { depth = Math.max(0, depth - 1); i++; }
            else if (Character.isLetter(c) || c == '_') {
                int start = i++;
                while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) i++;
                if (depth == 0) words.add(sql.substring(start, i).toUpperCase(java.util.Locale.ROOT));
            } else i++;
        }
        return words;
    }
}
