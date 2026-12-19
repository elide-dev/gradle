package dev.elide.gradle;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A bounded, display-only unified diff. The caller always compares and applies the complete files. */
final class ElideFormatDiff {
    private static final int CONTEXT = 3;
    private static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_LINES = 8192;
    private static final int MAX_CELLS = 1_000_000;
    private static final int FILE_LIMIT = 8192;
    private static final int TASK_LIMIT = 32768;
    private int remaining = TASK_LIMIT;

    String preview(Path source, Path staged, Path relative) throws IOException {
        if (remaining == 0) return "";
        String name = visible(relative.toString().replace('\\', '/'));
        String diff;
        try {
            diff = render(source, staged, name);
        } catch (CharacterCodingException invalid) {
            diff = name + ": diff omitted (invalid UTF-8)";
        }
        int limit = Math.min(remaining, FILE_LIMIT);
        if (diff.length() > limit) {
            int end = Math.max(0, diff.lastIndexOf('\n', limit - 1));
            diff = diff.substring(0, end) + "\n… diff truncated";
            if (limit == remaining) remaining = 0;
        }
        remaining = Math.max(0, remaining - diff.length() - 1);
        return remaining == 0 ? diff + "\n… task diff limit reached" : diff;
    }

    private static String render(Path source, Path staged, String name) throws IOException {
        if (Files.size(source) > MAX_BYTES || Files.size(staged) > MAX_BYTES)
            return name + ": diff omitted (file exceeds 256 KiB)";
        var before = lines(Files.readString(source));
        var after = lines(Files.readString(staged));
        if (before.length > MAX_LINES || after.length > MAX_LINES)
            return name + ": diff omitted (too many lines)";
        var changes = changes(before, after);
        var out = new StringBuilder("--- a/").append(name).append("\n+++ b/").append(name).append('\n');
        int left = 1;
        int right = 1;
        int cursor = 0;
        while (cursor < changes.size() && out.length() <= FILE_LIMIT) {
            int first = cursor;
            while (first < changes.size() && changes.get(first).kind == ' ') first++;
            if (first == changes.size()) break;
            int start = Math.max(cursor, first - CONTEXT);
            left += start - cursor;
            right += start - cursor;
            int last = first;
            // Merge hunks whose context overlaps or touches.
            for (int i = first + 1; i < changes.size() && i <= last + 2 * CONTEXT + 1; i++)
                if (changes.get(i).kind != ' ') last = i;
            cursor = Math.min(changes.size(), last + CONTEXT + 1);
            int oldCount = 0;
            int newCount = 0;
            for (int i = start; i < cursor; i++) {
                if (changes.get(i).kind != '+') oldCount++;
                if (changes.get(i).kind != '-') newCount++;
            }
            out.append("@@ -").append(range(left, oldCount)).append(" +")
                    .append(range(right, newCount)).append(" @@\n");
            for (int i = start; i < cursor && out.length() <= FILE_LIMIT; i++) {
                var line = changes.get(i);
                boolean newline = line.text.endsWith("\n");
                String text = newline ? line.text.substring(0, line.text.length() - 1) : line.text;
                out.append(line.kind).append(visible(text)).append('\n');
                if (!newline) out.append("\\ No newline at end of file\n");
            }
            left += oldCount;
            right += newCount;
        }
        return out.toString();
    }

    private static String visible(String text) {
        if (text.codePointCount(0, text.length()) > 240)
            text = text.substring(0, text.offsetByCodePoints(0, 240)) + "…";
        return text.replace("\r", "\\r").replace("\n", "\\n").replace("\033", "\\u001b");
    }

    private static String range(int start, int count) {
        if (count == 0) return (start - 1) + ",0";
        return count == 1 ? Integer.toString(start) : start + "," + count;
    }

    private static String[] lines(String text) {
        if (text.isEmpty()) return new String[0];
        var lines = text.split("(?<=\\n)", MAX_LINES + 2);
        return lines[lines.length - 1].isEmpty() ? java.util.Arrays.copyOf(lines, lines.length - 1) : lines;
    }

    private record Line(char kind, String text) {}

    private static List<Line> changes(String[] old, String[] updated) {
        var lines = new ArrayList<Line>();
        int first = 0;
        while (first < old.length && first < updated.length && old[first].equals(updated[first]))
            lines.add(new Line(' ', old[first++]));
        int end = old.length;
        int otherEnd = updated.length;
        while (end > first && otherEnd > first && old[end - 1].equals(updated[otherEnd - 1])) {
            end--;
            otherEnd--;
        }
        // Compute the longest common subsequence only inside the changed span. For large rewrites,
        // show that span as a single replacement rather than allocating a quadratic table.
        int rows = end - first;
        int cols = otherEnd - first;
        if ((rows + 1) * (cols + 1) <= MAX_CELLS) {
            var lengths = new int[rows + 1][cols + 1];
            for (int i = rows - 1; i >= 0; i--)
                for (int j = cols - 1; j >= 0; j--)
                    lengths[i][j] = old[first + i].equals(updated[first + j])
                            ? lengths[i + 1][j + 1] + 1 : Math.max(lengths[i + 1][j], lengths[i][j + 1]);
            int i = 0;
            int j = 0;
            while (i < rows || j < cols) {
                if (i < rows && j < cols && old[first + i].equals(updated[first + j])) {
                    lines.add(new Line(' ', old[first + i++]));
                    j++;
                } else if (j == cols || i < rows && lengths[i + 1][j] >= lengths[i][j + 1]) {
                    lines.add(new Line('-', old[first + i++]));
                } else {
                    lines.add(new Line('+', updated[first + j++]));
                }
            }
        } else {
            for (int i = first; i < end; i++) lines.add(new Line('-', old[i]));
            for (int j = first; j < otherEnd; j++) lines.add(new Line('+', updated[j]));
        }
        for (int i = end; i < old.length; i++) lines.add(new Line(' ', old[i]));
        return lines;
    }
}
