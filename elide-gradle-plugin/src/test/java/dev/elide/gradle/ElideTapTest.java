package dev.elide.gradle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class ElideTapTest {
    private ElideTap parse(String text) throws IOException {
        ElideTap tap = new ElideTap(value -> value.replace("PASSWORD", "[redacted]"));
        tap.parse(new StringReader(text));
        return tap;
    }

    @Test
    void plainTapSupportsPlansFailuresOutputEscapesAndDirectives(@TempDir Path dir) throws Exception {
        ElideTap tap = parse("""
                TAP version 13
                1..5
                # start 1: one
                # out 1: PASSWORD
                ok 1 - one
                # elide-test: {"version":5}
                not ok 2 - bad & broken
                  ---
                  message: "expected <2>"
                  detail: |
                    at line 42
                  ...
                ok 3 - skip # SKIP no network
                not ok 4 - todo # TODO later
                ok 5 - literal \\# TODO
                """);
        assertEquals(1, tap.failures());
        assertEquals("[redacted]\n", tap.results().get(0).output());
        assertEquals(ElideTap.Status.SKIPPED, tap.results().get(2).status());
        assertEquals(ElideTap.Status.SKIPPED, tap.results().get(3).status());
        assertEquals("literal # TODO", tap.results().get(4).name());
        Path xml = dir.resolve("TEST-suite.xml");
        ElideTestXml.write(xml, "suite", tap);
        var doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.toFile());
        assertEquals("2", doc.getDocumentElement().getAttribute("skipped"));
        assertTrue(doc.getElementsByTagName("failure").item(0).getTextContent().contains("at line 42"));
    }

    @Test
    void noTestsIsExplicit() throws Exception {
        assertTrue(parse("1..0 # SKIP\n").results().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ok 1\n", "1..2\nok 1", "ok 1\n1..1\n1..1", "ok 2\n1..1",
            "Bail out! stopped\n1..0", "ok 1\n1..1\nok 2", "# elide-test: bad\n1..0",
            "ok 1\n  ---\n  message: crash\n1..1"})
    void malformedOrTruncatedStreamsAreFailures(String text) throws Exception {
        var tap = parse(text);
        assertFalse(tap.error().isBlank());
        assertTrue(tap.failures() > 0);
    }

    @Test
    void validatesCoverageAgainstEvaluatedSourceAndThresholds(@TempDir Path dir) throws Exception {
        var report = dir.resolve("coverage.json");
        String text = "let x = '🌍';\nlet y = 0;\n";
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_16BE)));
        String body = """
                {"version":1,"complete":true,"files":[{"path":"subject.js",
                "sourceDigest":{"algorithm":"sha256-utf16be","value":"%s"},
                "lines":[{"line":1,"covered":true},{"line":2,"covered":false}]}]}
                """.formatted(digest);
        Files.writeString(dir.resolve("subject.js"), text);
        Files.writeString(report, body);
        assertEquals("", ElideCoverage.render(dir, report, .5));
        assertTrue(Files.readString(dir.resolve("index.html")).contains("unknown"));
        assertTrue(Files.readString(dir.resolve("lcov.info")).contains("DA:1,1\nDA:2,0"));
        assertTrue(ElideCoverage.render(dir, report, .51).contains("below"));
        Files.writeString(dir.resolve("subject.js"), "changed");
        assertTrue(ElideCoverage.render(dir, report, 0.0).contains("stale"));
        assertTrue(Files.readString(dir.resolve("index.html")).contains("mismatch"));
        Files.writeString(report, "{\"version\":1,\"complete\":false,\"files\":[]}");
        assertTrue(ElideCoverage.render(dir, report, null).contains("Incomplete"));
        Files.writeString(report, "null");
        assertTrue(ElideCoverage.render(dir, report, null).contains("Invalid"));
    }

    @Test
    void refusesMissingEngineAndUnmeasuredBranches(@TempDir Path root) throws Exception {
        var file = root.resolve("coverage.json");
        String body = """
                {"version":1,"complete":true,"files":[{"engine":"js","path":"a.js",
                "lines":[{"line":1,"covered":true}]}]}
                """;
        Files.writeString(file, body);
        var mixed = java.util.Set.of("js", "jvm");
        assertTrue(ElideCoverage.render(root, file, 1.0, null, mixed).contains("jvm"));
        assertTrue(Files.readString(root.resolve("index.html")).contains("jvm"));
        var js = java.util.Set.of("js");
        assertTrue(ElideCoverage.render(root, file, null, 0.0, js).contains("No branch"));
        Files.writeString(file, body.replace("true}]", "true,\"branches\":{\"covered\":1,\"total\":2}}]"));
        assertEquals("", ElideCoverage.render(root, file, 1.0, 0.5, js));
        assertTrue(ElideCoverage.render(root, file, 1.0, 0.6, js).contains("below"));
        assertTrue(Files.readString(root.resolve("index.html")).contains("1 of 2 measured branches"));
    }
}
