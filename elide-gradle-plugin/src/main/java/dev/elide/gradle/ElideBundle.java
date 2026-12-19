package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.file.ProjectLayout;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.LocalState;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;

/** Bundles a JavaScript or TypeScript entry file directly, without requiring an Elide manifest. */
@DisableCachingByDefault(because = "The bundler discovers transitive imports, package metadata and assets at runtime.")
public abstract class ElideBundle extends ElideTool {
    /** Starts in application mode. Elide controls minification unless explicitly set. */
    public ElideBundle() {
        getLibrary().convention(false);
        getTypes().convention(false);
        getClosedInputs().convention(false);
    }

    /** Additional source files, package metadata, dependencies and assets read by the bundler. */
    @InputFiles @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getBundleInputs();

    /** Opt in to local up-to-date checks when all inputs are declared and no ambient state is used. */
    @Input public abstract Property<Boolean> getClosedInputs();

    /** Records exactly which files this task may replace on a subsequent successful build. */
    @LocalState public File getBundleState() { return new File(getTemporaryDir(), "bundle-files.properties"); }

    @Inject protected abstract ProjectLayout getLayout();
    @Inject protected abstract FileSystemOperations getFileSystemOperations();

    @Override boolean canReuseOutputs() {
        if (!getClosedInputs().get() || getBundleInputs().isEmpty() || !getBundleDirectory().isPresent()) return false;
        // Gradle ignores newly added files inside an output directory. Do not let those reach consumers.
        try {
            Path output = getBundleDirectory().get().getAsFile().toPath();
            if (!Files.isDirectory(output) || Files.isSymbolicLink(output)) return false;
            var previous = previousOutputs();
            try (var paths = Files.walk(output)) {
                return paths.allMatch(file -> !Files.isSymbolicLink(file)
                        && previous.containsKey(output.relativize(file).toString()));
            }
        } catch (IOException e) {
            throw new GradleException("Cannot verify the contents of the bundle directory.", e);
        }
    }

    /** Module format, one of esm, cjs or iife. Elide defaults to esm. */
    @Input @Optional public abstract Property<String> getFormat();

    /** Import resolution target, one of browser, node or neutral. */
    @Input @Optional public abstract Property<String> getPlatform();

    /** Source map mode, one of none, external, inline or hidden. */
    @Input @Optional public abstract Property<String> getSourceMap();

    /** Explicitly enables or disables minification. By default Elide minifies applications only. */
    @Input @Optional public abstract Property<Boolean> getMinify();

    /** Enables library mode. */
    @Input public abstract Property<Boolean> getLibrary();

    /** Emits TypeScript declaration files for a library. */
    @Input public abstract Property<Boolean> getTypes();

    /** Import specifiers that should remain external. A trailing slash and star match subpaths. */
    @Input public abstract ListProperty<String> getExternal();

    /** Global expressions mapped to JavaScript source. Quote string literals in the source value. */
    @Input public abstract MapProperty<String, String> getDefines();

    @Override
    void appendOptions(List<String> args) {
        if (!getEntryFile().isPresent() || !getBundleDirectory().isPresent()) {
            throw new GradleException("Set entryFile and bundleDirectory to bundle an entry file.");
        }
        if (getClosedInputs().get() && getBundleInputs().isEmpty()) {
            throw new GradleException("Declare all bundleInputs before enabling closedInputs.");
        }
        boolean library = getLibrary().get() || getArguments().get().contains("--lib");
        if (getTypes().get() && !library) {
            throw new GradleException("TypeScript declaration output requires library = true.");
        }
        if (library && "iife".equals(getFormat().getOrNull())
                && getArguments().get().stream().noneMatch(a -> a.equals("--name") || a.startsWith("--name="))) {
            throw new GradleException("An iife library requires a global name. Add arguments.add(\"--name=MyLibrary\").");
        }
        if (getLibrary().get()) args.add("--lib");
        choice(args, "format", getFormat(), List.of("esm", "cjs", "iife"));
        choice(args, "platform", getPlatform(), List.of("browser", "node", "neutral"));
        choice(args, "sourcemap", getSourceMap(), List.of("none", "external", "inline", "hidden"));
        if (getMinify().isPresent()) args.add(getMinify().get() ? "--minify" : "--no-minify");
        if (getTypes().get()) args.add("--types");
        for (String specifier : getExternal().get()) {
            if (specifier.isBlank()) throw new GradleException("External import specifiers cannot be blank.");
            args.add("--external=" + specifier);
        }
        new TreeMap<>(getDefines().get()).forEach((expression, source) -> {
            if (expression.isBlank() || expression.contains("=") || source.isBlank()) {
                throw new GradleException("Each define needs a non-empty expression without '=' and JavaScript source.");
            }
            args.add("--define=" + expression + "=" + source);
        });
    }

    private Path destination() throws IOException {
        Path build = getLayout().getBuildDirectory().get().getAsFile().getCanonicalFile().toPath();
        File directory = getBundleDirectory().get().getAsFile();
        Path output = directory.getCanonicalFile().toPath();
        Path temp = getTemporaryDir().getCanonicalFile().toPath();
        if (!output.startsWith(build) || output.equals(build) || Files.isSymbolicLink(directory.toPath())
                || !temp.startsWith(build) || output.startsWith(temp) || temp.startsWith(output)
                || getWorkingDirectory().get().getAsFile().getCanonicalFile().toPath().startsWith(output)
                || getEntryFile().get().getAsFile().getCanonicalFile().toPath().startsWith(output)
                || (getOutputFile().isPresent()
                    && getOutputFile().get().getAsFile().getCanonicalFile().toPath().startsWith(output))) {
            throw new GradleException("Use a dedicated bundleDirectory under the build directory, separate from "
                    + "the entry file, command output and temporary files.");
        }
        return output;
    }

    private Properties previousOutputs() throws IOException {
        Path state = getBundleState().toPath();
        var previous = new Properties();
        if (Files.isRegularFile(state)) {
            try (var stream = Files.newInputStream(state)) { previous.load(stream); }
        }
        return previous;
    }

    @Override
    void executeCommand(List<String> args) throws IOException {
        Path output = destination();
        Path staging = Files.createTempDirectory(getTemporaryDir().toPath(), "bundle-");
        var files = getFileSystemOperations();
        try {
            args.add(1, "--outdir=" + staging);
            super.executeCommand(args);
            var generated = inventory(staging);
            if (generated.values().stream().allMatch("directory"::equals)) {
                throw new GradleException("Elide did not produce any bundle files.");
            }
            // A previous build can leave chunks that are no longer reachable. Only remove our own files.
            var previous = previousOutputs();
            var current = inventory(output);
            if (!current.isEmpty() && (!output.toString().equals(previous.getProperty(""))
                    || !previous.entrySet().containsAll(current.entrySet()))) {
                throw new GradleException("Found unrecognized or edited files in " + output
                        + ". Move them aside or configure a dedicated empty bundleDirectory.");
            }
            files.sync(spec -> spec.from(staging).into(output));
            generated.setProperty("", output.toString());
            try (var stream = Files.newOutputStream(getBundleState().toPath())) { generated.store(stream, null); }
            getLogger().lifecycle("Published bundle to {}", output);
        } finally {
            files.delete(spec -> spec.delete(staging));
        }
    }

    private static Properties inventory(Path root) throws IOException {
        var result = new Properties();
        if (Files.exists(root)) {
            try (var paths = Files.walk(root)) {
                for (Path file : (Iterable<Path>) paths::iterator) {
                    if (file.equals(root)) continue;
                    if (Files.isSymbolicLink(file) || (!Files.isDirectory(file) && !Files.isRegularFile(file))) {
                        throw new GradleException("Unsupported file in bundle directory: " + file);
                    }
                    result.setProperty(root.relativize(file).toString(),
                            Files.isDirectory(file) ? "directory" : ElideDownloader.sha256(file));
                }
            }
        }
        return result;
    }

    private static void choice(List<String> args, String flag, Property<String> value, List<String> allowed) {
        if (!value.isPresent()) return;
        if (!allowed.contains(value.get())) {
            throw new GradleException("Expected one of " + String.join(", ", allowed) + " for --" + flag + ".");
        }
        args.add("--" + flag + "=" + value.get());
    }
}
