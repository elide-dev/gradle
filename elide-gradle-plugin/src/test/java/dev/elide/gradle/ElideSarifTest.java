package dev.elide.gradle;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ElideSarifTest {
    private static ElideFinding finding(String edits) {
        return ElideFinding.parse(JsonParser.parseString("""
                {"tool":"lint","lang":"python","category":"lint","severity":"info","message":"check",
                 "path":"src/e\u0301 #%%.py","rule":"test","fixes":[{"safe":false,"edits":%s}]}
                """.formatted(edits)).getAsJsonObject());
    }

    @Test void mergedRunsKeepNativeRulesUriBytesAndOptionalEditFields() {
        var tools = JsonParser.parseString("""
                [{"tool":"format","status":"ok"},{"tool":"lint","status":"ok"}]
                """).getAsJsonArray();
        var finding = finding("""
                [{"start":0,"end":0,"text":"嗨"},{"start":8,"end":17}]
                """);
        var report = new ElideFinding.Report(List.of(finding), tools);
        var sarif = new ElideSarif();
        sarif.add(report, "one/");
        sarif.add(report, "two/");
        var runs = JsonParser.parseString(sarif.render()).getAsJsonObject().getAsJsonArray("runs");
        assertEquals(2, runs.size());
        assertEquals(0, runs.get(0).getAsJsonObject().getAsJsonArray("results").size());
        var run = runs.get(1).getAsJsonObject();
        assertEquals(1, run.getAsJsonObject("tool").getAsJsonObject("driver").getAsJsonArray("rules").size());
        var results = run.getAsJsonArray("results");
        assertEquals(2, results.size());
        var result = results.get(1).getAsJsonObject();
        assertEquals("test", result.get("ruleId").getAsString());
        assertEquals(0, result.get("ruleIndex").getAsInt());
        assertEquals("note", result.get("level").getAsString());
        var physical = result.getAsJsonArray("locations").get(0).getAsJsonObject().getAsJsonObject("physicalLocation");
        assertFalse(physical.has("region"));
        assertEquals("two/src/e%CC%81%20%23%25.py", physical.getAsJsonObject("artifactLocation").get("uri").getAsString());
        var fix = result.getAsJsonArray("fixes").get(0).getAsJsonObject();
        assertFalse(fix.has("description"));
        var change = fix.getAsJsonArray("artifactChanges").get(0).getAsJsonObject();
        assertEquals(physical.get("artifactLocation"), change.get("artifactLocation"));
        assertEquals(JsonParser.parseString("""
                [{"deletedRegion":{"byteOffset":0,"byteLength":0},"insertedContent":{"text":"嗨"}},
                 {"deletedRegion":{"byteOffset":8,"byteLength":9}}]
                """), change.get("replacements"));
    }

    @Test void rejectsReversedByteRanges() {
        var entry = finding("[{\"start\":9,\"end\":2}]");
        var report = new ElideFinding.Report(List.of(entry), new JsonArray());
        assertThrows(GradleException.class, () -> new ElideSarif().add(report, ""));
    }
}
