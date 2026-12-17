package dev.elide.gradle;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsPluginFunctionalTest {
    @TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER)
    Path temporaryDirectory;

    @Test
    void settingsPluginSupportsCleanKotlinDsl() throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("settings-dsl");
        Files.createDirectories(projectDirectory);
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins {
                    id("dev.elide.settings")
                }

                elide {
                    runtime {
                        mode = ElideRuntimeMode.MANAGED
                        version = "1.5.1+20260903"
                    }
                }

                check(elide.runtime.mode == ElideRuntimeMode.MANAGED)
                check(elide.runtime.version == "1.5.1+20260903")
                check(dependencyResolutionManagement.repositories.named("elide").get().name == "elide")
                rootProject.name = "settings-dsl"
                """);

        BuildResult result = configuredRunner(projectDirectory)
                .withArguments("help", "--stacktrace")
                .build();

        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"), result.getOutput());
    }

    @Test
    void optedInProjectInheritsSettingsWhileSiblingRemainsUntouched() throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("multi-project");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.createDirectories(projectDirectory.resolve("plain"));
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins {
                    id("dev.elide.settings")
                }

                elide {
                    runtime {
                        mode = ElideRuntimeMode.MANAGED
                        version = "settings-version"
                    }
                }

                include("app", "plain")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins {
                    base
                    id("dev.elide")
                }

                elide {
                    install = true
                    compiler = false
                }

                tasks.register("printElideConfiguration") {
                    doLast {
                        println("ELIDE_MODE=${elide.runtimeMode.get()}")
                        println("ELIDE_VERSION=${elide.runtimeVersion.get()}")
                        println("ELIDE_INSTALL=${elide.install}")
                    }
                }
                """);
        Files.writeString(projectDirectory.resolve("plain/build.gradle.kts"), """
                plugins { base }
                check(extensions.findByName("elide") == null)
                """);

        BuildResult result = configuredRunner(projectDirectory)
                .withArguments(":app:printElideConfiguration", ":plain:tasks", "--stacktrace")
                .build();

        assertTrue(result.getOutput().contains("ELIDE_MODE=MANAGED"), result.getOutput());
        assertTrue(result.getOutput().contains("ELIDE_VERSION=settings-version"), result.getOutput());
        assertTrue(result.getOutput().contains("ELIDE_INSTALL=true"), result.getOutput());
        assertFalse(result.getOutput().contains("elideInstall"), result.getOutput());
    }

    @Test
    void optedInProjectResolvesRuntimeVersionFromCatalog() throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("catalog-version");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.createDirectories(projectDirectory.resolve("gradle"));
        Files.writeString(projectDirectory.resolve("gradle/libs.versions.toml"), """
                [versions]
                elide = "catalog-version"
                """);
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins {
                    id("dev.elide.settings")
                }

                elide {
                    runtime {
                        mode = ElideRuntimeMode.MANAGED
                        versionFrom("libs", "elide")
                    }
                }

                include("app")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins {
                    base
                    id("dev.elide")
                }

                elide { compiler = false }

                tasks.register("printElideVersion") {
                    doLast { println("ELIDE_VERSION=${elide.runtimeVersion.get()}") }
                }
                """);

        BuildResult result = configuredRunner(projectDirectory)
                .withArguments(":app:printElideVersion", "--stacktrace")
                .build();

        assertTrue(result.getOutput().contains("ELIDE_VERSION=catalog-version"), result.getOutput());
    }

    @Test
    void managedRuntimeRejectsADynamicVersionFromCatalog() throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("catalog-dynamic-version");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.createDirectories(projectDirectory.resolve("gradle"));
        Files.writeString(projectDirectory.resolve("gradle/libs.versions.toml"), """
                [versions]
                elide = "1.5.+"
                """);
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins {
                    id("dev.elide.settings")
                }

                elide {
                    runtime {
                        mode = ElideRuntimeMode.MANAGED
                        versionFrom("libs", "elide")
                    }
                }

                include("app")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins {
                    id("dev.elide")
                }

                elide { compiler = false }

                tasks.register("verifyManagedRuntime") {
                    dependsOn("prepareElideRuntime")
                }
                """);

        BuildResult result = configuredRunner(projectDirectory)
                .withArguments(":app:prepareElideRuntime", "--stacktrace")
                .buildAndFail();

        assertTrue(result.getOutput().contains("concrete version"), result.getOutput());
        assertTrue(result.getOutput().contains("1.5.+"), result.getOutput());
    }

    @Test
    void missingVersionCatalogReportsRequestedCatalogAndProject() throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("missing-catalog");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                plugins { id("dev.elide.settings") }
                elide { runtime { versionFrom("missing", "elide") } }
                include("app")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins { id("dev.elide") }
                tasks.register("resolveElideVersion") {
                    doLast { println(elide.runtime.version) }
                }
                """);

        BuildResult result = configuredRunner(projectDirectory)
                .withArguments(":app:resolveElideVersion", "--stacktrace")
                .buildAndFail();

        assertTrue(result.getOutput().contains(
                "Elide version catalog 'missing' does not exist for project :app"), result.getOutput());
    }

    @Test
    void missingVersionAliasReportsRequestedAliasCatalogAndProject() throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("missing-alias");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.createDirectories(projectDirectory.resolve("gradle"));
        Files.writeString(projectDirectory.resolve("gradle/libs.versions.toml"), """
                [versions]
                other = "1.0"
                """);
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                plugins { id("dev.elide.settings") }
                elide { runtime { versionFrom("libs", "elide") } }
                include("app")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins { id("dev.elide") }
                tasks.register("resolveElideVersion") {
                    doLast { println(elide.runtime.version) }
                }
                """);

        BuildResult result = configuredRunner(projectDirectory)
                .withArguments(":app:resolveElideVersion", "--stacktrace")
                .buildAndFail();

        assertTrue(result.getOutput().contains(
                "Elide version alias 'elide' does not exist in catalog 'libs' for project :app"),
                result.getOutput());
    }

    @Test
    void pathModeSucceedsWithAnUnresolvableCatalogVersionWhenAnExecutableIsOnPath() throws IOException {
        Assumptions.assumeFalse(PlatformFixture.isWindows(),
                "The PATH fixture is a POSIX shell script.");
        // PATH mode never provisions a managed runtime, so a catalog version it cannot resolve must
        // not fail the build. The version check is simply skipped when there is no usable floor.
        Path projectDirectory = temporaryDirectory.resolve("path-unresolvable-version");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.createDirectories(projectDirectory.resolve("gradle"));
        Path executableDirectory = projectDirectory.resolve("bin");
        Files.createDirectories(executableDirectory);
        Path executable = executableDirectory.resolve("elide");
        Files.writeString(executable, "#!/bin/sh\nexit 0\n");
        executable.toFile().setExecutable(true);
        Files.writeString(projectDirectory.resolve("gradle/libs.versions.toml"), """
                [versions]
                other = "1.0"
                """);
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins { id("dev.elide.settings") }
                elide {
                    runtime {
                        mode = ElideRuntimeMode.PATH
                        versionFrom("libs", "elide")
                    }
                }
                include("app")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins { id("dev.elide"); id("java") }
                """);

        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.put("PATH", executableDirectory.toString());
        environment.put("GRADLE_USER_HOME", projectDirectory.resolve("gradle-user-home").toString());
        // Deliberately not --dry-run: that never resolves task output properties, and
        // prepareElideRuntime derives its output directory from the same unresolvable version.
        // Asserting under --dry-run is what let this stay broken through two review rounds.
        BuildResult result = configuredRunner(projectDirectory)
                .withEnvironment(environment)
                .withArguments(":app:compileJava")
                .build();

        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"), result.getOutput());
    }

    @Test
    void pathModeSucceedsWithAnUnresolvableCatalogVersionWhenAnExecutableIsOnPathWithConfigurationCache() throws IOException {
        Assumptions.assumeFalse(PlatformFixture.isWindows(),
                "The PATH fixture is a POSIX shell script.");
        // The configuration-cache store serializes task input properties for every task in the
        // graph, including ones onlyIf will skip. prepareElideRuntime is always registered, and
        // its runtimeVersion @Input was bound to a provider that throws for a missing catalog
        // alias. The store step resolved it and failed the build even though the onlyIf guard
        // would have skipped the task. This fixture -- the missing-alias PATH scenario under
        // --configuration-cache -- is the one resolution point the non-config-cache fixtures
        // never reach.
        Path projectDirectory = temporaryDirectory.resolve("path-unresolvable-version-config-cache");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.createDirectories(projectDirectory.resolve("gradle"));
        Path executableDirectory = projectDirectory.resolve("bin");
        Files.createDirectories(executableDirectory);
        Path executable = executableDirectory.resolve("elide");
        Files.writeString(executable, "#!/bin/sh\nexit 0\n");
        executable.toFile().setExecutable(true);
        Files.writeString(projectDirectory.resolve("gradle/libs.versions.toml"), """
                [versions]
                other = "1.0"
                """);
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins { id("dev.elide.settings") }
                elide {
                    runtime {
                        mode = ElideRuntimeMode.PATH
                        versionFrom("libs", "elide")
                    }
                }
                include("app")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins { id("dev.elide"); id("java") }
                """);

        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.put("PATH", executableDirectory.toString());
        environment.put("GRADLE_USER_HOME", projectDirectory.resolve("gradle-user-home").toString());
        GradleRunner runner = configuredRunner(projectDirectory)
                .withEnvironment(environment);

        // The first invocation must store the configuration cache; the second must reuse it. The
        // store step is the one that resolves skipped-task inputs, so a stored entry proves the
        // unresolvable version was never read while serializing prepareElideRuntime.
        BuildResult first = runner.withArguments(":app:compileJava", "--configuration-cache").build();
        BuildResult second = runner.withArguments(":app:compileJava", "--configuration-cache").build();

        assertTrue(first.getOutput().contains("BUILD SUCCESSFUL"), first.getOutput());
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first.getOutput());
        assertFalse(first.getOutput().contains("Elide version alias 'elide' does not exist"),
                first.getOutput());
        assertTrue(second.getOutput().contains("BUILD SUCCESSFUL"), second.getOutput());
        assertTrue(second.getOutput().contains("Configuration cache entry reused"), second.getOutput());
    }

    @Test
    void pathModeCompilesWithAnUnresolvableCatalogVersionWhenTheCompilerIsEnabled() throws IOException {
        assertPathCompilation("PATH", "versionFrom(\"libs\", \"elide\")");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PATH", "AUTO"})
    void installedRuntimeCompilesWithAnAbsentVersionProvider(String mode) throws IOException {
        assertPathCompilation(mode, "version(providers.gradleProperty(\"missingElideVersion\"))");
    }

    private void assertPathCompilation(String mode, String versionSource) throws IOException {
        Assumptions.assumeFalse(PlatformFixture.isWindows(),
                "The PATH fixture is a POSIX shell script.");
        // With the compiler enabled and real sources, compileJava registers the managed version as
        // a task input. Snapshotting it resolved the missing alias and failed before compilation,
        // which the other PATH fixture missed by having neither.
        Path projectDirectory = temporaryDirectory.resolve("path-compiler-enabled");
        Files.createDirectories(projectDirectory.resolve("app/src/main/java/example"));
        Files.createDirectories(projectDirectory.resolve("gradle"));
        Path executableDirectory = projectDirectory.resolve("bin");
        Files.createDirectories(executableDirectory);
        Path executable = executableDirectory.resolve("elide");
        Files.writeString(executable, """
                #!/bin/sh
                if [ "$1" = --version ]; then echo 1.7.0-rc.1+fixture; fi
                exit 0
                """);
        executable.toFile().setExecutable(true);
        Files.writeString(projectDirectory.resolve("app/src/main/java/example/Fixture.java"), """
                package example;
                public final class Fixture { }
                """);
        Files.writeString(projectDirectory.resolve("gradle/libs.versions.toml"), """
                [versions]
                other = "1.0"
                """);
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins { id("dev.elide.settings") }
                elide {
                    runtime {
                        mode = ElideRuntimeMode.%s
                        %s
                    }
                }
                include("app")
                """.formatted(mode, versionSource));
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins { id("dev.elide"); id("java") }
                elide { compiler = true }
                """);

        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.put("PATH", executableDirectory.toString());
        environment.put("GRADLE_USER_HOME", projectDirectory.resolve("gradle-user-home").toString());
        GradleRunner runner = configuredRunner(projectDirectory)
                .withEnvironment(environment)
                .withArguments(":app:compileJava", "--configuration-cache", "--offline");
        BuildResult result = runner.build();
        assertTrue(result.getOutput().contains(":app:prepareElideRuntime SKIPPED"), result.getOutput());
        BuildResult reused = runner.build();
        assertTrue(reused.getOutput().contains("Configuration cache entry reused"), reused.getOutput());
    }

    @Test
    void autoModeStillFailsOnAnUnresolvableCatalogVersionEvenWithAnExecutableOnPath() throws IOException {
        Assumptions.assumeFalse(PlatformFixture.isWindows(),
                "The PATH fixture is a POSIX shell script.");
        // The PATH-mode tolerance must not leak into AUTO, which does provision: silently compiling
        // with whatever is first on PATH would disable the version check in the default mode.
        Path projectDirectory = temporaryDirectory.resolve("auto-unresolvable-version");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.createDirectories(projectDirectory.resolve("gradle"));
        Path executableDirectory = projectDirectory.resolve("bin");
        Files.createDirectories(executableDirectory);
        Path executable = executableDirectory.resolve("elide");
        Files.writeString(executable, "#!/bin/sh\nexit 0\n");
        executable.toFile().setExecutable(true);
        Files.writeString(projectDirectory.resolve("gradle/libs.versions.toml"), """
                [versions]
                other = "1.0"
                """);
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins { id("dev.elide.settings") }
                elide {
                    runtime {
                        mode = ElideRuntimeMode.AUTO
                        versionFrom("libs", "elide")
                    }
                }
                include("app")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins { id("dev.elide"); id("java") }
                """);

        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.put("PATH", executableDirectory.toString());
        environment.put("GRADLE_USER_HOME", projectDirectory.resolve("gradle-user-home").toString());
        BuildResult result = configuredRunner(projectDirectory)
                .withEnvironment(environment)
                .withArguments(":app:compileJava")
                .buildAndFail();

        assertTrue(result.getOutput().contains(
                "Elide version alias 'elide' does not exist in catalog 'libs'"), result.getOutput());
    }

    @Test
    void managedRuntimeReportsAbsentProviderVersion() throws IOException {
        assertAbsentManagedVersionFails("MANAGED");
    }

    @Test
    void autoFallbackReportsAbsentProviderVersion() throws IOException {
        assertAbsentManagedVersionFails("AUTO");
    }

    @Test
    void cleanProjectRuntimeDslOverridesSettingsConvention() throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("project-override");
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                plugins { id("dev.elide.settings") }
                elide { runtime { version = "settings-version" } }
                include("app")
                """);
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins {
                    base
                    id("dev.elide")
                }

                elide {
                    compiler = false
                    runtime { version = "project-version" }
                }

                tasks.register("printElideVersion") {
                    doLast { println("ELIDE_VERSION=${elide.runtime.version}") }
                }
                """);

        BuildResult result = configuredRunner(projectDirectory)
                .withArguments(":app:printElideVersion", "--stacktrace")
                .build();

        assertTrue(result.getOutput().contains("ELIDE_VERSION=project-version"), result.getOutput());
    }

    @Test
    void multiProjectConfigurationSupportsIsolatedProjects() throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("isolated-projects");
        Files.createDirectories(projectDirectory.resolve("one"));
        Files.createDirectories(projectDirectory.resolve("two"));
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                plugins { id("dev.elide.settings") }
                elide { runtime { version = "isolated-version" } }
                include("one", "two")
                """);
        String projectBuild = """
                plugins {
                    base
                    id("dev.elide")
                }
                elide { compiler = false }
                """;
        Files.writeString(projectDirectory.resolve("one/build.gradle.kts"), projectBuild);
        Files.writeString(projectDirectory.resolve("two/build.gradle.kts"), projectBuild);

        BuildResult result = configuredRunner(projectDirectory)
                .withArguments("-Dorg.gradle.unsafe.isolated-projects=true", ":one:tasks", ":two:tasks", "--stacktrace")
                .build();

        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"), result.getOutput());
    }

    private GradleRunner configuredRunner(Path projectDirectory) {
        return GradleRunner.create()
                .withPluginClasspath()
                .withProjectDir(projectDirectory.toFile())
                .withTestKitDir(projectDirectory.resolve("test-kit").toFile());
    }

    private void assertAbsentManagedVersionFails(String mode) throws IOException {
        Path projectDirectory = temporaryDirectory.resolve("absent-version-" + mode.toLowerCase());
        Files.createDirectories(projectDirectory.resolve("app"));
        Files.createDirectories(projectDirectory.resolve("empty-path"));
        Files.writeString(projectDirectory.resolve("settings.gradle.kts"), """
                import dev.elide.gradle.ElideRuntimeMode

                plugins { id("dev.elide.settings") }
                elide {
                    runtime {
                        mode = ElideRuntimeMode.%s
                        version(providers.gradleProperty("missingElideVersion"))
                    }
                }
                include("app")
                """.formatted(mode));
        Files.writeString(projectDirectory.resolve("app/build.gradle.kts"), """
                plugins { id("dev.elide") }
                elide { compiler = false }
                """);

        java.util.Map<String, String> environment = new java.util.HashMap<>(System.getenv());
        environment.put("PATH", projectDirectory.resolve("empty-path").toString());
        environment.put("GRADLE_USER_HOME", projectDirectory.resolve("gradle-user-home").toString());
        BuildResult result = configuredRunner(projectDirectory)
                .withEnvironment(environment)
                .withArguments(":app:prepareElideRuntime", "--stacktrace")
                .buildAndFail();

        assertTrue(result.getOutput().contains(
                "Elide " + mode + " runtime requires a concrete version; configure elide.runtime.version "
                        + "or versionFrom in settings"), result.getOutput());
    }
}
