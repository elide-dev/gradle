package dev.elide.gradle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ElideFormatDiffTest {
    @TempDir Path root;
    private final ElideFormatDiff diff = new ElideFormatDiff();

    private String preview(String old, String updated) throws IOException {
        var source = Files.writeString(root.resolve("original"), old);
        var staged = Files.writeString(root.resolve("formatted"), updated);
        return diff.preview(source, staged, Path.of("src", "a b.ts"));
    }

    @Test void twoHunksKeepThreeContextLinesAndTrackShiftedPositions() throws IOException {
        var unchanged = "0\n1\n2\n3\n4\n5\n6\n7\n8\n9\n";
        assertEquals("""
                --- a/src/a b.ts
                +++ b/src/a b.ts
                @@ -1,4 +1,5 @@
                -first
                +first!
                +insert
                 0
                 1
                 2
                @@ -9,4 +10,4 @@
                 7
                 8
                 9
                -last
                +last!
                """, preview("first\n" + unchanged + "last\n", "first!\ninsert\n" + unchanged + "last!\n"));
    }

    @Test void showsEmptyFilesLineEndingsAndMissingFinalNewline() throws IOException {
        assertTrue(preview("", "hello\n").contains("@@ -0,0 +1 @@\n+hello\n"));
        assertTrue(preview("old\n", "").contains("@@ -1 +0,0 @@\n-old\n"));
        assertTrue(preview("x\r\ny", "x\ny\n")
                .contains("-x\\r\n-y\n\\ No newline at end of file\n+x\n+y\n"));
    }

    @Test void previewsHavePerLinePerFileAndPerTaskLimits() throws IOException {
        var stars = "🌟".repeat(250);
        String shortened = preview(stars + "\n", "ok\n");
        assertTrue(shortened.contains("🌟".repeat(240) + "…"));
        assertFalse(shortened.contains(stars));
        assertTrue(preview("a".repeat(256 * 1024 + 1), "").contains("diff omitted"));
        assertTrue(preview("x\n".repeat(9000), "").contains("diff omitted"));
        String old = "before\n".repeat(2000);
        String updated = "after\n".repeat(2000);
        String first = preview(old, updated);
        assertTrue(first.contains("diff truncated"));
        assertTrue(first.length() < 8300);
        int total = first.length();
        for (int i = 0; i < 10; i++) total += preview(old, updated).length();
        assertTrue(total < 33000);
        assertEquals("", preview("still\n", "different\n"));
    }
}
