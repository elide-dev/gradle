package dev.elide.gradle;

import org.gradle.api.Project;
import org.gradle.api.Action;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.file.RegularFile;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;

import java.nio.file.Path;
import javax.inject.Inject;

/** Project settings for Elide tools. Apply dev.elide and configure the elide block. */
public class ElideExtension extends ElideToolBlocks implements ElideExtensionConfig {
    /** Also the floor for PATH runtime selection; when bumping, update the version the PATH
     *  fixture reports in RuntimeSelectionFunctionalTest, or its probe will reject the fixture. */
    static final String DEFAULT_RUNTIME_VERSION = "1.7.0-rc.1";
    private static final String DEFAULT_DEV_ROOT = ".dev";
    protected Project activeProject;
    protected boolean enableInstall = false;
    protected boolean useBuildEmbedded = false;
    protected boolean enableJavacIntegration = true;
    protected boolean enableProjectIntegration = true;
    protected boolean enableMavenIntegration = true;
    protected Property<Boolean> doEnableInstall;
    protected Property<Boolean> doEmbeddedBuild;
    protected Property<Boolean> doUseMavenIntegration;
    protected Property<Boolean> doEnableProjects;
    protected Property<Boolean> doEnableJavaCompiler;
    protected Property<ElideRuntimeMode> doRuntimeMode;
    protected Property<String> doRuntimeVersion;
    protected Property<Boolean> doResolveElideFromPath;
    protected Property<Boolean> enableDebugMode;
    protected Property<Boolean> enableVerboseMode;
    private final ElideProjectRuntimeSettings runtime;
    private ElideProject mainProject;

    void registerMainProject(Provider<Directory> directory) {
        mainProject = activeProject.getObjects().newInstance(ElideProject.class, activeProject, "", directory);
    }

    /** The project selected by elide.manifest. */
    public ElideProject getMainProject() { return mainProject; }

    /** Configure shared flags, reports and targets for the main Elide project. */
    public void mainProject(Action<? super ElideProject> action) { action.execute(mainProject); }

    /** Reference a target of the main Elide project without running discovery. */
    public TaskProvider<ElideBuild> target(String name) { return mainProject.target(name); }

    /** Configure a target of the main Elide project lazily. */
    public TaskProvider<ElideBuild> target(String name, Action<? super ElideBuild> action) {
        return mainProject.target(name, action);
    }

    /** Include a second project, by default in the subdirectory with the given name. */
    public ElideProject includeProject(String name) { return includeProject(name, ignored -> {}); }

    /** Configure a separately addressable Elide project or workspace. */
    public ElideProject includeProject(String name, Action<? super ElideProject> action) {
        var root = activeProject.getLayout().getProjectDirectory().dir(ElideTargets.checkedName(name));
        var included = activeProject.getObjects().newInstance(ElideProject.class, activeProject, name, activeProject.provider(() -> root));
        action.execute(included);
        return included;
    }

    private final Property<Boolean> persistentCompiler;
    private final Property<Boolean> buildScan;
    private final Property<ElideDependencyMode> dependencyMode;

    /** Opts into policy metadata for a build scan plugin already applied by the build. Defaults to false. */
    public Property<Boolean> getBuildScan() { return buildScan; }

    /** Reuse Elide's Bazel compiler worker during this Gradle build. */
    public Property<Boolean> getPersistentCompiler() { return persistentCompiler; }
    /** Dependency ownership. GRADLE excludes Elide installation. The default LEGACY mode permits it. */
    public Property<ElideDependencyMode> getDependencyMode() { return dependencyMode; }
    protected RegularFileProperty projectManifest;
    protected RegularFileProperty activeElideBin;
    protected DirectoryProperty activeDevRoot;
    protected RegularFileProperty activeLockfile;

    @Override
    @Deprecated
    public Property<Boolean> getEnableInstall() {
        return doEnableInstall;
    }

    @Override
    public Property<Boolean> getEnableEmbeddedBuild() {
        return doEmbeddedBuild;
    }

    @Override
    @Deprecated
    public Property<Boolean> getEnableMavenIntegration() {
        return doUseMavenIntegration;
    }

    @Override
    @Deprecated
    public Property<Boolean> getEnableJavaCompiler() {
        return doEnableJavaCompiler;
    }

    @Override
    public Property<Boolean> getEnableProjectIntegration() {
        return doEnableProjects;
    }

    @Override
    public RegularFileProperty getManifest() {
        return projectManifest;
    }

    @Override
    @Deprecated
    public Property<Boolean> getResolveElideFromPath() {
        return doResolveElideFromPath;
    }

    @Override
    public DirectoryProperty getDevRoot() {
        return activeDevRoot;
    }

    @Override
    @Deprecated
    public RegularFileProperty getElideBin() {
        return activeElideBin;
    }

    @Override
    @Deprecated
    public Property<ElideRuntimeMode> getRuntimeMode() {
        return doRuntimeMode;
    }

    @Override
    @Deprecated
    public Property<String> getRuntimeVersion() {
        return doRuntimeVersion;
    }

    @Override
    public Property<Boolean> getDebug() {
        return enableDebugMode;
    }

    @Override
    public Property<Boolean> getVerbose() {
        return enableVerboseMode;
    }

    Path resolveLocalDepsPath() {
        return activeDevRoot.getAsFile().get().toPath()
                .resolve("dependencies")
                .resolve("m2");
    }

    Provider<RegularFile> resolveLockfilePath() {
        return activeDevRoot.file("elide.lock.v2.bin");
    }

    @Inject
    public ElideExtension(
            Project project,
            ObjectFactory objects,
            Provider<ElideBuildConfiguration> buildConfiguration) {
        super(project.getTasks(), project.getLayout());
        this.activeProject = project;
        this.buildScan = objects.property(Boolean.class).convention(project.getProviders()
                .gradleProperty("elide.buildScan").map(Boolean::parseBoolean).orElse(false));
        this.persistentCompiler = objects.property(Boolean.class).convention(false);
        this.dependencyMode = objects.property(ElideDependencyMode.class).convention(ElideDependencyMode.LEGACY);
        this.doEnableInstall = objects.property(Boolean.class).convention(enableInstall);
        this.doEmbeddedBuild = objects.property(Boolean.class).convention(useBuildEmbedded);
        this.doUseMavenIntegration = objects.property(Boolean.class).convention(enableMavenIntegration);
        this.doEnableProjects = objects.property(Boolean.class).convention(enableProjectIntegration);
        this.doEnableJavaCompiler = objects.property(Boolean.class).convention(enableJavacIntegration);
        this.doRuntimeMode = objects.property(ElideRuntimeMode.class).convention(
                buildConfiguration.flatMap(service -> service.getParameters().getRuntimeMode()));
        this.doRuntimeVersion = objects.property(String.class).convention(
                ElideVersionResolver.resolve(project, buildConfiguration, DEFAULT_RUNTIME_VERSION));
        this.doResolveElideFromPath = objects.property(Boolean.class);
        this.projectManifest = objects.fileProperty()
                .convention(project.getLayout().getProjectDirectory().file("elide.pkl"));

        this.activeElideBin = objects.fileProperty();
        this.activeDevRoot = objects.directoryProperty().convention(project.getLayout().dir(
                projectManifest.getAsFile().map(file -> new java.io.File(file.getParentFile(), DEFAULT_DEV_ROOT))));

        this.enableDebugMode = objects.property(Boolean.class).convention(false);
        this.enableVerboseMode = objects.property(Boolean.class).convention(false);
        this.activeLockfile = objects.fileProperty().convention(resolveLockfilePath());
        this.runtime = new ElideProjectRuntimeSettings(doRuntimeMode, doRuntimeVersion, activeElideBin);
    }

    /** Runtime selection for this project, inherited from the settings plugin by default. */
    public ElideProjectRuntimeSettings getRuntime() {
        return runtime;
    }

    /** Overrides runtime conventions without affecting sibling projects. */
    public void runtime(Action<? super ElideProjectRuntimeSettings> action) {
        action.execute(runtime);
    }

    /** Whether compilation prepares dependencies with elide install. Disabled by default. */
    public boolean getInstall() {
        return getEnableInstall().get();
    }

    /** Opts compilation into or out of dependency installation. */
    public void setInstall(boolean value) {
        getEnableInstall().set(value);
    }

    /** Selects dependency installation from a lazy provider. */
    public void install(Provider<Boolean> value) {
        getEnableInstall().set(value);
    }

    /** Whether JavaCompile tasks use Elide. Enabled by default. */
    public boolean getCompiler() {
        return getEnableJavaCompiler().get();
    }

    /** Selects the Elide compiler or the standard Gradle Java compiler. */
    public void setCompiler(boolean value) {
        getEnableJavaCompiler().set(value);
    }

    /** Selects Java compiler integration from a lazy provider. */
    public void compiler(Provider<Boolean> value) {
        getEnableJavaCompiler().set(value);
    }

    /** Whether the installer exposes its generated Maven repository. Enabled by default. */
    public boolean getMaven() {
        return getEnableMavenIntegration().get();
    }

    /** Controls Maven integration when Elide installation is enabled. */
    public void setMaven(boolean value) {
        getEnableMavenIntegration().set(value);
    }

    /** Selects Maven integration from a lazy provider. */
    public void maven(Provider<Boolean> value) {
        getEnableMavenIntegration().set(value);
    }
}
