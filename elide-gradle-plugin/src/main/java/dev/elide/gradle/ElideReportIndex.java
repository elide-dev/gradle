package dev.elide.gradle;

import com.google.gson.Gson;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.file.ProjectLayout;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static dev.elide.gradle.ElideCheckReport.escape;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Copies explicitly selected, self-contained report trees into an offline bundle with a local HTML index. */
@DisableCachingByDefault(because = "Arbitrary runtime reports can contain source excerpts and machine-specific data.")
public abstract class ElideReportIndex extends DefaultTask {
    @Inject protected abstract ProjectLayout getLayout();
    @Inject protected abstract FileSystemOperations getFileSystemOperations();
    @Inject protected abstract ProviderFactory getProviders();

    public ElideReportIndex() {
        // File fingerprints alone cannot tell a regular file from a symlink to identical content.
        getOutputs().upToDateWhen(task -> {
            var index = (ElideReportIndex) task;
            try {
                index.validateLayout();
                for (var root : index.getReportDirectories()) checkLinks(root.toPath());
                // Gradle can ignore new files inside an output directory when deciding whether it is up to date.
                ElideReportRun.verify(index.getDestinationDirectory().get().getAsFile().toPath(),
                        index.getReportInventory().toPath());
                return true;
            } catch (IOException problem) {
                throw new UncheckedIOException(problem);
            }
        });
    }

    /** One directory per selected invocation. Its basename identifies the task in the bundle. */
    @InputFiles @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getReportDirectories();

    /** Include the selected command's embedded reports and infer the producer dependency. */
    public void from(TaskProvider<? extends ElideReportingCommand> task) {
        // Select the provider while building the graph. Disabled tasks contribute no dependencies,
        // and Gradle 7 never has to query an output of a task that did not run.
        var empty = getProviders().provider(() -> new File[0]);
        getReportDirectories().from(task.<Object>flatMap(command -> command.getReports().producesFiles()
                ? command.getEmbeddedReportDirectory() : empty));
    }

    /** Dedicated output containing index.html and complete copies of the selected reports and assets. */
    @OutputDirectory public abstract DirectoryProperty getDestinationDirectory();

    /** File ownership data kept outside the portable bundle. */
    @OutputFile public File getReportInventory() {
        return ElideReportRun.stateFile(getLayout(), getName(),
                getDestinationDirectory().get().getAsFile().toPath()).toFile();
    }

    /** Binds relative fingerprints to a task even when two tasks both emit index.html. */
    public static final class Source {
        private final File directory;

        Source(File directory) {
            this.directory = directory;
        }

        /** A selected tree, which may be empty if the invocation produced no reports. */
        @InputFiles @PathSensitive(PathSensitivity.RELATIVE)
        public List<File> getFiles() { return List.of(directory); }
    }

    /** Retains each root name and associates its own files with it for Gradle's up-to-date checks. */
    @Nested public Map<String, Source> getNamedSources() {
        var sources = new TreeMap<String, Source>();
        var reserved = new HashSet<>(Set.of("index.html"));
        for (var directory : getReportDirectories()) {
            String name = directory.getName();
            if (name.isBlank() || !reserved.add(Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT))) {
                throw new GradleException("Use distinct report directory names that do not collide with the index.");
            }
            sources.put(name, new Source(directory));
        }
        return sources;
    }

    private static void checkLinks(Path root) throws IOException {
        if (Files.notExists(root, NOFOLLOW_LINKS)) return;
        try (var invalid = Files.find(root, Integer.MAX_VALUE, (file, attrs) ->
                !attrs.isDirectory() && !attrs.isRegularFile())) {
            if (invalid.findAny().isPresent())
                throw new GradleException("Report trees cannot contain symbolic links or special files.");
        }
    }

    private void validateLayout() throws IOException {
        var roots = new ArrayList<Path>();
        var directories = new ArrayList<>(getReportDirectories().getFiles());
        directories.add(getDestinationDirectory().get().getAsFile());
        directories.add(getReportInventory());
        Path project = getLayout().getProjectDirectory().getAsFile().toPath();
        for (File location : directories) {
            Path real = location.getCanonicalFile().toPath();
            for (var previous : roots) {
                if (previous.startsWith(real) || real.startsWith(previous)) {
                    throw new GradleException("Elide report inputs, inventory and destination must not overlap.");
                }
            }
            roots.add(real);
            ElideReportRun.checkParents(project, location.toPath());
        }
    }

    /** Collect only the declared inputs. Validate the whole selection before refreshing any output. */
    @TaskAction public void assemble() throws IOException {
        validateLayout();
        Path output = getDestinationDirectory().get().getAsFile().toPath();
        Path state = getReportInventory().toPath();
        var reports = new ArrayList<Report>();
        for (var source : getNamedSources().values()) {
            Path root = source.directory.toPath();
            reports.add(new Report(root, tree(root), ElideReportManifest.read(root).orElse(null)));
        }

        var html = new StringBuilder("""
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
                <title>Elide reports</title>
                <style>
                body { font: 1rem/1.6 system-ui; max-width: 62rem; margin: 3rem auto; padding: 0 1rem;
                  overflow-wrap: anywhere; color: #172d35; background: #fff }
                section { border-top: 1px solid #cdd8dc; padding-bottom: 1.5rem }
                a { color: #145989; text-underline-offset: .2em }
                summary { cursor: pointer }
                </style></head><body><main><h1>Elide reports</h1>
                """);
        if (reports.isEmpty()) html.append("<p>No reports selected.</p>\n");
        for (var report : reports) report.render(html);
        html.append("</main></body></html>\n");

        // Stage beside the final directory so a failed copy cannot destroy a previous bundle.
        Path staged = Files.createTempDirectory(output.getParent(), ".elide-report-index-");
        try {
            for (var report : reports) report.copyTo(staged);
            Files.writeString(staged.resolve("index.html"), html);
            String inventory = new Gson().toJson(ElideReportRun.inventory(staged));
            var existing = ElideReportRun.verify(output, state);
            // Delete only entries actually checked. Never resolve paths read from the inventory.
            for (var path : existing.keySet().stream().sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(output.resolve(path));
            }
            Files.deleteIfExists(output);
            Files.move(staged, output);
            Files.createDirectories(state.getParent());
            Files.writeString(state, inventory + "\n");
        } finally {
            if (Files.exists(staged, NOFOLLOW_LINKS)) getFileSystemOperations().delete(spec -> spec.delete(staged));
        }
    }

    private static List<Path> tree(Path root) throws IOException {
        if (Files.notExists(root, NOFOLLOW_LINKS)) return List.of();
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) {
            throw new GradleException("Expected a report directory without symbolic links.");
        }
        try (var paths = Files.walk(root)) {
            var entries = new ArrayList<Path>();
            for (Path file : (Iterable<Path>) paths::iterator) {
                if (file.equals(root)) continue;
                if (!Files.isDirectory(file, NOFOLLOW_LINKS) && !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                    throw new GradleException("Report trees must contain only regular files and directories, "
                            + "without symbolic links.");
                }
                entries.add(root.relativize(file));
            }
            entries.sort(Comparator.naturalOrder());
            return entries;
        }
    }

    static String url(Path path) {
        if (path.isAbsolute()) throw new GradleException("Expected a relative report path.");
        var parts = new ArrayList<String>();
        for (Path part : path) {
            String name = part.toString();
            if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("\\")) {
                throw new GradleException("Expected a relative report path without dot segments or backslashes.");
            }
            parts.add(URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return String.join("/", parts);
    }

    private record Report(Path root, List<Path> paths, ElideReportManifest manifest) {
        void copyTo(Path output) throws IOException {
            var name = root.getFileName();
            Path destination = Files.createDirectory(output.resolve(name));
            for (var path : paths) {
                var source = root.resolve(path);
                var target = destination.resolve(path);
                if (Files.isDirectory(source, NOFOLLOW_LINKS)) Files.createDirectory(target);
                else try (var input = Files.newInputStream(source, NOFOLLOW_LINKS)) {
                    Files.copy(input, target);
                }
            }
        }

        void render(StringBuilder html) {
            html.append("<section><h2>").append(escape(root.getFileName().toString())).append("</h2>\n");
            var other = new LinkedHashSet<>(paths.stream()
                    .filter(path -> Files.isRegularFile(root.resolve(path), NOFOLLOW_LINKS)).toList());
            if (manifest != null) {
                html.append("<p>").append(escape(manifest.outcome()))
                        .append(manifest.complete() ? " · complete" : " · incomplete").append("</p>\n<ul>\n");
                for (var entry : manifest.reports()) {
                    var path = Path.of(entry.path());
                    link(html, path, entry.kind() + " · " + entry.format() + " · " + entry.path());
                    other.remove(path);
                }
                html.append("</ul>\n");
            }
            if (other.isEmpty() && (manifest == null || manifest.reports().isEmpty())) {
                html.append("<p>No report files.</p>\n");
            } else if (!other.isEmpty()) {
                if (manifest != null) html.append("<details><summary>Other files</summary>\n");
                html.append("<ul>\n");
                for (var path : other) link(html, path, path.toString().replace(File.separatorChar, '/'));
                html.append("</ul>\n");
                if (manifest != null) html.append("</details>\n");
            }
            html.append("</section>\n");
        }

        private void link(StringBuilder html, Path path, String label) {
            html.append("<li><a href=\"").append(url(root.getFileName().resolve(path)))
                    .append("\">").append(escape(label)).append("</a></li>\n");
        }
    }
}
