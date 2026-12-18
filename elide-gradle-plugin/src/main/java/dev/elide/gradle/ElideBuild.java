package dev.elide.gradle;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.gradle.api.GradleException;
import org.gradle.api.file.*;
import org.gradle.api.provider.*;
import org.gradle.api.tasks.*;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Executes named Elide project targets. The Elide build graph owns its incremental state and cache. */
@DisableCachingByDefault(because = "Targets can change arbitrary files in the workspace.")
public abstract class ElideBuild extends ElideReportingCommand implements ElideOfflineMode {
    private static final Set<String> RESERVED_OPTIONS = Set.of(
            "arg", "cache", "color", "elide-cache", "flag", "help", "help-all", "inspect", "offline",
            "option", "progress", "project", "release", "reports", "reports-dir", "rote-facts", "target", "version", "workers");

    /** Target names. An empty list uses Elide's default graph. */
    @Input public abstract ListProperty<String> getTargets();
    /** Manifest build flags, forwarded in sorted order. */
    @Input public abstract MapProperty<String, String> getFlags();
    /** Bound nested parallelism. */
    @Input public abstract Property<Integer> getWorkers();
    /** Whether Elide may reuse its own cache. */
    @Input public abstract Property<Boolean> getUseCache();
    /** Request release builds for Android applications without an explicit release setting. */
    @Input @Option(option = "release", description = "Build Android applications in release mode where unset.")
    public abstract Property<Boolean> getRelease();
    /** Request code-index facts for the embedded Java and Kotlin compilers. */
    @Input @Option(option = "rote-facts", description = "Generate Rote code-index facts for Java and Kotlin.")
    public abstract Property<Boolean> getRoteFacts();
    /** Ordered build options declared by Elide targets, written as name or name=value without leading dashes. */
    @Input public abstract ListProperty<String> getOptions();
    /** Individual subprocess arguments passed unchanged after Elide's double dash. */
    @Input public abstract ListProperty<String> getArguments();
    /** List available targets without building. */
    @Input public abstract Property<Boolean> getInspect();
    /** A redacted stream of structured lifecycle events. */
    @OutputFile public abstract RegularFileProperty getProgressFile();
    /** Files produced by the requested targets, for downstream tasks. */
    @Internal public abstract ConfigurableFileCollection getArtifacts();

    public ElideBuild() {
        getUseCache().convention(true);
        getRelease().convention(false);
        getRoteFacts().convention(false);
        getInspect().convention(false);
        getWorkers().convention(1);
        getOutputs().upToDateWhen(task -> false);
        getArtifacts().builtBy(this);
    }

    // List and String option setters also work on Gradle 7, before ListProperty and integer option support.
    /** Replace configured targets with the ordered command-line selection. */
    @Option(option = "target", description = "Select an Elide build target. Repeat to replace configured targets.")
    public void selectTargets(List<String> names) {
        getTargets().set(names);
    }

    /** Set Elide's worker limit independently of Gradle's worker pool. */
    @Option(option = "workers", description = "Set Elide's maximum concurrent task count to a positive integer.")
    public void workerCount(String value) {
        try {
            getWorkers().set(Integer.parseInt(value));
        } catch (NumberFormatException invalid) {
            throw new GradleException("Elide workers must be a positive integer.");
        }
    }

    /** Set the nested cache policy, including on Gradle versions without automatic negative options. */
    @Option(option = "no-elide-cache", description = "Disable Elide's build cache for this invocation.")
    public void disableElideCache(boolean disabled) {
        getUseCache().set(!disabled);
    }

    /** Replace configured build options in command-line order, preserving repeated names. */
    @Option(option = "option", description = "Pass a target option as name or name=value. Repeat for multiple options.")
    public void selectOptions(List<String> values) {
        getOptions().set(values);
    }

    /** Replace configured subprocess arguments, keeping each value as a single token. */
    @Option(option = "arg", description = "Pass one subprocess argument after --. Repeat --arg=<value> in order.")
    public void passArguments(List<String> values) {
        getArguments().set(values);
    }

    private List<String> buildArguments() {
        var args = new ArrayList<>(List.of("--no-color", "--progress=json"));
        new TreeMap<>(getFlags().get()).forEach((key, value) -> args.add("--flag=" + key + "=" + value));
        args.add("build");
        if (getInspect().get()) args.add("--inspect");
        if (isOfflineMode()) args.add("--offline");
        if (!getUseCache().get()) args.add("--no-cache");
        if (getRelease().get()) args.add("--release");
        if (getRoteFacts().get()) args.add("--rote-facts");
        if (getWorkers().get() < 1) throw new GradleException("Elide workers must be a positive integer.");
        args.add("--workers=" + getWorkers().get());
        for (var target : getTargets().get()) {
            if (target.startsWith("-") || target.isBlank() || target.indexOf('\0') >= 0)
                throw new GradleException("Expected an Elide target name.");
            args.add(target);
        }
        // Elide recognizes options contributed by the project after the first target.
        if (!getOptions().get().isEmpty() && getTargets().get().isEmpty())
            throw new GradleException("Select an Elide target before passing target options with --option.");
        for (var option : getOptions().get()) {
            int separator = option.indexOf('=');
            String name = separator < 0 ? option : option.substring(0, separator);
            if (!name.matches("[a-z][a-z0-9]*(?:-[a-z0-9]+)*") || option.indexOf('\0') >= 0
                    || (separator >= 0 && option.substring(separator + 1).isBlank())) {
                throw new GradleException("Expected an Elide build option as name or name=value without leading dashes.");
            }
            if (RESERVED_OPTIONS.contains(name.startsWith("no-") ? name.substring(3) : name)) {
                throw new GradleException("Elide build option --" + name + " is reserved by the Gradle task.");
            }
            args.add("--" + option);
        }
        var arguments = getArguments().get();
        if (!arguments.isEmpty()) {
            if (arguments.stream().anyMatch(value -> value.indexOf('\0') >= 0))
                throw new GradleException("Elide subprocess arguments cannot contain NUL characters.");
            args.add("--");
            args.addAll(arguments);
        }
        return args;
    }

    @TaskAction public void buildTargets() throws IOException {
        var args = buildArguments();
        var reportArgs = new ArrayList<String>();
        try (var invocation = prepareReports(getInspect().get() ? "build --inspect" : "build", false, true, reportArgs)) {
            args.addAll(args.indexOf("build") + 1, reportArgs);
            runBuild(args);
        }
    }

    private void runBuild(List<String> args) throws IOException {
        var report = getProgressFile().get().getAsFile().toPath();
        Files.createDirectories(report.getParent());
        var policy = ElideExecTask.RedactionPolicy.create();
        var stdout = new ElideExecTask.BoundedOutputStream(policy);
        var stderr = new ElideExecTask.BoundedOutputStream(policy);
        var raw = getTemporaryDir().toPath().resolve("stderr");
        int code;
        Files.deleteIfExists(report);
        try {
            try (var output = Files.newOutputStream(raw)) {
                code = getExecOperations().exec(spec -> {
                    spec.executable(getElideExecutable().get().getAsFile());
                    spec.workingDir(getWorkingDirectory());
                    spec.args(args);
                    spec.setStandardOutput(stdout);
                    spec.setErrorOutput(output);
                    spec.setIgnoreExitValue(true);
                }).getExitValue();
            }
            try (var lines = Files.newBufferedReader(raw); var writer = Files.newBufferedWriter(report)) {
                String line;
                while ((line = lines.readLine()) != null) {
                    try {
                        if (line.startsWith("{")) {
                            var event = JsonParser.parseString(line).getAsJsonObject();
                            if (event.has("type") && event.get("type").isJsonPrimitive()
                                    && event.getAsJsonPrimitive("type").isString()) {
                                var safe = new JsonObject();
                                for (String key : List.of("type", "task", "outcome", "durationMs", "completedTasks",
                                        "totalTasks", "plannedTasks", "phase", "reasonCode")) {
                                    if (event.has(key) && event.get(key).isJsonPrimitive()) {
                                        var value = event.getAsJsonPrimitive(key);
                                        if (value.isString()) safe.addProperty(key, policy.redact(value.getAsString()));
                                        else safe.add(key, value);
                                    }
                                }
                                writer.write(safe + "\n");
                                line = consoleMessage(event);
                                if (line == null) continue;
                            }
                        }
                    } catch (com.google.gson.JsonParseException ignored) {
                        // Child processes can write plain text interleaved with JSON events.
                    }
                    stderr.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                }
            }
        } finally {
            Files.deleteIfExists(raw);
        }
        if (code != 0) throw new GradleException("Elide build failed (exit code " + code + ").\n"
                + stdout.content() + stderr.content() + "\nSee " + report);
        if (!stdout.content().isBlank()) getLogger().lifecycle("{}", stdout.content());
        if (!stderr.content().isBlank()) getLogger().lifecycle("{}", stderr.content());
        if (!getInspect().get()) for (File file : getArtifacts())
            if (!file.exists()) throw new GradleException("Missing Elide build artifact: " + file);
    }

    // Extract human-readable text before bounded redaction. The event report deliberately omits this text.
    private static String consoleMessage(JsonObject event) {
        String type = event.get("type").getAsString();
        if (!type.equals("message") && !type.equals("diagnostic")
                && !(type.equals("task-finished") && "failure".equals(text(event, "outcome")))) return null;
        for (var key : List.of("text", "message", "diagnostic", "detail")) {
            String value = text(event, key);
            if (value != null) return value;
        }
        if (event.has("diagnostic") && event.get("diagnostic").isJsonObject()) {
            var diagnostic = event.getAsJsonObject("diagnostic");
            String message = text(diagnostic, "message");
            return message == null ? text(diagnostic, "text") : message;
        }
        return null;
    }

    private static String text(JsonObject event, String key) {
        var value = event.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }
}
