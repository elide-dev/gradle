package dev.elide.gradle;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFile;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.*;
import org.gradle.api.tasks.*;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * Discovers native Elide build targets and optionally the prerequisite graph. This explicitly requested
 * task runs the project's configuration code. The Gradle configuration phase never executes it.
 */
@DisableCachingByDefault(because = "Project extensions can read or change arbitrary workspace state.")
public abstract class ElideProjectTasks extends ElideCommand implements ElideOfflineMode {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();

    /** Non-secret build flags for the manifest. */
    @Input public abstract MapProperty<String, String> getFlags();
    /** Fully qualified Gradle path of the associated build task. */
    @Input public abstract Property<String> getBuildPath();
    /** The manifest in the configured project directory. */
    @InputFile @PathSensitive(PathSensitivity.RELATIVE)
    public Provider<RegularFile> getManifest() { return getWorkingDirectory().file("elide.pkl"); }
    /** Print the JSON report to the console. */
    @Input @Option(option = "json", description = "Print the Elide task report as JSON.")
    public abstract Property<Boolean> getJson();
    /** Plan the default graph in addition to listing all available targets. */
    @Input @Option(option = "graph", description = "Include the default build graph and its prerequisite edges.")
    public abstract Property<Boolean> getGraph();
    /** Requested roots of a specific execution plan. */
    @Input public abstract ListProperty<String> getTargets();
    /** Select the roots of the reported graph. */
    @Option(option = "target", description = "Plan this Elide target and its prerequisites. Repeat to plan several.")
    public void selectTargets(List<String> names) { getTargets().set(names); }
    /** A versioned inventory and optional execution plan suitable for downstream tasks. */
    @OutputFile public abstract RegularFileProperty getOutputFile();

    public ElideProjectTasks() {
        getJson().convention(false);
        getGraph().convention(false);
        getOutputs().upToDateWhen(ignored -> false);
    }

    private record Target(String path, List<String> options) {}
    private record Report(int schemaVersion, String buildTask, Map<String, Target> tasks, ElideBuildGraph graph) {}

    /** Query the selected local runtime without requesting execution of any Elide targets. */
    @TaskAction public void discover() throws IOException {
        var selected = getTargets().get().stream().map(ElideTargetName::canonical).toList();
        String buildPath = getBuildPath().get();
        var tasks = new TreeMap<String, Target>();
        var inspection = call("build/inspect", Map.of());
        ElideBuildGraph.options(inspection).forEach((key, options) ->
                tasks.put(key, new Target(buildPath + "." + ElideTargetName.encode(key), options)));
        ElideBuildGraph graph = null;
        if (getGraph().get() || !selected.isEmpty()) {
            var pages = new ElideBuildGraph.Pages();
            Integer offset = 0;
            do {
                var page = call("build/graph", Map.of("targets", selected, "limit", 500, "offset", offset));
                offset = pages.add(page);
            } while (offset != null);
            graph = pages.finish();
            if (!selected.equals(graph.targets())) throw new GradleException("Elide returned a plan for different targets.");
        }
        var json = JSON.toJson(new Report(1, buildPath, tasks, graph));
        var file = getOutputFile().get().getAsFile().toPath();
        if (Files.exists(file) && (Files.isSameFile(file, getManifest().get().getAsFile().toPath())
                || Files.isSameFile(file, getElideExecutable().get().getAsFile().toPath())))
            throw new GradleException("Select a task report separate from the manifest and runtime.");
        Files.createDirectories(file.getParent());
        var staged = Files.createTempFile(file.getParent(), ".elide-tasks-", ".tmp");
        try {
            Files.writeString(staged, json + "\n");
            Files.move(staged, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
        if (getJson().get()) {
            getLogger().quiet("{}", json);
            return;
        }
        getLogger().quiet("{} Elide targets available through {}", tasks.size(), buildPath);
        tasks.forEach((key, task) -> getLogger().quiet("{}  {}", task.path(), key));
        if (graph != null) {
            getLogger().quiet("Planned tasks and prerequisites");
            for (String operation : graph.prelude()) getLogger().quiet("  {} (prelude)", operation);
            for (var node : graph.nodes()) {
                getLogger().quiet("  {}{}", node.name(), node.prerequisites().isEmpty() ? ""
                        : " -> " + String.join(", ", node.prerequisites()));
            }
        }
    }

    // Elide accepts newline-delimited requests on stdin and flushes all replies on EOF. One short-lived
    // session per query keeps the subprocess and its cancellation under Gradle's ExecOperations.
    private JsonObject call(String name, Map<String, ?> arguments) throws IOException {
        String input = JSON.toJson(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize",
                "params", Map.of("protocolVersion", "2025-06-18", "capabilities", Map.of(),
                        "clientInfo", Map.of("name", "elide-gradle", "version", "1")))) + "\n"
                + JSON.toJson(Map.of("jsonrpc", "2.0", "method", "notifications/initialized", "params", Map.of())) + "\n"
                + JSON.toJson(Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/call",
                        "params", Map.of("name", name, "arguments", arguments))) + "\n";
        var args = new ArrayList<>(List.of("--no-color", "--no-otel", "--no-env", "--no-properties",
                "--project", getWorkingDirectory().get().getAsFile().getAbsolutePath()));
        new TreeMap<>(getFlags().get()).forEach((key, value) -> {
            if (key.isBlank() || key.contains("=")) throw new GradleException("Invalid Elide project flag name.");
            args.add("--flag=" + key + "=" + value);
        });
        args.addAll(List.of("mcp", "--mode=stdio"));
        var raw = getTemporaryDir().toPath().resolve("response.jsonl");
        var errors = new ElideExecTask.BoundedOutputStream(ElideExecTask.RedactionPolicy.create());
        try {
            try (var output = Files.newOutputStream(raw)) {
                var result = getExecOperations().exec(spec -> {
                    spec.executable(getElideExecutable().get().getAsFile());
                    spec.workingDir(getWorkingDirectory());
                    spec.args(args);
                    if (isOfflineMode()) spec.environment("UV_OFFLINE", "1");
                    spec.setStandardInput(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
                    spec.setStandardOutput(output);
                    spec.setErrorOutput(errors);
                    spec.setIgnoreExitValue(true);
                });
                if (result.getExitValue() != 0) throw unavailable(name, errors.content());
            }
            if (Files.size(raw) > 32L * 1024 * 1024) throw new GradleException("Elide task report exceeds 32 MiB.");
            try (var lines = Files.lines(raw)) {
                return response(name, lines.toList());
            }
        } finally {
            Files.deleteIfExists(raw);
        }
    }

    static JsonObject response(String name, List<String> lines) {
        // Only structuredContent is consumed. Free text can include absolute paths and sensitive diagnostics.
        JsonObject result = null;
        boolean initialized = false;
        try {
            for (String line : lines) {
                if (line.isBlank()) continue;
                var message = JsonParser.parseString(line).getAsJsonObject();
                if (!"2.0".equals(message.get("jsonrpc").getAsString())) throw unavailable(name, "");
                if (!message.has("id")) continue;
                if (message.has("error")) throw unavailable(name, "");
                var reply = message.getAsJsonObject("result");
                switch (message.get("id").getAsString()) {
                    case "1" -> {
                        if (initialized || !reply.has("protocolVersion")) throw unavailable(name, "");
                        initialized = true;
                    }
                    case "2" -> {
                        if (result != null || (reply.has("isError") && reply.get("isError").getAsBoolean()))
                            throw unavailable(name, "");
                        result = reply.getAsJsonObject("structuredContent");
                    }
                    default -> throw unavailable(name, "");
                }
            }
        } catch (GradleException failure) {
            throw failure;
        } catch (RuntimeException malformed) {
            throw unavailable(name, "");
        }
        if (!initialized || result == null) throw unavailable(name, "");
        return result;
    }

    private static GradleException unavailable(String tool, String detail) {
        return new GradleException("Elide could not answer " + tool + ". Check the manifest and target names, "
                + "and use a runtime with project MCP support (1.7.0-rc.1 or newer). "
                + "Run elide build --inspect in that directory for diagnostics." + (detail.isBlank() ? "" : "\n" + detail));
    }
}
