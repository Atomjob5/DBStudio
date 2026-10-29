package com.dbstudio.desktop.query;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;

class PackedStringRowTest {
    private List<String> wide(String text) {
        return new ArrayList<String>(Collections.nCopies(50, String.join("", Collections.nCopies(32, text))));
    }

    @Test void retainsExactCellsAndJsonWithoutKeepingTheMutableInput() throws Exception {
        for (String text : Arrays.asList("ab", "中文", "\uD83D\uDE80")) {
            List<String> source = wide(text);
            source.set(0, null); source.set(1, ""); source.set(2, null);
            source.set(3, "line\nquote\"\u0000"); source.set(49, "tail");
            List<String> expected = new ArrayList<String>(source);
            List<String> row = PackedStringRow.copyOf(source);
            assertInstanceOf(PackedStringRow.class, row);
            source.set(4, "changed input");
            assertEquals(expected, row);
            assertEquals(new ObjectMapper().writeValueAsString(expected), new ObjectMapper().writeValueAsString(row));
            assertSame(row, PackedStringRow.copyOf(row));
            assertThrows(UnsupportedOperationException.class, () -> row.set(4, "bad"));
            assertThrows(UnsupportedOperationException.class, () -> row.add("bad"));
            assertThrows(IndexOutOfBoundsException.class, () -> row.get(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> row.get(50));
        }
    }

    @Test void keepsSmallSparseAndLargeFieldRowsExactWithoutPackingThem() {
        List<String> sparse = new ArrayList<String>(Collections.nCopies(50, null));
        sparse.set(4, "");
        List<String> small = Arrays.asList("1", "value");
        List<String> large = wide("ab");
        large.set(0, String.join("", Collections.nCopies(5000, "x")));
        for (List<String> source : Arrays.asList(sparse, small, large)) {
            List<String> row = PackedStringRow.copyOf(source);
            assertFalse(row instanceof PackedStringRow);
            assertEquals(source, row);
            assertThrows(UnsupportedOperationException.class, () -> row.set(0, "bad"));
        }
    }
}
