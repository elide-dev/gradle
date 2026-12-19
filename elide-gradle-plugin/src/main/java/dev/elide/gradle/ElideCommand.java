package dev.elide.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.*;
import org.gradle.process.ExecOperations;

import javax.inject.Inject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Common runtime inputs for non-interactive commands. Standard output can carry a full machine-readable document. */
@org.gradle.work.DisableCachingByDefault(because = "Command effects depend on the concrete task.")
public abstract class ElideCommand extends DefaultTask {
    /** Resolved executable, including any consumer override. */
    @InputFile @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getElideExecutable();

    /** Project root. Subclasses declare the files they read relative to it. */
    @Internal public abstract DirectoryProperty getWorkingDirectory();

    @Inject protected abstract ExecOperations getExecOperations();

    /** Optional build-scoped operation timing sink. */
    @Internal public abstract org.gradle.api.provider.Property<ElideTraceService> getTraceService();

    final org.gradle.process.ExecResult execElide(org.gradle.api.Action<org.gradle.process.ExecSpec> action) {
        var trace = getTraceService().getOrNull();
        if (trace == null) return getExecOperations().exec(action);
        long start = System.currentTimeMillis();
        boolean failed = true;
        try {
            var result = getExecOperations().exec(action);
            failed = result.getExitValue() != 0;
            return result;
        } finally {
            trace.record(getPath(), "elide.process", start, failed);
        }
    }

    boolean offlineTools() { return false; }

    final int invoke(List<String> arguments, Path document, boolean findingsAllowed) throws IOException {
        return invokeIn(getWorkingDirectory().get().getAsFile().toPath(), arguments, document, findingsAllowed);
    }

    final int invokeIn(Path working, List<String> arguments, Path document, boolean findingsAllowed) throws IOException {
        var policy = ElideExecTask.RedactionPolicy.create();
        var error = new ElideExecTask.BoundedOutputStream(policy);
        if (document != null) Files.createDirectories(document.getParent());
        try (OutputStream output = document == null
                ? new ElideExecTask.BoundedOutputStream(policy) : Files.newOutputStream(document)) {
            var result = execElide(spec -> {
                spec.executable(getElideExecutable().get().getAsFile());
                spec.workingDir(working.toFile());
                spec.args(arguments);
                if (offlineTools()) spec.environment("UV_OFFLINE", "1");
                spec.environment("RUFF_CACHE_DIR", new java.io.File(getTemporaryDir(), "ruff").getAbsolutePath());
                spec.setErrorOutput(error);
                spec.setStandardOutput(output);
                spec.setIgnoreExitValue(true);
            });
            int code = result.getExitValue();
            if (code != 0 && !(findingsAllowed && code == 1)) {
                String details = output instanceof ElideExecTask.BoundedOutputStream out ? out.content() : "";
                throw new GradleException(getPath() + " failed (exit code " + code + ").\n" + details + error.content());
            }
            if (!error.content().isBlank()) getLogger().info("{}", error.content());
            if (output instanceof ElideExecTask.BoundedOutputStream out && !out.content().isBlank())
                getLogger().lifecycle("{}", out.content());
            return code;
        }
    }
}
