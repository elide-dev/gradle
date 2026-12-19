package dev.elide.gradle;

import com.google.gson.JsonPrimitive;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ElideReportManifestTest {
    @TempDir Path root;

    private Path index(String json) throws IOException {
        return Files.writeString(root.resolve("reports.json"), json);
    }

    private static String manifest(String entries) {
        return """
                {"schemaVersion":1,"outcome":"failed","complete":true,"reports":[%s]}
                """.formatted(entries);
    }

    private static String entry(String path) {
        return """
                {"kind":"test","format":"html","path":%s}
                """.formatted(new JsonPrimitive(path));
    }

    private void rejected() {
        var failure = assertThrows(GradleException.class, () -> ElideReportManifest.read(root));
        assertTrue(failure.getMessage().contains("reports.json"));
        assertFalse(failure.getMessage().contains("PRIVATE"));
        assertNull(failure.getCause());
    }

    @Test void missingIndexIsOptionalEvenBeforeCreatingTheReportRoot() throws IOException {
        assertTrue(ElideReportManifest.read(root.resolve("absent")).isEmpty());
        Files.writeString(root.resolve("index.html"), "fixed output");
        assertTrue(ElideReportManifest.read(root).isEmpty());
    }

    @Test void completedFailureRetainsAllReportsAndRelocates() throws IOException {
        Files.createDirectories(root.resolve("tests"));
        Files.createDirectories(root.resolve("coverage"));
        Files.createFile(root.resolve("tests/index.html"));
        Files.createFile(root.resolve("tests/results.xml"));
        Files.createFile(root.resolve("coverage/é tests.info"));
        index("""
                {"schemaVersion":1,"outcome":"failed","complete":true,"future":{"value":42},"reports":[
                  {"kind":"test","format":"html","path":"tests/index.html","other":null},
                  {"kind":"test","format":"junit","path":"tests/results.xml"},
                  {"kind":"coverage","format":"lcov","path":"coverage/é tests.info"}]}
                """);
        var actual = ElideReportManifest.read(root).orElseThrow();
        assertEquals("failed", actual.outcome());
        assertTrue(actual.complete());
        assertEquals(List.of(
                new ElideReportManifest.Entry("test", "html", "tests/index.html"),
                new ElideReportManifest.Entry("test", "junit", "tests/results.xml"),
                new ElideReportManifest.Entry("coverage", "lcov", "coverage/é tests.info")), actual.reports());
        assertThrows(UnsupportedOperationException.class, () -> actual.reports().clear());
        var relocated = root.resolve("relocated");
        Files.createDirectory(relocated);
        for (String name : List.of("tests", "coverage", "reports.json"))
            Files.move(root.resolve(name), relocated.resolve(name));
        assertEquals(actual, ElideReportManifest.read(relocated).orElseThrow());
    }

    @Test void acceptsPartialRunWithUnknownOutcomeAndEmptyList() throws IOException {
        index("""
                {"reports":[],"complete":false,"outcome":"future-outcome","schemaVersion":1}
                """);
        assertEquals(new ElideReportManifest("future-outcome", false, List.of()),
                ElideReportManifest.read(root).orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "[]", "null", "{}", "{\"PRIVATE\":", "{\"schemaVersion\":1,\"reports\":[]}",
            "{\"schemaVersion\":1,\"complete\":true,\"outcome\":\"PRIVATE\"}",
            "{\"schemaVersion\":1,\"outcome\":\"ok\",\"reports\":[]}",
            "{\"schemaVersion\":1,\"complete\":true,\"reports\":[]}",
            "{\"outcome\":\"ok\",\"complete\":true,\"reports\":[]}"})
    void rejectsMalformedOrIncompleteIndex(String text) throws IOException {
        index(text);
        rejected();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"schemaVersion\":2", "\"schemaVersion\":1.1", "\"schemaVersion\":\"1\"",
            "\"schemaVersion\":null", "\"outcome\":12", "\"outcome\":\" \"",
            "\"complete\":\"true\"", "\"complete\":TRUE", "\"complete\":1", "\"reports\":{}",
            "\"reports\":null", "\"PRIVATE\":0,\"PRIVATE\":1"})
    void rejectsTypeCoercionUnsupportedVersionsAndRepeatedFields(String field) throws IOException {
        var original = manifest("");
        String name = field.substring(0, field.indexOf(':'));
        if (name.contains("PRIVATE")) index(original.replace("{", "{" + field + ","));
        else index(original.replaceFirst(name + ":[^,}]*", field));
        rejected();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "null", "{}", "false", "{\"kind\":\"test\",\"format\":\"html\"}",
            "{\"format\":\"html\",\"path\":\"ok\"}", "{\"kind\":\"test\",\"path\":\"ok\"}",
            "{\"kind\":42,\"format\":\"html\",\"path\":\"ok\"}",
            "{\"kind\":\"test\",\"format\":\"\",\"path\":\"ok\"}",
            "{\"kind\":\"test\",\"format\":\"html\",\"path\":\"PRIVATE\",\"path\":\"ok\"}"})
    void rejectsInvalidReportEntries(String report) throws IOException {
        Files.createFile(root.resolve("ok"));
        index(manifest(report));
        rejected();
    }

    @Test void rejectsMalformedUtf8TrailingDataAndDirectories() throws IOException {
        Files.write(index(""), new byte[]{(byte) 0xC3, 0x28});
        rejected();
        index(manifest("") + "{}");
        rejected();
        Files.delete(root.resolve("reports.json"));
        Files.createDirectory(root.resolve("reports.json"));
        rejected();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "reports.json", "missing-PRIVATE", "dir", "dir/../ok", "./ok",
            "dir//ok", "dir/./ok", "dir/ok/", "../PRIVATE", "C:/PRIVATE", "C:PRIVATE", "dir\\ok",
            "\\\\server\\PRIVATE", "file:///PRIVATE", "/PRIVATE", "PRIVATE\u0000"})
    void rejectsUnsafeMissingOrNonFilePaths(String path) throws IOException {
        Files.createFile(root.resolve("ok"));
        Files.createFile(Files.createDirectory(root.resolve("dir")).resolve("ok"));
        index(manifest(entry(path)));
        rejected();
    }

    @Test void rejectsAbsolutePathsEvenInsideRootAndDuplicatePaths() throws IOException {
        Path file = Files.createFile(root.resolve("PRIVATE"));
        index(manifest(entry(file.toString())));
        rejected();
        index(manifest(entry("PRIVATE") + "," + entry("PRIVATE")));
        rejected();
    }

    @Test void rejectsSymlinksAtEveryLevelIncludingDanglingIndex() throws IOException {
        var actual = Files.createDirectory(root.resolve("actual"));
        var file = Files.createFile(actual.resolve("PRIVATE"));
        try {
            Files.createSymbolicLink(root.resolve("link"), actual);
        } catch (UnsupportedOperationException | IOException unsupported) {
            assumeTrue(false, "Symbolic links are unavailable on this host");
        }
        index(manifest(entry("link/PRIVATE")));
        rejected();
        Files.createSymbolicLink(root.resolve("alias"), file);
        index(manifest(entry("alias")));
        rejected();
        Files.move(index(manifest("")), actual.resolve("reports.json"));
        assertThrows(GradleException.class, () -> ElideReportManifest.read(root.resolve("link")));
        Files.createSymbolicLink(root.resolve("reports.json"), actual.resolve("reports.json"));
        rejected();
        Files.delete(actual.resolve("reports.json"));
        rejected();
    }
}
