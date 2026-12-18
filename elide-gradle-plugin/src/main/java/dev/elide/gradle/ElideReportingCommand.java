package dev.elide.gradle;

import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.ProjectLayout;
import org.gradle.api.tasks.*;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Commands supporting native reports in addition to their ordinary machine-readable results. */
@DisableCachingByDefault(because = "Each command defines its own reuse and reporting policy.")
public abstract class ElideReportingCommand extends ElideCommand {
    @Inject protected abstract ProjectLayout getReportLayout();

    /** Per-invocation format and output choices. Unset by default for compatibility with older runtimes. */
    @Nested public abstract ElideReports getReports();

    /** Select embedded formats without changing the primary Gradle result stream. */
    public void reports(Action<? super ElideReports> action) { action.execute(getReports()); }

    /** Task-produced directory for downstream providers. Absent when no embedded formats are requested. */
    @Optional @OutputDirectory public abstract DirectoryProperty getEmbeddedReportDirectory();

    /** Override the task's configured selection. */
    @Option(option = "reports", description = "Request native reports: none, all, or a comma-separated format list.")
    public void selectReports(String formats) { getReports().getFormats().set(formats); }

    /** Redirect native reports to a dedicated directory, relative to the project for relative paths. */
    @Option(option = "reports-dir", description = "Set the dedicated native report directory for this task.")
    public void selectReportDirectory(String directory) {
        if (directory.isBlank()) throw new GradleException("Specify a dedicated directory for --reports-dir.");
        getReports().getOutputDirectory().set(getReportLayout().getProjectDirectory().dir(directory));
    }

    /** Checksums of files owned by the task, kept outside the portable report tree. */
    @Optional @OutputFile public File getEmbeddedReportInventory() {
        return getReports().producesFiles() ? inventory().toFile() : null;
    }

    private Path inventory() {
        return ElideReportRun.stateFile(getReportLayout(), getName(),
                getReports().getOutputDirectory().get().getAsFile().toPath());
    }

    private Path destination() throws IOException {
        var path = getReports().getOutputDirectory().get().getAsFile().toPath().toAbsolutePath().normalize();
        var root = path.toFile().getCanonicalFile().toPath();
        var primary = new java.util.ArrayList<File>();
        primary.add(inventory().toFile());
        primary.add(getTemporaryDir());
        if (this instanceof ElideAnalysis analysis) {
            primary.add(analysis.getReportFile().get().getAsFile());
            primary.addAll(analysis.getSources().getFiles());
            primary.addAll(analysis.getConfigurationFiles().getFiles());
        }
        if (this instanceof ElideBuild build) {
            primary.add(build.getProgressFile().get().getAsFile());
            primary.addAll(build.getArtifacts().getFiles());
        }
        if (this instanceof ElideTest suite) {
            primary.add(suite.getReportDirectory().get().getAsFile());
            primary.add(suite.getBinaryResultsDirectory().get().getAsFile());
        }
        for (var file : primary) {
            Path other = file.getCanonicalFile().toPath();
            if (root.startsWith(other) || other.startsWith(root))
                throw new GradleException("Use an embedded report directory separate from task inputs and other outputs.");
        }
        Path project = getReportLayout().getProjectDirectory().getAsFile().toPath();
        ElideReportRun.checkParents(project, path);
        ElideReportRun.checkParents(project, inventory());
        return path;
    }

    // Up-to-date and cache restore decisions precede task actions. Gradle can otherwise replace
    // local edits or accept a symlink whose target hashes to the previous report contents.
    final boolean canReuseReports() {
        if (!getReports().producesFiles()) return !Files.exists(inventory());
        try {
            ElideReportRun.verify(destination(), inventory());
            return true;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    final ElideReportRun prepareReports(String command, boolean coverage, boolean running, List<String> args)
            throws IOException {
        var settings = getReports();
        settings.validate(command, coverage);
        var selection = settings.getSelection();
        if (selection != null) args.add("--reports=" + selection);
        if (!settings.producesFiles() && !Files.exists(inventory())) return ElideReportRun.NONE;
        return ElideReportRun.open(destination(), inventory(), running, selection, args);
    }
}
