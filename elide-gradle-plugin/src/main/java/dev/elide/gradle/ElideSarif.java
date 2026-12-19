package dev.elide.gradle;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.gradle.api.GradleException;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Renders Elide v1 findings without embedding the native SARIF log's absolute checkout URI. */
final class ElideSarif {
    private static final Gson JSON = new Gson();
    private final Map<String, Run> runs = new LinkedHashMap<>();

    void add(ElideFinding.Report report, String prefix) {
        // Keep tools with no findings so a clean run can clear previously published diagnostics.
        for (var entry : report.tools()) {
            var tool = entry.getAsJsonObject();
            runs.computeIfAbsent(tool.get("tool").getAsString(), Run::new).record(tool);
        }
        for (var finding : report.findings()) {
            runs.computeIfAbsent(finding.tool(), Run::new).add(finding, prefix);
        }
    }

    private static JsonObject object(Object... fields) {
        var result = new JsonObject();
        for (int i = 0; i < fields.length; i += 2) {
            var value = fields[i + 1];
            result.add((String) fields[i], value instanceof JsonElement node ? node : JSON.toJsonTree(value));
        }
        return result;
    }

    String render() {
        var entries = new JsonArray();
        runs.values().forEach(run -> entries.add(run.render()));
        return object("$schema", "https://json.schemastore.org/sarif-2.1.0.json", "version", "2.1.0",
                "runs", entries).toString();
    }

    private static final class Run {
        private final String name;
        private final JsonArray results = new JsonArray();
        private final Map<String, Integer> indexes = new HashMap<>();
        private final JsonArray rules = new JsonArray();
        private final JsonArray notifications = new JsonArray();
        private boolean invoked;

        Run(String name) { this.name = name; }

        void record(JsonObject tool) {
            invoked = true;
            var status = tool.get("status").getAsString();
            if (status.equals("ok")) return;
            var reason = tool.has("reason") ? tool.get("reason").getAsString() : status;
            var required = tool.has("requested") && tool.get("requested").getAsBoolean();
            notifications.add(object("level", required ? "error" : "warning", "message", object("text", reason)));
        }

        JsonObject render() {
            var run = object("tool", object("driver", object("name", name, "rules", rules)),
                    "columnKind", "unicodeCodePoints", "results", results);
            if (invoked) {
                var invocation = object("executionSuccessful", notifications.size() == 0);
                if (notifications.size() > 0) invocation.add("toolExecutionNotifications", notifications);
                var invocations = new JsonArray();
                invocations.add(invocation);
                run.add("invocations", invocations);
            }
            return run;
        }

        void add(ElideFinding finding, String prefix) {
            var raw = finding.raw();
            var artifact = object("uri", encodePath(prefix + finding.path()));
            var physical = object("artifactLocation", artifact);
            if (raw.has("start")) {
                // Elide columns already count Unicode code points. Java string indexes count UTF-16 units.
                var region = object("startLine", finding.line(), "startColumn", finding.column());
                if (raw.has("end")) {
                    var end = raw.getAsJsonObject("end");
                    region.addProperty("endLine", end.get("line").getAsInt());
                    region.addProperty("endColumn", end.get("column").getAsInt());
                }
                physical.add("region", region);
            }
            var result = object("level", finding.severity().equals("info") ? "note" : finding.severity(),
                    "message", object("text", finding.message()), "locations", List.of(object("physicalLocation", physical)));
            // The category fallback used for log messages is not a native rule ID.
            if (raw.has("rule")) {
                result.addProperty("ruleId", finding.rule());
                result.addProperty("ruleIndex", indexes.computeIfAbsent(finding.rule(), id -> {
                    var rule = object("id", id);
                    if (raw.has("url")) rule.add("helpUri", raw.get("url"));
                    rules.add(rule);
                    return rules.size() - 1;
                }));
            }
            var properties = new JsonObject();
            if (raw.has("lang")) properties.add("lang", raw.get("lang"));
            if (raw.has("category")) properties.add("category", raw.get("category"));
            if (raw.has("fixes") && raw.getAsJsonArray("fixes").size() > 0) {
                var fixes = new JsonArray();
                boolean safe = true;
                for (var element : raw.getAsJsonArray("fixes")) {
                    var fix = element.getAsJsonObject();
                    safe &= fix.has("safe") && fix.get("safe").getAsBoolean();
                    if (fix.getAsJsonArray("edits").size() > 0) fixes.add(replacement(fix, artifact));
                }
                if (fixes.size() > 0) result.add("fixes", fixes);
                properties.addProperty("safe", safe);
            }
            result.add("properties", properties);
            results.add(result);
        }
    }

    private static JsonObject replacement(JsonObject fix, JsonObject artifact) {
        var replacements = new JsonArray();
        for (var element : fix.getAsJsonArray("edits")) {
            var edit = element.getAsJsonObject();
            // Unlike the finding's columns, edit ranges are half-open UTF-8 byte offsets.
            long start = edit.get("start").getAsLong();
            long end = edit.get("end").getAsLong();
            if (start < 0 || end < start) throw new GradleException("Invalid edit in " + artifact.get("uri"));
            var change = object("deletedRegion", object("byteOffset", start, "byteLength", end - start));
            if (edit.has("text") && !edit.get("text").getAsString().isEmpty())
                change.add("insertedContent", object("text", edit.get("text")));
            replacements.add(change);
        }
        var result = object("artifactChanges", List.of(object("artifactLocation", artifact, "replacements", replacements)));
        if (fix.has("description")) result.add("description", object("text", fix.get("description")));
        return result;
    }

    // Encode the exact UTF-8 path. URI.toASCIIString() normalizes decomposed filenames to NFC.
    private static String encodePath(String path) {
        var encoded = new StringBuilder();
        var hex = HexFormat.of().withUpperCase();
        for (byte b : path.getBytes(StandardCharsets.UTF_8)) {
            if (b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z' || b >= '0' && b <= '9'
                    || "-._~/!$&'()*+,;=:@".indexOf(b) >= 0) encoded.append((char) b);
            else encoded.append('%').append(hex.toHexDigits(b));
        }
        return encoded.toString();
    }
}
