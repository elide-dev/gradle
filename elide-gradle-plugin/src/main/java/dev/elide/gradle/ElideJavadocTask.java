package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SkipWhenEmpty;
import org.gradle.api.tasks.TaskAction;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs Elide's Javadoc tool on Java sources, with the standard doclet by default.
 * The generated tree has a separate owner from Gradle's javadoc and javadocJar tasks.
 * Remote links and arbitrary doclets can read external state, so these runs always execute.
 */
@CacheableTask
public abstract class ElideJavadocTask extends ElideCommand implements ElideOfflineMode {
    static final String ELIDE_DOCLET = "dev.elide.doclet.ElideDoclet";

    /** Java sources to document. Defaults to the main source set. */
    @InputFiles @SkipWhenEmpty @IgnoreEmptyDirectories @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSources();

    /** Source resources such as external snippets, package pages and doc-files. */
    @InputFiles @IgnoreEmptyDirectories @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getAdditionalInputs();

    /** Classpath used for resolving types and references. */
    @Classpath
    public abstract ConfigurableFileCollection getClasspath();

    /** Java API release. Defaults to compileJava's release or the project's source compatibility. */
    @Input
    public abstract Property<Integer> getRelease();

    /** Fully qualified custom doclet class. Leave unset for standard Javadoc. */
    @Input @Optional
    public abstract Property<String> getDoclet();

    /** Doclet implementation and dependencies, separate from the project classpath. */
    @Classpath
    public abstract ConfigurableFileCollection getDocletPath();

    /** Built-in theme or absolute theme file path for the Elide doclet. */
    @Input @Optional
    public abstract Property<String> getTheme();

    /** External Javadoc sites to link with the standard -link option. */
    @Input
    public abstract ListProperty<String> getLinks();

    /** Offline mode only blocks execution when network access would be required. */
    @Override @Internal public boolean isOfflineMode() { return ElideOfflineMode.super.isOfflineMode(); }

    /** Exclusive output tree. Defaults to build/docs/elideJavadoc. */
    @OutputDirectory
    public abstract DirectoryProperty getDestinationDirectory();

    @Inject protected abstract FileSystemOperations getFileSystemOperations();

    public ElideJavadocTask() {
        getLinks().convention(List.of());
        getOutputs().doNotCacheIf("Doclets and external links can read untracked data",
                task -> ((ElideJavadocTask) task).hasExternalInputs());
        getOutputs().upToDateWhen(task -> !((ElideJavadocTask) task).hasExternalInputs());
    }

    private boolean hasExternalInputs() {
        return getDoclet().isPresent() || !getLinks().get().isEmpty();
    }

    /** Generate into a staging directory, then replace the output only after Javadoc succeeds. */
    @TaskAction
    public void generate() throws IOException {
        if (isOfflineMode() && !getLinks().get().isEmpty()) {
            throw new GradleException("External Javadoc links require network access. Clear links for --offline.");
        }
        if (getDoclet().isPresent() == getDocletPath().isEmpty()) {
            throw new GradleException("Configure both doclet and docletPath for a custom Javadoc doclet.");
        }
        var working = getTemporaryDir();
        var staged = new File(working, "site");
        var destination = getDestinationDirectory().get().getAsFile().toPath().toAbsolutePath().normalize();
        if (working.toPath().startsWith(destination)
                || getSources().getFiles().stream().anyMatch(file -> file.toPath().startsWith(destination))) {
            throw new GradleException("Javadoc destination must be a dedicated directory outside source files.");
        }
        getFileSystemOperations().delete(spec -> spec.delete(staged));
        // Explicitly select the standard launcher. Otherwise Elide 1.7.0-rc.1 can inject
        // a second -doclet when the selected doclet receives its own --theme argument.
        var args = new ArrayList<>(List.of("javadoc", "--theme", "default", "--",
                "-locale", "en", "-quiet", "-encoding", "UTF-8",
                "-d", staged.getAbsolutePath(), "--release", getRelease().get().toString()));
        if (!getClasspath().isEmpty()) args.addAll(List.of("-classpath", getClasspath().getAsPath()));
        if (getDoclet().isPresent()) {
            args.addAll(List.of("-doclet", getDoclet().get(), "-docletpath", getDocletPath().getAsPath()));
        }
        boolean elide = ELIDE_DOCLET.equals(getDoclet().getOrNull());
        if (elide || !getDoclet().isPresent()) args.add("-notimestamp");
        if (elide) args.addAll(List.of("--signature-formatter", "none"));
        if (getTheme().isPresent()) {
            if (!elide) throw new GradleException("The theme option requires the Elide doclet.");
            args.addAll(List.of("--theme", getTheme().get()));
        }
        for (String link : getLinks().get()) args.addAll(List.of("-link", link));
        getSources().getFiles().stream().map(File::getAbsolutePath).sorted().forEach(args::add);
        invoke(args, null, false);
        if (!staged.isDirectory()) throw new GradleException("Javadoc did not generate a documentation directory.");
        getFileSystemOperations().sync(spec -> spec.from(staged).into(destination));
    }
}
