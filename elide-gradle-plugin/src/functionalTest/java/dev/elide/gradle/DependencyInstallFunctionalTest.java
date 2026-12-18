package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyInstallFunctionalTest {
    @TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER)
    Path temporaryDirectory;

    @Test
    void installsDependenciesBeforeCompilingAndRegistersTheLocalRepositoryWhenMavenIsEnabled() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("maven-enabled"), true, true);

        if (PlatformFixture.isWindows()) {
            fixture.runner().withArguments("elideInstall", "recordElideRepository").build();
        } else {
            fixture.runner().withArguments("compileJava", "recordElideRepository").build();
        }

        var invocations = PlatformFixture.readInvocations(fixture.invocationDirectory());
        assertEquals(java.util.List.of("install"), invocations.get(0));
        if (!PlatformFixture.isWindows()) {
            assertEquals(java.util.List.of("javac", "--"), invocations.get(1).subList(0, 2));
        }
        assertTrue(Files.isDirectory(fixture.projectDirectory().resolve(".dev/dependencies/m2")));
        assertEquals(
                fixture.projectDirectory().resolve(".dev/dependencies/m2").toRealPath(),
                Path.of(URI.create(Files.readString(fixture.projectDirectory().resolve("elide-repository.txt")))).toRealPath());
    }

    @Test
    void doesNotRegisterTheLocalRepositoryWhenMavenIntegrationIsDisabled() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("maven-disabled"), true, false);

        fixture.runner().withArguments("recordElideRepository").build();

        assertEquals("", Files.readString(fixture.projectDirectory().resolve("elide-repository.txt")));
    }

    @Test
    void doesNotInstallDependenciesWhenInstallationIsDisabled() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("install-disabled"), false, true);

        if (PlatformFixture.isWindows()) {
            fixture.runner().withArguments("tasks").build();
        } else {
            fixture.runner().withArguments("compileJava").build();
        }

        var invocations = PlatformFixture.readInvocations(fixture.invocationDirectory());
        assertEquals(PlatformFixture.isWindows() ? 0 : 1, invocations.size());
        if (!PlatformFixture.isWindows()) {
            assertEquals(java.util.List.of("javac", "--"), invocations.get(0).subList(0, 2));
        }
        assertFalse(Files.exists(fixture.projectDirectory().resolve(".dev/dependencies/m2")));
    }

    @Test
    void installIsUpToDateWhenItsInputsHaveNotChanged() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("install-up-to-date"), true, true);

        fixture.runner().withArguments("elideInstall").build();
        BuildResult second = fixture.runner().withArguments("elideInstall").build();

        assertTrue(second.getOutput().contains(":elideInstall UP-TO-DATE"), second.getOutput());
    }

    @Test
    void installCreatesTheGeneratedRepositoryWhenItIsInitiallyAbsent() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("install-creates-repository"), true, true);
        Path repository = fixture.projectDirectory().resolve(".dev/dependencies/m2");

        assertFalse(Files.exists(repository));
        fixture.runner().withArguments("elideInstall").build();

        assertTrue(Files.isDirectory(repository));
        assertTrue(Files.isRegularFile(repository.resolve("fixture-install.marker")));
    }

    @Test
    void selectsNestedManifestAndTracksImportsAndBinaryLocks() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("nested-project"), true, true);
        Path root = fixture.projectDirectory();
        Path nested = Files.createDirectories(root.resolve("nested"));
        Files.writeString(nested.resolve("elide.pkl"), "fixture nested manifest");
        Files.writeString(root.resolve("build.gradle"), """
                elide { manifest.set(layout.projectDirectory.file('nested/elide.pkl')) }
                tasks.named('elideInstall', dev.elide.gradle.ElideInstall) {
                    frozen.set(true)
                    direct.set(true)
                    ecosystems.add('maven')
                    classifiers.addAll('sources', 'docs', 'indexes')
                }
                """, StandardOpenOption.APPEND);
        String[] tasks = {"elideInstall", "--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--max-workers=2"};
        fixture.runner().withArguments(tasks).build();
        assertEquals(List.of(List.of("install", "--frozen", "--direct", "--ecosystems=maven",
                "--with=docs", "--with=indexes", "--with=sources")), PlatformFixture.readInvocations(fixture.invocationDirectory()));
        assertTrue(Files.exists(nested.resolve(".dev/dependencies/m2/fixture-install.marker")));
        assertFalse(Files.exists(root.resolve(".dev/dependencies/m2")));
        Files.writeString(root.resolve("elide.pkl"), "conflicting root project");
        var reused = fixture.runner().withArguments(tasks).build();
        assertTrue(reused.getOutput().contains("Reusing configuration cache"), reused.getOutput());
        assertTrue(reused.getOutput().contains(":elideInstall UP-TO-DATE"), reused.getOutput());
        Files.writeString(nested.resolve("catalog.pkl"), "version = 1");
        fixture.runner().withArguments(tasks).build();
        Files.writeString(nested.resolve(".dev/elide.lock.v2.bin"), "changed");
        fixture.runner().withArguments(tasks).build();
        assertEquals(3, PlatformFixture.readInvocations(fixture.invocationDirectory()).size());
    }

    @Test
    void rejectsUnsupportedManifestNamesEvenWhenDefaultExists() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("unsupported-manifest"), true, false);
        Files.writeString(fixture.projectDirectory().resolve("other.pkl"), "fixture");
        Files.writeString(fixture.projectDirectory().resolve("build.gradle"), """
                elide { manifest.set(layout.projectDirectory.file('other.pkl')) }
                """, StandardOpenOption.APPEND);
        var result = fixture.runner().withArguments("elideInstall").buildAndFail();
        assertTrue(result.getOutput().contains("cannot select an arbitrary manifest filename"), result.getOutput());
        assertTrue(PlatformFixture.readInvocations(fixture.invocationDirectory()).isEmpty());
    }

    @Test
    void neverLaunchesFrozenInstallOfflineAndSeparatesRefresh() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("installer-policy"), true, false);
        var offline = fixture.runner().withArguments("elideInstall", "--frozen", "--offline").buildAndFail();
        assertTrue(offline.getOutput().contains("cannot run with --offline"), offline.getOutput());
        var conflict = fixture.runner().withArguments("elideInstall", "--frozen", "--fresh").buildAndFail();
        assertTrue(conflict.getOutput().contains("separate non-frozen invocation"), conflict.getOutput());
        for (int i = 0; i < 2; i++) {
            fixture.runner().withArguments("elideInstall", "--fresh").build();
        }
        fixture.runner().withArguments("elideInstall", "--workspace").build();
        assertEquals(List.of(List.of("install", "--fresh"), List.of("install", "--fresh"),
                List.of("install", "--workspace")), PlatformFixture.readInvocations(fixture.invocationDirectory()));
    }

    @Test
    void parallelProjectsCannotInstallIntoOneWorkspaceConcurrently() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("shared-workspace"), true, false);
        Path root = fixture.projectDirectory();
        Files.writeString(root.resolve("settings.gradle"), """
                plugins { id 'dev.elide.settings' }
                include 'first', 'second'
                """);
        Files.writeString(root.resolve("build.gradle"), "");
        for (String name : List.of("first", "second")) {
            Path project = Files.createDirectories(root.resolve(name));
            Files.writeString(project.resolve("build.gradle"), """
                    plugins { id 'dev.elide' }
                    elide {
                        runtime.executable = layout.projectDirectory.file('../bin/%s')
                        install = true
                        maven = false
                        manifest.set(layout.projectDirectory.file('../elide.pkl'))
                    }
                    tasks.named('elideInstall') {
                        workspace.set(true)
                        def guard = file('../installing')
                        doFirst {
                            assert guard.mkdir() : 'Two project installers ran concurrently'
                            Thread.sleep(200)
                        }
                        doLast { assert guard.delete() }
                    }
                    """.formatted(PlatformFixture.executableNameFor("elide", System.getProperty("os.name"))));
        }
        fixture.runner().withArguments(":first:elideInstall", ":second:elideInstall", "--parallel",
                "--max-workers=2", "--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail").build();
        assertEquals(2, PlatformFixture.readInvocations(fixture.invocationDirectory()).size());
        assertTrue(Files.exists(root.resolve(".dev/dependencies/m2/fixture-install.marker")));
    }

    @Test
    void windowsFixtureUsesABatchExecutableAndRecordsArgumentsIndividually() {
        assertEquals("elide.cmd", PlatformFixture.executableNameFor("elide", "Windows 11"));
        String script = PlatformFixture.recordingScriptFor("Windows 11", temporaryDirectory);
        assertTrue(script.contains("@echo off"));
        assertTrue(script.contains("echo(%~1"));
        assertTrue(script.contains("if [%1]==[] goto recorded"));
        assertFalse(script.contains("if \"%~1\"==\"\" goto recorded"));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void windowsFixtureRecordsEmptyArgumentsWithoutEndingIteration() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("windows-empty-arguments"), true, true);

        fixture.runner().withArguments("recordEmptyArguments").build();

        assertEquals(java.util.List.of(java.util.List.of("record", "", "after")),
                PlatformFixture.readInvocations(fixture.invocationDirectory()));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void windowsTestFixtureRecordsOrdinaryCompilerArguments() throws IOException {
        Fixture fixture = Fixture.create(temporaryDirectory.resolve("windows-compiler-arguments"), true, true);

        fixture.runner().withArguments("recordCompilerArguments").build();

        assertEquals(java.util.List.of(java.util.List.of(
                        "javac", "--", "-Dfixture.compiler.argument=has a space")),
                PlatformFixture.readInvocations(fixture.invocationDirectory()));
    }

    private record Fixture(Path projectDirectory, Path invocationDirectory) {
        static Fixture create(Path projectDirectory, boolean enableInstall, boolean enableMavenIntegration)
                throws IOException {
            Path invocationDirectory = projectDirectory.resolve("elide-invocations");
            if (enableInstall) {
                Files.createDirectories(projectDirectory);
                Files.writeString(projectDirectory.resolve("elide.pkl"), "fixture manifest\n");
                Files.createDirectories(projectDirectory.resolve(".dev"));
            }
            Path executable = PlatformFixture.writeRecordingExecutable(
                    projectDirectory.resolve("bin"), "elide", invocationDirectory);
            if (!PlatformFixture.isWindows()) {
                PlatformFixture.linkActualJavaTools(executable.getParent());
            }

            Files.createDirectories(projectDirectory.resolve("src/main/java/example"));
            Files.writeString(projectDirectory.resolve("src/main/java/example/Fixture.java"), """
                    package example;
                    public final class Fixture { }
                    """);
            Files.writeString(projectDirectory.resolve("settings.gradle"), "");
            Files.writeString(projectDirectory.resolve("build.gradle"), """
                    plugins {
                        id 'dev.elide'
                        id 'java'
                    }

                    elide {
                        getElideBin().set(layout.projectDirectory.file('%s'))
                        getEnableInstall().set(%s)
                        getEnableMavenIntegration().set(%s)
                    }

                    tasks.register('recordElideRepository') {
                        doLast {
                            def repository = repositories.findByName('elide')
                            file('elide-repository.txt').text = repository == null ? '' : repository.url.toString()
                        }
                    }

                    tasks.register('recordEmptyArguments', dev.elide.gradle.ElideExecTask) {
                        getElideExecutable().set(layout.projectDirectory.file('%s'))
                        getElideArguments().set(['record', '', 'after'])
                        getWorkingDirectory().set(layout.projectDirectory)
                        getWorkingDirectoryPath().set(projectDir.absolutePath)
                        getManifest().set(layout.projectDirectory.file('elide.pkl'))
                        getDevRootInputs().from(fileTree('.dev').exclude('dependencies/**', 'elide.lock.bin'))
                        getGeneratedDependencyRepository().set(layout.projectDirectory.dir('empty-argument-output'))
                    }

                    tasks.register('recordCompilerArguments', dev.elide.gradle.ElideExecTask) {
                        getElideExecutable().set(layout.projectDirectory.file('%s'))
                        getElideArguments().set(['javac', '--', '-Dfixture.compiler.argument=has a space'])
                        getWorkingDirectory().set(layout.projectDirectory)
                        getWorkingDirectoryPath().set(projectDir.absolutePath)
                        getManifest().set(layout.projectDirectory.file('elide.pkl'))
                        getDevRootInputs().from(fileTree('.dev').exclude('dependencies/**', 'elide.lock.bin'))
                        getGeneratedDependencyRepository().set(layout.projectDirectory.dir('compiler-argument-output'))
                    }
                    """.formatted(groovyQuote(projectDirectory.relativize(executable)),
                    enableInstall, enableMavenIntegration,
                    groovyQuote(projectDirectory.relativize(executable)),
                    groovyQuote(projectDirectory.relativize(executable))));
            return new Fixture(projectDirectory, invocationDirectory);
        }

        GradleRunner runner() {
            return GradleRunner.create()
                    .withPluginClasspath()
                    .withProjectDir(projectDirectory.toFile())
                    .withTestKitDir(projectDirectory.resolve("test-kit").toFile())
                    .withEnvironment(environment(projectDirectory));
        }
    }

    private static Map<String, String> environment(Path projectDirectory) {
        Map<String, String> environment = new java.util.HashMap<>(System.getenv());
        environment.put("GRADLE_USER_HOME", projectDirectory.resolve("gradle-user-home").toString());
        return environment;
    }

    private static String groovyQuote(Path path) {
        return path.toString().replace("\\", "\\\\").replace("'", "\\'");
    }

}
