package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.*;
import org.gradle.api.provider.*;
import org.gradle.api.tasks.*;
import org.gradle.work.DisableCachingByDefault;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Invokes an explicit tool operation, optionally exposing its standard output as a Gradle file provider. */
@DisableCachingByDefault(because = "Tool operations may change the project environment or interact with the network.")
public abstract class ElideTool extends ElideCommand implements ElideOfflineMode {
    /** Command tokens before user arguments. */
    @Input public abstract ListProperty<String> getCommand();
    /** Individual arguments, without shell quoting. */
    @Input public abstract ListProperty<String> getArguments();

    @Override boolean offlineTools() { return isOfflineMode(); }
    /** Optional file for complete command output. */
    @OutputFile @Optional public abstract RegularFileProperty getOutputFile();
    /** Script, requirements or entry point placed before user arguments. */
    @InputFile @Optional @PathSensitive(PathSensitivity.RELATIVE) public abstract RegularFileProperty getEntryFile();
    /** Effective entry path. Two files with identical content can resolve different relative imports. */
    @Input @Optional public String getEntryArgument() {
        if (!getEntryFile().isPresent()) return null;
        var root = getWorkingDirectory().get().getAsFile().toPath();
        var file = getEntryFile().get().getAsFile().toPath();
        return file.startsWith(root) ? "./" + root.relativize(file) : file.toString();
    }
    /** Optional output directory for entry-file bundling. */
    @OutputDirectory @Optional public abstract DirectoryProperty getBundleDirectory();

    public ElideTool() {
        getOutputs().upToDateWhen(task -> ((ElideTool) task).canReuseOutputs());
    }

    boolean canReuseOutputs() { return false; }

    void appendOptions(List<String> args) {
        if (getBundleDirectory().isPresent()) args.add("--outdir=" + getBundleDirectory().get().getAsFile());
    }

    @TaskAction public void executeTool() throws IOException {
        var args = new ArrayList<>(getCommand().get());
        if (args.isEmpty()) throw new GradleException("Specify an Elide tool command.");
        var operation = args.get(0);
        if (operation.equals("uv") && isOfflineMode()) {
            if (args.size() < 2 || args.get(1).equals("tool"))
                throw new GradleException("Use a specific offline uv operation.");
            if (Set.of("sync", "compile", "install").contains(args.get(1))) args.add("--offline");
        }
        if (getEntryFile().isPresent()) args.add(getEntryArgument());
        if (operation.equals("python") && !getEntryFile().isPresent() && getArguments().get().isEmpty())
            throw new GradleException("Set entryFile to a Python script or supply arguments such as -c and code.");
        if (getBundleDirectory().isPresent()) {
            if (!getEntryFile().isPresent()) throw new GradleException("Set entryFile to a JavaScript or TypeScript entry.");
            if (getArguments().get().stream().anyMatch(a -> a.startsWith("--outdir") || a.startsWith("-o")))
                throw new GradleException("Configure bundleDirectory to select the bundle output.");
        }
        appendOptions(args);
        args.addAll(getArguments().get());
        executeCommand(args);
    }

    void executeCommand(List<String> args) throws IOException {
        String operation = args.get(0);
        if (!getOutputFile().isPresent() && Set.of("dev", "serve", "run").contains(operation)) {
            // User programs need a live console, including when they run until cancelled.
            getExecOperations().exec(spec -> {
                spec.executable(getElideExecutable().get().getAsFile());
                spec.workingDir(getWorkingDirectory());
                if (isOfflineMode()) spec.environment("UV_OFFLINE", "1");
                spec.args(args);
            }).assertNormalExitValue();
        } else if (!getOutputFile().isPresent()) {
            invoke(args, null, false);
        } else {
            var target = getOutputFile().get().getAsFile().toPath();
            if (getEntryFile().isPresent() && target.equals(getEntryFile().get().getAsFile().toPath()))
                throw new GradleException("The tool output must differ from its input.");
            var staged = getTemporaryDir().toPath().resolve("stdout");
            try {
                invoke(args, staged, false);
                Files.createDirectories(target.getParent());
                Files.move(staged, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(staged);
            }
        }
    }
}
