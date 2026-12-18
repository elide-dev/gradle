package dev.elide.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.InvalidUserCodeException;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.compile.JavaCompile;

import java.io.File;
import java.net.URISyntaxException;
import java.util.List;

/** Gradle integration for Elide runtime selection, compilation, and dependency installation. */
public class ElideGradlePlugin implements Plugin<Project> {
    private static final String JAVA_PLUGIN_ID = "java";
    private static final String ELIDE_EXTENSION_NAME = "elide";

    @Override
    public void apply(Project project) {
        Provider<ElideBuildConfiguration> buildConfiguration = project.getGradle().getSharedServices()
                .registerIfAbsent(
                        ElideBuildConfiguration.SERVICE_NAME,
                        ElideBuildConfiguration.class,
                        service -> {
                            service.getMaxParallelUsages().set(1);
                            service.getParameters().getRuntimeMode().set(ElideRuntimeMode.AUTO);
                            service.getParameters().getVersionSource().set(ElideVersionSource.DEFAULT);
                            service.getParameters().getRuntimeVersion().set(ElideExtension.DEFAULT_RUNTIME_VERSION);
                        });
        ElideExtension extension = project.getExtensions().create(
                ELIDE_EXTENSION_NAME, ElideExtension.class, project, buildConfiguration);
        ElideRuntimeResolution resolution = ElideRuntimeResolver.resolve(project, extension, buildConfiguration);
        ElideFormatting.configure(project, resolution);
        ElideTools.configure(project, resolution);
        ElideTesting.configure(project);
        ElideReportingPlugin.publish(project);
        ElideJavadoc.configure(project);
        ElideDependencies.configure(project);
        resolution.preparationTask().configure(task -> task.usesService(buildConfiguration));
        Provider<Boolean> mavenInstallerEnabled = mavenInstallerEnabled(project, extension);
        Provider<Boolean> installEnabled = extension.doEnableInstall
                .zip(mavenInstallerEnabled, (install, mavenInstaller) -> install || mavenInstaller);
        TaskProvider<ElideInstall> installTask = configureInstallTask(
                project, extension, resolution, installEnabled);
        // A shared manifest can be selected by more than one project. Only one installer may mutate it at a time.
        installTask.configure(task -> task.usesService(buildConfiguration));

        // Read the project DSL once after the build script. Repositories and scan metadata need
        // concrete policy values, and other plugins can realize compileJava before the DSL runs.
        var compiler = enableJavaCompiler(project, extension);
        project.afterEvaluate(ignored -> {
            if (extension.getDependencyMode().get() == ElideDependencyMode.GRADLE
                    && (extension.doEnableInstall.get() || mavenInstallerEnabled.get())) {
                throw new org.gradle.api.GradleException("dependencyMode GRADLE requires install = false; declare JVM dependencies in Gradle and use its locking and verification.");
            }
            if (extension.getBuildScan().get()) {
                ElideBuildScan.attach(project, extension, compiler);
            }
            if (mavenInstallerEnabled.get()) {
                installMavenDepsSupport(project, extension);
            }
            if (compiler.get()) {
                project.getPluginManager().withPlugin(JAVA_PLUGIN_ID, java ->
                        project.getTasks().withType(JavaCompile.class).configureEach(task -> {
                            configureJavaCompileToUseElide(task, resolution, extension);
                            addManagedPreparationDependency(task, resolution);
                            task.dependsOn(installTask);
                        }));
            }
        });
    }

    private void configureJavaCompileToUseElide(JavaCompile task, ElideRuntimeResolution resolution, ElideExtension extension) {
        var options = task.getOptions();
        options.setFork(true);
        ElideCompilerArgumentProvider arguments = task.getProject().getObjects()
                .newInstance(ElideCompilerArgumentProvider.class);
        arguments.getElideExecutable().set(resolution.executable());
        ElideTaskInputs.runtime(task, resolution);
        task.getInputs().property("elide.launcherJavaVersion", System.getProperty("java.runtime.version"));
        // Only the managed runtime is identified by this version; a PATH or explicit runtime is
        // keyed by the executable itself. Querying it unconditionally also made a version that
        // cannot be resolved fail compilation in modes that never provision it.
        task.getInputs().property("elide.runtimeVersion", resolution.source().map(selected ->
                selected == ElideRuntimeSource.MANAGED ? extension.getRuntime().getVersion() : ""));
        for (String name : List.of("CLASSPATH", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) {
            task.getInputs().property("elide.environment." + name,
                    task.getProject().getProviders().environmentVariable(name).orElse(""));
        }
        arguments.getPersistentCompiler().set(extension.getPersistentCompiler());
        arguments.getDependencyMode().set(extension.getDependencyMode());
        var compilerService = task.getProject().getGradle().getSharedServices().registerIfAbsent(
                "elideCompiler", ElideCompilerService.class, ignored -> {});
        arguments.getCompilerService().set(compilerService);
        arguments.getWorkerClasspath().from(task.getClasspath());
        task.usesService(compilerService);
        arguments.getLauncherClasspath().from(compilerLauncherFile());
        arguments.getForwardedJvmArguments().set(task.getProject().provider(() -> {
            List<String> configured = options.getForkOptions().getJvmArgs();
            return configured == null ? List.of() : List.copyOf(configured);
        }));
        options.getForkOptions().getJvmArgumentProviders().add(arguments);
        task.doFirst(new LaunchCompiler(arguments));
    }

    // Gradle 7.4 and 7.5 cannot fingerprint Java lambdas used as task actions.
    private static final class LaunchCompiler implements org.gradle.api.Action<Task> {
        private final ElideCompilerArgumentProvider arguments;

        LaunchCompiler(ElideCompilerArgumentProvider arguments) {
            this.arguments = arguments;
        }

        @Override public void execute(Task current) {
            var task = (JavaCompile) current;
            var options = task.getOptions();
            arguments.getForwardedJvmArguments().finalizeValue();
            options.getForkOptions().setJvmArgs(List.of());
            // The executable override is execution machinery. Compiler identity is fingerprinted
            // by ElideCompilerArgumentProvider; keeping this unset during snapshotting avoids
            // Gradle's blanket cache exclusion for otherwise untracked custom compilers.
            var compiler = task.getJavaCompiler().getOrNull();
            File home = compiler == null ? new File(System.getProperty("java.home"))
                    : compiler.getMetadata().getInstallationPath().getAsFile();
            options.getForkOptions().setExecutable(new File(home, "bin/" +
                    (System.getProperty("os.name").toLowerCase().startsWith("windows")
                            ? "java.exe" : "java")).getAbsolutePath());
        }
    }

    private static File compilerLauncherFile() {
        try {
            return new File(ElideJavaCompilerLauncher.class.getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI());
        } catch (URISyntaxException exception) {
            throw new IllegalStateException("Unable to locate the Elide compiler launcher", exception);
        }
    }

    private TaskProvider<ElideInstall> configureInstallTask(
            Project project,
            ElideExtension extension,
            ElideRuntimeResolution resolution,
            Provider<Boolean> installEnabled) {
        return project.getTasks().register(
                ElideTaskName.ELIDE_TASK_INSTALL,
                ElideInstall.class,
                task -> {
                    task.setGroup("Elide");
                    task.setDescription("Runs `elide install` to prepare the project for compilation.");
                    task.getElideExecutable().set(resolution.executable());
                    task.getElideArguments().set(List.of("install"));
                    task.getManifest().set(extension.getManifest());
                    var root = project.getLayout().dir(extension.getManifest().getAsFile().map(File::getParentFile));
                    task.getWorkingDirectory().set(root);
                    task.getWorkingDirectoryPath().set(root.map(dir -> dir.getAsFile().getAbsolutePath()));
                    task.getDevRootInputs().from(project.fileTree(root)
                            .include("**/*.pkl", "PklProject", "PklProject.deps.json", "pom.xml",
                                    "package.json", "package-lock.json", "aube-lock.yaml", "pyproject.toml",
                                    "requirements*.txt", ".dev/elide.lock*.bin")
                            .exclude("**/.git/**", "**/build/**", "**/.gradle/**", "**/node_modules/**",
                                    "**/.venv/**", "**/.dev/dependencies/**"));
                    task.getGeneratedDependencyRepository().set(extension.getDevRoot().dir("dependencies/m2"));
                    task.onlyIf(ignored -> installEnabled.get());
                    addManagedPreparationDependency(task, resolution);
                });
    }

    private void addManagedPreparationDependency(Task task, ElideRuntimeResolution resolution) {
        task.dependsOn(resolution.preparationTask());
    }

    private void installMavenDepsSupport(Project project, ElideExtension extension) {
        try {
            project.getRepositories().maven(repository -> {
                repository.setName("elide");
                repository.setUrl(extension.resolveLocalDepsPath().toUri());
                repository.metadataSources(sources -> {
                    sources.mavenPom();
                    sources.artifact();
                });
            });
        } catch (InvalidUserCodeException error) {
            throw new InvalidUserCodeException("Cannot register the Elide project-local Maven repository. "
                    + "If settings forbid project repositories, set elide.maven = false and declare JVM "
                    + "dependencies in Gradle, or disable strict repository mode.", error);
        }
    }

    private Provider<Boolean> mavenInstallerEnabled(Project project, ElideExtension extension) {
        Provider<Boolean> extensionEnabled = extension.doEnableInstall
                .zip(extension.doUseMavenIntegration, (install, maven) -> install && maven);
        return project.getProviders().gradleProperty("elide.builder.maven.install.enable")
                .map(Boolean::parseBoolean)
                .orElse(extensionEnabled);
    }

    static Provider<Boolean> enableJavaCompiler(Project project, ElideExtension extension) {
        return project.getProviders().gradleProperty("elide.builder.javac.enable")
                .map(Boolean::parseBoolean)
                .orElse(extension.doEnableJavaCompiler);
    }
}
