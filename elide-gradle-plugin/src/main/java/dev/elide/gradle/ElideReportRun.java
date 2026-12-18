package dev.elide.gradle;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import org.gradle.api.GradleException;
import org.gradle.api.file.ProjectLayout;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Prepares an empty output tree and records which files can be removed on the next invocation.
 * The inventory travels with cached analysis, using relative paths and file content only.
 */
final class ElideReportRun implements AutoCloseable {
    static final ElideReportRun NONE = new ElideReportRun(null, null, null);
    private final Path root;
    private final Path state;
    private final String selection;

    private ElideReportRun(Path root, Path state, String selection) {
        this.root = root;
        this.state = state;
        this.selection = selection;
    }

    // A task can switch destinations between invocations. Matching bytes in a different tree do not
    // establish ownership there. Only the output filename depends on the location, never its contents.
    static Path stateFile(ProjectLayout layout, String task, Path directory) {
        var build = layout.getBuildDirectory().get().getAsFile().toPath();
        var normalized = directory.toAbsolutePath().normalize();
        var key = normalized.startsWith(build) ? build.relativize(normalized) : normalized;
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(key.toString().getBytes(StandardCharsets.UTF_8));
            return build.resolve("elide/report-state").resolve(task + "-" + HexFormat.of().formatHex(digest) + ".json");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static void checkParents(Path project, Path location) {
        for (Path part = location.toAbsolutePath().normalize(); part != null; part = part.getParent()) {
            if (Files.isSymbolicLink(part)) throw new GradleException("Choose report paths without symbolic links.");
            if (project.startsWith(part)) break; // The project and any external output share this ancestor.
        }
    }

    static ElideReportRun open(Path root, Path state, boolean running, String selection, List<String> args)
            throws IOException {
        var files = verify(root, state);
        // Delete only entries that were actually checked, never a fresh walk of the directory.
        for (String path : files.keySet().stream().sorted(Comparator.reverseOrder()).toList())
            Files.delete(root.resolve(path));
        Files.deleteIfExists(state);
        if (selection == null || selection.equals("none")) {
            if (!files.isEmpty()) Files.delete(root);
            return NONE;
        }
        Files.createDirectories(root);
        if (!running) {
            // Analysis with no input publishes an empty tree, never whatever was in this directory.
            Files.createDirectories(state.getParent());
            Files.writeString(state, "{}\n");
            return NONE;
        }
        args.add("--reports-dir=" + root);
        return new ElideReportRun(root, state, selection);
    }

    static Map<String, String> verify(Path root, Path state) throws IOException {
        if (state.startsWith(root) || Files.isSymbolicLink(state) || Files.isSymbolicLink(root))
            throw new GradleException("Use a dedicated, non-symlink directory for embedded reports.");
        if (!Files.exists(root)) return Map.of();
        if (!Files.isRegularFile(state)) {
            try (var entries = Files.list(root)) {
                if (entries.findAny().isPresent()) throw unowned(root);
            }
            return Map.of();
        }
        var files = inventory(root);
        checkOwnership(root, state, files);
        return files;
    }

    private static GradleException unowned(Path root) {
        return new GradleException("Refusing to replace unrecognized or edited files in " + root
                + ". Choose an empty, dedicated output directory or move those files aside.");
    }

    static void checkOwnership(Path root, Path state, Map<String, String> files) throws IOException {
        if (files.isEmpty()) return;
        if (!Files.isRegularFile(state, LinkOption.NOFOLLOW_LINKS)) throw unowned(root);
        var owned = new HashMap<String, String>();
        try (var input = Files.newBufferedReader(state)) {
            JsonParser.parseReader(input).getAsJsonObject().entrySet().forEach(entry ->
                    owned.put(entry.getKey(), entry.getValue().getAsString()));
        } catch (RuntimeException invalid) {
            throw unowned(root);
        }
        if (!owned.entrySet().containsAll(files.entrySet())) throw unowned(root);
    }

    static Map<String, String> inventory(Path root) throws IOException {
        var files = new TreeMap<String, String>();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new GradleException("Expected a dedicated Elide report directory at " + root);
        try (var paths = Files.walk(root)) {
            for (var path : (Iterable<Path>) paths::iterator) {
                if (path.equals(root)) continue;
                boolean directory = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
                if (!directory && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    throw new GradleException("Elide reports cannot contain symlinks or special files.");
                String relative = root.relativize(path).toString().replace(java.io.File.separatorChar, '/');
                files.put(relative, directory ? "directory" : ElideDownloader.sha256(path));
            }
        }
        return files;
    }

    @Override public void close() throws IOException {
        if (root == null) return;
        var files = inventory(root);
        Files.createDirectories(state.getParent());
        Files.writeString(state, new Gson().toJson(files) + "\n");
        if (files.entrySet().stream().noneMatch(entry -> !entry.getValue().equals("directory")
                && !entry.getKey().equals("reports.json"))) {
            throw new GradleException("Elide produced no embedded reports in " + root
                    + ". Use a runtime supporting --reports and --reports-dir or remove the report selection.");
        }
        var index = ElideReportManifest.read(root);
        if (index.isEmpty()) return; // A stable layout without a manifest is also supported.
        var manifest = index.get();
        if (!manifest.complete()) throw new GradleException("Incomplete Elide report set in " + root);
        if (manifest.reports().isEmpty()) throw new GradleException("Empty Elide report index in " + root);
        if (!selection.equals("all")) {
            var missing = new LinkedHashSet<>(List.of(selection.split(",")));
            manifest.reports().forEach(entry -> missing.remove(entry.format()));
            if (!missing.isEmpty()) throw new GradleException("Missing requested Elide report formats "
                    + missing + " in " + root);
        }
    }
}
