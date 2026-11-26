package com.dbstudio.spi;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SqlTextFormatterTest {
    @Test void preservesOracleCommentsLiteralsHintsAndCase() {
        String sql = "-- header\nselect /*+ INDEX(t idx) */ q'[it's  -- text]' as Mixed, "
                + "nq'{it's  text}' as N, \"Quoted Name\" from dual t where 1=1; -- after semicolon\n/* final block */";
        String expected = "-- header\nselect /*+ INDEX(t idx) */ q'[it's  -- text]' as Mixed, "
                + "nq'{it's  text}' as N, \"Quoted Name\"\nfrom dual t\nwhere 1=1;\n-- after semicolon\n/* final block */";
        String formatted = SqlTextFormatter.format(sql, false);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, false));
    }

    @Test void preservesMysqlStringsIdentifiersAndLineComments() {
        String sql = "select `Mixed Name`, 'a\\ b', \"two  words\" from t # keep -- text\nwhere id=1;";
        String expected = "select `Mixed Name`, 'a\\ b', \"two  words\"\nfrom t # keep -- text\nwhere id=1;";
        String formatted = SqlTextFormatter.format(sql, true);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, true));
    }

    @Test void keepsMultipleStatementsAndCommentBoundaries() {
        String sql = "select 1 /* one */, 2 /* two */ from dual; -- tail\n/* final */\nselect 2 from dual";
        String formatted = SqlTextFormatter.format(sql, false);
        assertEquals("select 1 /* one */, 2 /* two */\nfrom dual;\n-- tail\n/* final */\nselect 2\nfrom dual", formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, false));
    }

    @Test void doesNotSplitMysqlHashCommentsAdjacentToIdentifiers() {
        String source = "select id# keep from where text\nfrom t";
        assertEquals("select id# keep from where text\nfrom t", SqlTextFormatter.format(source, true));
        String controlComment = "select id --\u0001keep from where text\nfrom t";
        assertEquals(controlComment, SqlTextFormatter.format(controlComment, true));
    }

    @Test void refusesUnclosedStringsAndComments() {
        assertThrows(IllegalArgumentException.class, () -> SqlTextFormatter.format("select 'broken from dual", false));
        assertThrows(IllegalArgumentException.class, () -> SqlTextFormatter.format("select q'[broken' from dual", false));
        assertThrows(IllegalArgumentException.class, () -> SqlTextFormatter.format("select /* broken", true));
        assertThrows(IllegalArgumentException.class, () -> SqlTextFormatter.format("select 'a\\'b' from t", true));
    }

    @Test void formatsSqliteBracketIdentifiersAndBackslashLiteralsSafely() {
        String sql = "select [Mixed Name], `Back Col`, \"Double Col\", 'C:\\temp\\' from [orders] where id=1; --note\n/* end */";
        String expected = "select [Mixed Name], `Back Col`, \"Double Col\", 'C:\\temp\\'\nfrom [orders]\nwhere id=1;\n--note\n/* end */";
        String formatted = SqlTextFormatter.format(sql, SqlCommentSupport.Dialect.SQLITE);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, SqlCommentSupport.Dialect.SQLITE));
        assertThrows(IllegalArgumentException.class, () ->
                SqlTextFormatter.format("select [unclosed from orders", SqlCommentSupport.Dialect.SQLITE));
    }
}
