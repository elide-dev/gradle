package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ElideProjectFunctionalTest {
    @TempDir Path dir;

    private GradleRunner build(String version, String script, String... tasks) throws Exception {
        Files.writeString(dir.resolve("settings.gradle"), "rootProject.name = 'projects'");
        Files.createDirectories(dir.resolve("sub dir"));
        Files.writeString(dir.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file('%s') }
                    %s
                }
                """.formatted(PlatformFixture.executableName("elide"), script));
        var args = new java.util.ArrayList<>(List.of("--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--offline", "--max-workers=2"));
        args.addAll(List.of(tasks));
        return GradleRunner.create().withPluginClasspath().withGradleVersion(version)
                .withProjectDir(dir.toFile()).withArguments(args);
    }

    @ParameterizedTest
    @MethodSource("dev.elide.gradle.GradleConsumers#versions")
    void addressesDynamicAndExplicitProjectTargets(String version) throws Exception {
        Path log = dir.resolve("invocations");
        PlatformFixture.writeRecordingExecutable(dir, "elide", log);
        String script = """
                mainProject {
                    flags.put('profile', 'debug')
                    target('unit-test') { workers.set(3); mustRunAfter('elideBuildWeb.member+test') }
                }
                includeProject('web') {
                    directory.set(layout.projectDirectory.dir('sub dir'))
                    workers.set(2)
                    flags.put('profile', 'release')
                    useCache.set(false)
                    importTargets()
                    target('unused') { throw new AssertionError('unexpected realization') }
                }
                """;
        var run = build(version, script, "elideBuildWeb.member+test", "elideBuild.unit-test");
        var result = run.build();
        assertNull(result.task(":elideBuild"));
        assertNull(result.task(":elideBuildWeb"));
        assertNull(result.task(":elideProjectTasksWeb"));
        assertNull(result.task(":elideInstall"));
        assertEquals(TaskOutcome.SUCCESS, result.task(":elideBuildWeb.member+test").getOutcome());
        assertTrue(run.build().getOutput().contains("Reusing configuration cache"));
        var calls = PlatformFixture.readInvocations(log);
        assertEquals(4, calls.size(), calls.toString());
        assertTrue(calls.contains(List.of("--no-color", "--progress=json", "--flag=profile=release", "build",
                "--offline", "--no-cache", "--workers=2", "member:test")), calls.toString());
        assertTrue(calls.contains(List.of("--no-color", "--progress=json", "--flag=profile=debug", "build",
                "--offline", "--workers=3", "unit-test")), calls.toString());
        assertTrue(Files.isRegularFile(dir.resolve("build/reports/elide/elideBuildWeb.member+test/events.jsonl")));
    }

    @Test void importsOnlyNamesAndRefreshesWhenTheReportChanges() throws Exception {
        String version = org.gradle.util.GradleVersion.current().getVersion();
        var inventory = build(version, "mainProject { importTargets() }", "elideTargets", "--json");
        var report = dir.resolve("build/reports/elide/project/tasks.json");
        assertFalse(inventory.build().getOutput().contains("elideBuild.member+task"));
        Files.createDirectories(report.getParent());
        Files.writeString(report, """
                {"schemaVersion":1,"tasks":{"member:task":{"path":":unknown:bad"},"a/b":{},"a+b":{}}}
                """);
        var result = inventory.build();
        assertTrue(result.getOutput().contains("elideBuild.member+task"));
        assertTrue(result.getOutput().contains("elideBuild.a%2Fb"));
        assertTrue(result.getOutput().contains("elideBuild.a%2Bb"));
        assertFalse(result.getOutput().contains("unknown:bad"));
        assertNull(result.task(":prepareElideRuntime"));
        Files.writeString(report, "{\"schemaVersion\":1,\"tasks\":{}}");
        assertFalse(inventory.build().getOutput().contains("elideBuild.member+task"));
        Files.writeString(report, "{\"schemaVersion\":2,\"tasks\":{}}");
        assertTrue(inventory.buildAndFail().getOutput().contains("Invalid Elide target report"));
    }

    @Test void rejectsInvalidNamesAndConflictingAliases() throws Exception {
        String version = org.gradle.util.GradleVersion.current().getVersion();
        for (String script : List.of("target('--deploy')", "target('')", "includeProject('../web')")) {
            assertTrue(build(version, script, "help").buildAndFail().getOutput().contains("target name"));
        }
        assertTrue(build(version, "build('api') {}; includeProject('api')", "help")
                .buildAndFail().getOutput().contains("elideBuildApi already exists"));
    }
}
