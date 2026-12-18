package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.options.Option;
import org.gradle.process.ExecOperations;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Installs dependencies in the directory containing the selected Elide manifest. */
@DisableCachingByDefault(because = "Installation can update lockfiles and link project files to machine-local caches.")
public abstract class ElideInstall extends ElideExecTask implements ElideOfflineMode {
    private static final Set<String> CLASSIFIERS = Set.of("sources", "docs", "indexes");
    private static final Set<String> ECOSYSTEMS = Set.of("maven", "npm", "pypi");

    /** Defaults to a normal Maven install, with no refresh or Android SDK updates. */
    @Inject
    public ElideInstall(ExecOperations execOperations) {
        super(execOperations);
        getFrozen().convention(false);
        getDirect().convention(false);
        getWorkspace().convention(false);
        getFresh().convention(false);
        getUpdateAndroidLock().convention(false);
        getOutputs().upToDateWhen(task -> {
            var install = (ElideInstall) task;
            // Additional ecosystems can write outside the declared Maven repository.
            return !install.getFresh().get() && !install.getUpdateAndroidLock().get()
                    && !install.getWorkspace().get() && Set.of("maven").containsAll(install.getEcosystems().get());
        });
    }

    /** Checks the existing Maven lock instead of pinning a new dependency graph. */
    @Input @Option(option = "frozen", description = "Require an up-to-date Maven lockfile.")
    public abstract Property<Boolean> getFrozen();

    /** Copies artifacts into the project instead of linking them to the shared cache. */
    @Input @Option(option = "direct", description = "Copy downloaded artifacts into the project.")
    public abstract Property<Boolean> getDirect();

    /** Installs all declared ecosystems supported by this runtime. Mutually exclusive with ecosystems. */
    @Input @Option(option = "workspace", description = "Install every declared ecosystem.")
    public abstract Property<Boolean> getWorkspace();

    /** Ecosystems to install. Select maven, npm or pypi. An empty set uses Elide's Maven default. */
    @Input public abstract SetProperty<String> getEcosystems();

    /** Additional Maven artifacts to fetch. Select sources, docs or indexes. */
    @Input public abstract SetProperty<String> getClassifiers();

    /** Explicitly refreshes the dependency graph and cached downloads. Incompatible with frozen. */
    @Input @Option(option = "fresh", description = "Resolve again and refresh the download cache.")
    public abstract Property<Boolean> getFresh();

    /** Explicitly requests an Android SDK lock update. This does not accept SDK licenses. */
    @Input @Option(option = "update-android-lock", description = "Re-resolve locked Android SDK components.")
    public abstract Property<Boolean> getUpdateAndroidLock();

    /** Offline mode only blocks execution when network access would be required. */
    @Override @Internal public boolean isOfflineMode() { return ElideOfflineMode.super.isOfflineMode(); }

    @Override
    protected List<String> executionArguments() {
        var manifest = getManifest().get().getAsFile().toPath();
        var root = getWorkingDirectory().get().getAsFile().toPath();
        if (!manifest.equals(root.resolve("elide.pkl")) || !Files.isRegularFile(manifest)) {
            throw new GradleException("elideInstall requires an existing elide.pkl. "
                    + "Set elide.manifest to the project's elide.pkl, for example nested/elide.pkl. "
                    + "Elide selects a directory and cannot select an arbitrary manifest filename.");
        }
        if (!getGeneratedDependencyRepository().get().getAsFile().toPath().equals(root.resolve(".dev/dependencies/m2"))) {
            throw new GradleException("Remove the devRoot override. Elide writes .dev beside the selected elide.pkl.");
        }
        if (isOfflineMode()) {
            throw new GradleException("elideInstall cannot run with --offline. Even a frozen install can download "
                    + "missing files. Run elideInstall online first or disable installation and use Gradle dependencies.");
        }
        if (getFrozen().get() && (getFresh().get() || getUpdateAndroidLock().get())) {
            throw new GradleException("Use a separate non-frozen invocation for --fresh or --update-android-lock.");
        }
        var ecosystems = getEcosystems().get();
        if (getWorkspace().get() && !ecosystems.isEmpty()) {
            throw new GradleException("Choose workspace or an explicit set of ecosystems.");
        }
        if (!ECOSYSTEMS.containsAll(ecosystems)) {
            throw new GradleException("Supported ecosystems are maven, npm and pypi.");
        }
        if (!CLASSIFIERS.containsAll(getClassifiers().get())) {
            throw new GradleException("Supported Maven classifiers are sources, docs and indexes.");
        }
        var arguments = new ArrayList<>(super.executionArguments());
        if (getFrozen().get()) arguments.add("--frozen");
        if (getDirect().get()) arguments.add("--direct");
        if (getFresh().get()) arguments.add("--fresh");
        if (getUpdateAndroidLock().get()) arguments.add("--update");
        if (getWorkspace().get()) arguments.add("--workspace");
        if (!ecosystems.isEmpty()) {
            arguments.add("--ecosystems=" + String.join(",", ecosystems.stream().sorted().toList()));
        }
        getClassifiers().get().stream().sorted().forEach(value -> arguments.add("--with=" + value));
        return arguments;
    }
}
