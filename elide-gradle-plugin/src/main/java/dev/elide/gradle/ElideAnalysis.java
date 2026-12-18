package dev.elide.gradle;

import com.google.gson.*;
import org.gradle.api.GradleException;
import org.gradle.api.file.*;
import org.gradle.api.provider.*;
import org.gradle.api.tasks.*;

import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Runs a single check and preserves structured findings independently of the build's severity policy. */
@CacheableTask
public abstract class ElideAnalysis extends ElideReportingCommand implements ElideOfflineMode {
    /** Files and directories to check. Relative names are also inputs because argument order affects reports. */
    @InputFiles @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSources();

    /** Extra inputs such as imported configuration, manifests, ignore files and imported code. */
    @InputFiles @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getConfigurationFiles();

    /** Restrict passes to fmt, lint or types. An empty list selects Elide defaults. */
    @Input public abstract ListProperty<String> getChecks();

    /** Restrict languages. An empty list selects Elide defaults. */
    @Input public abstract ListProperty<String> getLanguages();

    /** Use jvmcheck with the supplied Gradle classpath instead of an Elide project. */
    @Input public abstract Property<Boolean> getJvm();

    /** Resolved JVM dependencies for jvmcheck. */
    @Classpath public abstract ConfigurableFileCollection getClasspath();

    /** Java release for jvmcheck. */
    @Input @Optional public abstract Property<Integer> getRelease();

    @Override boolean offlineTools() { return isOfflineMode(); }

    /** Enable incremental and shared reuse only when every external input has been declared. */
    @Input public abstract Property<Boolean> getClosedInputs();

    /** Also allow native reports in the build cache after verifying that their content is portable and safe to share. */
    @Input public abstract Property<Boolean> getCacheEmbeddedReports();

    /** Versioned JSON containing findings, including those that will fail verification. */
    @OutputFile public abstract RegularFileProperty getReportFile();

    public ElideAnalysis() {
        getJvm().convention(false);
        getClosedInputs().convention(false);
        getCacheEmbeddedReports().convention(false);
        getOutputs().doNotCacheIf("Elide's native reports can include private or machine-specific data", task -> {
            var analysis = (ElideAnalysis) task;
            return analysis.getReports().producesFiles() && !analysis.getCacheEmbeddedReports().get();
        });
        getOutputs().upToDateWhen(task -> {
            var analysis = (ElideAnalysis) task;
            return analysis.getClosedInputs().get() && analysis.canReuseReports();
        });
        getOutputs().doNotCacheIf("Elide may discover undeclared project inputs",
                task -> !((ElideAnalysis) task).getClosedInputs().get());
    }

    @Input public List<String> getPaths() {
        var root = getWorkingDirectory().get().getAsFile().toPath();
        return getSources().getFiles().stream().filter(File::exists).map(file -> {
            Path relative = root.relativize(file.toPath().normalize());
            if (relative.startsWith("..")) throw new GradleException("Source outside project: " + file);
            return "./" + relative;
        }).sorted().toList();
    }

    @TaskAction public void analyze() throws IOException {
        var paths = getPaths();
        var reportArgs = new ArrayList<String>();
        try (var invocation = prepareReports(getJvm().get() ? "jvmcheck" : "check", false, !paths.isEmpty(), reportArgs)) {
            analyzeSources(paths, reportArgs);
        }
    }

    private void analyzeSources(List<String> paths, List<String> reportArgs) throws IOException {
        Path target = getReportFile().get().getAsFile().toPath();
        Path raw = getTemporaryDir().toPath().resolve("findings");
        Files.deleteIfExists(target);
        JsonObject document = new JsonObject();
        document.addProperty("version", 1);
        JsonArray findings = new JsonArray();
        document.add("findings", findings);
        if (!paths.isEmpty()) {
            boolean jvm = getJvm().get();
            var args = new ArrayList<>(List.of("--no-env", "--no-properties", "--no-color"));
            if (jvm) {
                args.addAll(List.of("jvmcheck", "--", "--no-project", "--class-path", getClasspath().getAsPath()));
                if (getRelease().isPresent()) args.addAll(List.of("--release", getRelease().get().toString()));
            } else {
                args.addAll(List.of("check", "--format=json"));
                args.addAll(reportArgs);
            }
            if (!getChecks().get().isEmpty()) args.add("--only=" + String.join(",", getChecks().get()));
            if (!getLanguages().get().isEmpty()) args.add("--lang=" + String.join(",", getLanguages().get()));
            args.addAll(paths);
            int code = invoke(args, raw, true);
            try (var reader = Files.newBufferedReader(raw)) {
                if (jvm) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.isBlank()) findings.add(JsonParser.parseString(line).getAsJsonObject());
                    }
                } else {
                    document = JsonParser.parseReader(reader).getAsJsonObject();
                    if (!document.has("version") || document.get("version").getAsInt() != 1
                            || !document.has("findings") || !document.has("tools"))
                        throw new GradleException("Unsupported Elide check JSON. Expected check version 1.");
                    findings = document.getAsJsonArray("findings");
                    for (var item : document.getAsJsonArray("tools")) {
                        var tool = item.getAsJsonObject();
                        var status = tool.get("status").getAsString();
                        if (!Set.of("ok", "skipped").contains(status))
                            throw new GradleException("Elide check failed: " + tool);
                        if (status.equals("skipped")) getLogger().lifecycle("Elide check skipped {}", tool);
                    }
                }
            }
            if (code == 1 && findings.size() == 0)
                throw new GradleException("Elide reported failure without findings.");
        }
        for (var item : findings) ElideFinding.parse(item.getAsJsonObject());
        Files.createDirectories(target.getParent());
        String json = document.toString();
        if (getClosedInputs().get() && json.contains(getWorkingDirectory().get().getAsFile().getAbsolutePath().replace("\\", "\\\\")))
            throw new GradleException("Cannot cache a check report containing the checkout path. Disable closedInputs.");
        Files.writeString(target, json + "\n");
    }
}
