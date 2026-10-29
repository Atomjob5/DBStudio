package com.dbstudio.desktop.query;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.RandomAccess;

/** Immutable cells backed by one compact string, rather than one String object per cell. */
public final class PackedStringRow extends AbstractList<String> implements RandomAccess {
    private final String text;
    private final int[] ends;

    private PackedStringRow(List<String> source, int characters) {
        StringBuilder joined = new StringBuilder(characters);
        ends = new int[source.size()];
        for (int index = 0; index < source.size(); index++) {
            String value = source.get(index);
            if (value == null) ends[index] = ~joined.length();
            else { joined.append(value); ends[index] = joined.length(); }
        }
        text = joined.toString();
    }

    public static List<String> copyOf(List<String> source) {
        if (source instanceof PackedStringRow) return source;
        if (source.isEmpty()) return Collections.emptyList();
        if (source.size() >= 8) {
            long characters = 0;
            long originalBytes = 24L + 4L * source.size();
            boolean allLatin1 = true;
            boolean eligible = true;
            for (String value : source) {
                if (value == null || value.isEmpty()) continue;
                if (value.length() > 4096) { eligible = false; break; }
                boolean latin1 = true;
                for (int i = 0; i < value.length(); i++) {
                    if (value.charAt(i) > 255) { latin1 = false; break; }
                }
                characters += value.length();
                allLatin1 &= latin1;
                originalBytes += 40L + value.length() * (latin1 ? 1L : 2L);
            }
            long packedBytes = 64L + 4L * source.size() + characters * (allLatin1 ? 1L : 2L);
            if (eligible && characters >= 256 && characters <= 1048576 && originalBytes - packedBytes >= 128) {
                return new PackedStringRow(source, (int) characters);
            }
        }
        return Collections.unmodifiableList(new ArrayList<String>(source));
    }

    @Override public int size() { return ends.length; }

    @Override public String get(int index) {
        if (index < 0 || index >= ends.length) throw new IndexOutOfBoundsException("index=" + index);
        int end = ends[index];
        if (end < 0) return null;
        int start = index == 0 ? 0 : ends[index - 1];
        return text.substring(start < 0 ? ~start : start, end);
    }
}
