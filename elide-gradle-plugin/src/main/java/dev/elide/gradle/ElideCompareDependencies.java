package dev.elide.gradle;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Compares two existing dependency inventories without installing or changing any dependencies. */
@CacheableTask
public abstract class ElideCompareDependencies extends DefaultTask {
    private static final Pattern SHA256 = Pattern.compile("[a-fA-F0-9]{64}");

    /** TSV inventory from the Gradle main runtime classpath. */
    @InputFile @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getGradleInventory();

    /** JSON document produced by elide project lock. */
    @InputFile @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getElideLock();

    /** Stable JSON comparison with one result for each recorded graph. */
    @OutputFile public abstract RegularFileProperty getReportFile();

    /** Writes the comparison. Differences are informational, malformed inputs fail the task. */
    @TaskAction
    public void compare() throws IOException {
        Map<String, Selection> gradle = new TreeMap<>();
        int localArtifacts = 0;
        for (String line : Files.readAllLines(getGradleInventory().get().getAsFile().toPath())) {
            if (line.isBlank() || line.startsWith("#")) continue;
            var columns = line.split("\t", -1);
            if (columns.length != 3 || !SHA256.matcher(columns[2]).matches()) {
                throw new GradleException("Invalid Gradle dependency inventory. Regenerate elideExportMainDependencies.");
            }
            if (columns[0].startsWith("project:") || columns[0].startsWith("file:")) {
                localArtifacts++;
                continue;
            }
            String[] coordinate = columns[0].split(":", -1);
            if (coordinate.length != 3 || coordinate[0].isBlank() || coordinate[1].isBlank() || coordinate[2].isBlank()) {
                throw new GradleException("Expected group:module:version in the Gradle dependency inventory.");
            }
            String jar = coordinate[1] + "-" + coordinate[2] + ".jar";
            var selection = new Selection(coordinate[2], jar.equals(columns[1]) ? columns[2] : null);
            gradle.merge(coordinate[0] + ":" + coordinate[1], selection, Selection::merge);
        }

        Map<String, List<Row>> graphs = new TreeMap<>();
        try (var reader = Files.newBufferedReader(getElideLock().get().getAsFile().toPath())) {
            var document = JsonParser.parseReader(reader).getAsJsonObject();
            switch (version(document)) {
                case "1" -> graphs.put("default", compareGraph(gradle, document));
                case "2" -> {
                    if (!document.has("graphs") || !document.get("graphs").isJsonObject()) {
                        throw new GradleException("Expected graphs in the Elide version 2 Maven lock.");
                    }
                    for (var graph : document.getAsJsonObject("graphs").entrySet()) {
                        graphs.put(graph.getKey(), compareGraph(gradle, graph.getValue().getAsJsonObject()));
                    }
                }
                default -> throw new GradleException("Unsupported Elide Maven lock version. Expected 1 or 2.");
            }
        } catch (JsonParseException | IllegalStateException invalid) {
            throw new GradleException("Invalid Elide lock JSON. Use the stdout of elide project lock.", invalid);
        }
        var report = new Report(1, localArtifacts, graphs);
        var output = getReportFile().get().getAsFile().toPath();
        Files.createDirectories(output.getParent());
        Files.writeString(output, new GsonBuilder().setPrettyPrinting().create().toJson(report) + "\n");
    }

    private static List<Row> compareGraph(Map<String, Selection> gradle, JsonObject graph) {
        if (!version(graph).equals("1")) throw new GradleException("Expected a version 1 Elide Maven graph.");
        Map<String, Selection> elide = new TreeMap<>();
        for (var item : array(graph, "artifacts")) {
            var artifact = item.getAsJsonObject();
            boolean runtime = false;
            for (var usage : array(artifact, "usages")) {
                if (usage.getAsString().equals("main:compile") || usage.getAsString().equals("main:runtime")) {
                    runtime = true;
                }
            }
            if (!runtime) continue;
            String module = text(artifact, "group") + ":" + text(artifact, "artifact");
            String hash = null;
            for (var entry : array(artifact, "files")) {
                var file = entry.getAsJsonObject();
                if (!text(file, "packaging").equals("jar") || file.has("classifier") || !file.has("sha256")) continue;
                hash = text(file, "sha256");
                if (!SHA256.matcher(hash).matches()) throw new GradleException("Invalid SHA-256 in Elide lock.");
            }
            if (elide.put(module, new Selection(text(artifact, "version"), hash)) != null) {
                throw new GradleException("Duplicate Maven module in the same Elide graph.");
            }
        }

        var modules = new TreeSet<>(gradle.keySet());
        modules.addAll(elide.keySet());
        var rows = new ArrayList<Row>();
        for (String module : modules) {
            var selected = gradle.get(module);
            var locked = elide.get(module);
            rows.add(new Row(module, status(selected, locked), selected, locked));
        }
        return rows;
    }

    private static String status(Selection gradle, Selection elide) {
        if (gradle == null) return "elide-only";
        if (elide == null) return "gradle-only";
        if (!gradle.version.equals(elide.version)) return "version-mismatch";
        if (gradle.sha256 == null || elide.sha256 == null) return "unverified";
        return gradle.sha256.equalsIgnoreCase(elide.sha256) ? "match" : "checksum-mismatch";
    }

    private static String version(JsonObject object) {
        var value = object.get("version");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new GradleException("Missing numeric version in Elide Maven lock.");
        }
        return value.getAsString();
    }

    private static JsonArray array(JsonObject object, String key) {
        if (!object.has(key) || !object.get(key).isJsonArray()) {
            throw new GradleException("Expected " + key + " array in Elide Maven lock.");
        }
        return object.getAsJsonArray(key);
    }

    private static String text(JsonObject object, String key) {
        var value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank()) {
            throw new GradleException("Missing " + key + " in Elide Maven lock.");
        }
        return value.getAsString();
    }

    private record Report(int version, int ignoredLocalArtifacts, Map<String, List<Row>> graphs) {}
    private record Row(String module, String status, Selection gradle, Selection elide) {}
    private record Selection(String version, String sha256) {
        Selection merge(Selection other) {
            if (!version.equals(other.version) || (sha256 != null && other.sha256 != null && !sha256.equals(other.sha256))) {
                throw new GradleException("Conflicting module selections in the Gradle inventory.");
            }
            return sha256 == null ? other : this;
        }
    }
}
