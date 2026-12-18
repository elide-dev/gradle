package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.file.ProjectLayout;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;

/**
 * Builds a self-contained static site offline, in a private project under the task's temporary directory.
 * The generated manifest and Elide's project state never enter the published site.
 */
@CacheableTask
public abstract class ElideStaticSite extends ElideCommand {
    /** Directory containing Markdown, HTML, scripts, styles and other public assets. */
    @InputDirectory @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getSources();

    /** Dedicated destination under the Gradle build directory. */
    @Internal public abstract DirectoryProperty getDestinationDirectory();

    /** Optional production host name without a URL scheme. */
    @Input @Optional public abstract Property<String> getDomain();

    /** Site mount path, starting and ending with a slash. */
    @Input public abstract Property<String> getPrefix();

    /** Scripts to include on each page, relative to the source directory. */
    @Input public abstract ListProperty<String> getScripts();

    /** Stylesheets to include on each page, relative to the source directory. */
    @Input public abstract ListProperty<String> getStylesheets();

    /** Rewrite relative Markdown links when rendering pages. */
    @Input public abstract Property<Boolean> getRewriteLinks();

    @Inject protected abstract FileSystemOperations getFileSystemOperations();
    @Inject protected abstract ProjectLayout getLayout();

    /** Validates the output location before Gradle creates it or restores the site's cached files. */
    @OutputDirectory
    public File getPublishedSite() throws IOException {
        Path build = getLayout().getBuildDirectory().get().getAsFile().getCanonicalFile().toPath();
        Path output = getDestinationDirectory().get().getAsFile().getCanonicalFile().toPath();
        Path sources = getSources().get().getAsFile().getCanonicalFile().toPath();
        Path temp = getTemporaryDir().getCanonicalFile().toPath();
        if (!output.startsWith(build) || output.equals(build) || overlaps(output, sources)
                || overlaps(temp, sources) || overlaps(temp, output) || !temp.startsWith(build)) {
            throw new GradleException("Use a dedicated site destination under the build directory, "
                    + "separate from the site sources and task temporary directory.");
        }
        return output.toFile();
    }

    private static boolean overlaps(Path left, Path right) {
        return left.startsWith(right) || right.startsWith(left);
    }

    /** Stages the source tree, runs Elide once and synchronizes the successful site into its destination. */
    @TaskAction public void generate() throws IOException {
        Path source = getSources().get().getAsFile().toPath();
        File destination = getPublishedSite();
        String manifest = manifest(source);
        Path working = Files.createTempDirectory(getTemporaryDir().toPath(), "static-site-");
        var files = getFileSystemOperations();
        try {
            Path site = Files.createDirectory(working.resolve("site"));
            try (var paths = Files.walk(source)) {
                for (var path : (Iterable<Path>) paths::iterator) {
                    if (Files.isSymbolicLink(path)) throw new GradleException("Site source is a symbolic link: " + path);
                    Path target = site.resolve(source.relativize(path));
                    if (Files.isDirectory(path)) Files.createDirectories(target);
                    else Files.copy(path, target);
                }
            }
            Files.writeString(working.resolve("elide.pkl"), manifest);
            buildSite(working);
            Path built = working.resolve(".dev/sites/site");
            if (!Files.isDirectory(built)) throw new GradleException("Elide did not produce a static site.");
            files.sync(spec -> spec.from(built).into(destination));
        } finally {
            files.delete(spec -> spec.delete(working));
        }
    }

    static String validatePrefix(String prefix) {
        if (!prefix.matches("/([a-zA-Z0-9_.~-]+/)*") || prefix.contains("/../") || prefix.contains("/./")) {
            throw new GradleException("Site prefix must be a URL path starting and ending with '/', such as '/docs/'.");
        }
        return prefix;
    }

    private String manifest(Path source) {
        String prefix = validatePrefix(getPrefix().get());
        String domain = getDomain().getOrElse("");
        if (!domain.isEmpty() && !domain.matches("[a-zA-Z0-9][a-zA-Z0-9.-]*")) {
            throw new GradleException("Site domain must be a hostname such as example.com.");
        }
        return """
                amends "elide:project.pkl"
                import "elide:Web.pkl" as Web
                name = "gradle-site"
                artifacts {
                  ["site"] = new Web.StaticSite {
                    srcs = "site"
                    domain = %s
                    prefix = "%s"
                    scripts { %s }
                    stylesheets { %s }
                    rewriteLinks = %s
                  }
                }
                """.formatted(domain.isEmpty() ? "null" : "\"" + domain + "\"", prefix,
                        assets(source, getScripts().get()), assets(source, getStylesheets().get()), getRewriteLinks().get());
    }

    private static String assets(Path source, List<String> paths) {
        return String.join("; ", paths.stream().map(path -> {
            // Pkl interpolation starts with a backslash. Accept only plain relative URL paths.
            if (!path.matches("[\\p{L}\\p{N} _./@+~-]+") || path.startsWith("/")
                    || List.of(path.split("/")).contains("..") || !Files.isRegularFile(source.resolve(path))) {
                throw new GradleException("Expected an existing site asset relative to the source directory: " + path);
            }
            return "\"" + path + "\"";
        }).toList());
    }

    private void buildSite(Path working) throws IOException {
        var policy = ElideExecTask.RedactionPolicy.create();
        var out = new ElideExecTask.BoundedOutputStream(policy);
        var err = new ElideExecTask.BoundedOutputStream(policy);
        // Avoid ambient PUBLIC_* or VITE_* variables appearing in the output of bundled scripts.
        var environment = new HashMap<String, String>();
        for (String key : List.of("PATH", "SystemRoot", "WINDIR", "PATHEXT", "ComSpec")) {
            String value = System.getenv(key);
            if (value != null) environment.put(key, value);
        }
        String home = Files.createDirectory(working.resolve("home")).toString();
        for (String key : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA",
                "XDG_CACHE_HOME", "XDG_CONFIG_HOME", "XDG_DATA_HOME")) environment.put(key, home);
        String tmp = Files.createDirectory(working.resolve("tmp")).toString();
        for (String key : List.of("TMP", "TEMP", "TMPDIR")) environment.put(key, tmp);
        int exit = getExecOperations().exec(spec -> {
            spec.executable(getElideExecutable().get().getAsFile());
            spec.workingDir(working);
            spec.setEnvironment(environment);
            spec.args("--ignore-version", "--no-env", "--no-properties", "--no-color", "--no-otel",
                    "build", "--offline", "--no-cache", "--workers=1");
            spec.setStandardOutput(out);
            spec.setErrorOutput(err);
            spec.setIgnoreExitValue(true);
        }).getExitValue();
        if (exit != 0) throw new GradleException("Elide static site build failed (exit code " + exit + ").\n"
                + out.content() + err.content());
        getLogger().info("{}{}", out.content(), err.content());
    }
}
