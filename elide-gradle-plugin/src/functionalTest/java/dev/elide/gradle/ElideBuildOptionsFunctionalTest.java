package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ElideBuildOptionsFunctionalTest {
    @TempDir Path project;
    private Path executable;
    private Path invocations;

    @BeforeEach
    void configureProject() throws IOException {
        invocations = project.resolve("invocations");
        executable = PlatformFixture.writeRecordingExecutable(project, "elide", invocations);
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'build-options'");
        Files.writeString(project.resolve("elide.pkl"), "name = \"example\"");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file('%s') }
                    build {
                        targets.add('configured')
                        workers.set(4)
                        flags.put('z', 'last')
                        flags.put('a', 'first')
                        options.add('list')
                        arguments.add('configured token')
                    }
                    build('web') {
                        targets.add('site')
                        useCache.set(false)
                        release.set(true)
                        roteFacts.set(true)
                    }
                }
                """.formatted(executable.getFileName()));
    }

    private GradleRunner runner(String... tasks) {
        var args = new ArrayList<>(List.of("--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--max-workers=2", "--offline", "--build-cache"));
        args.addAll(List.of(tasks));
        return GradleRunner.create().withPluginClasspath().withProjectDir(project.toFile()).withArguments(args);
    }

    @ParameterizedTest
    @ValueSource(strings = {"7.4.2", "9.9.3"})
    void optionsReplaceConfiguredValuesAndKeepArgumentsSeparateOnReplay(String version) throws IOException {
        var run = runner("elideBuild", "--target=deps", "--target", ":compile", "--workers=2",
                "--option=select=class:X", "--option=frozen", "--option=select=class:Y", "--option=where=a=b",
                "--no-elide-cache", "--release", "--rote-facts", "--arg=--workers=42",
                "--arg=one token", "--arg=one token").withGradleVersion(version);
        var expected = List.of("--no-color", "--progress=json", "--flag=a=first", "--flag=z=last",
                "build", "--offline", "--no-cache", "--release", "--rote-facts", "--workers=2",
                "deps", ":compile", "--select=class:X", "--frozen", "--select=class:Y", "--where=a=b",
                "--", "--workers=42", "one token", "one token");
        run.build();
        var replay = run.build().getOutput();
        assertTrue(replay.contains("Reusing configuration cache"), replay);
        assertEquals(List.of(expected, expected), PlatformFixture.readInvocations(invocations));

        runner("elideBuild").withGradleVersion(version).build();
        assertEquals(List.of("--no-color", "--progress=json", "--flag=a=first", "--flag=z=last",
                "build", "--offline", "--workers=4", "configured", "--list", "--", "configured token"),
                PlatformFixture.readInvocations(invocations).get(2));
    }

    @Test
    void supportsNamedTasksAndTheGeneratedOppositeOptions() throws IOException {
        runner("elideBuildWeb", "--target=one", "--elide-cache", "--no-release", "--no-rote-facts").build();
        assertEquals(List.of(List.of("--no-color", "--progress=json", "build", "--offline", "--workers=1", "one")),
                PlatformFixture.readInvocations(invocations));
    }

    @Test
    void showsTaskSpecificHelpWithoutInvokingElide() throws IOException {
        var help = runner("help", "--task", "elideBuild").build().getOutput();
        for (String option : List.of("target", "workers", "release", "rote-facts", "no-elide-cache", "option", "arg"))
            assertTrue(help.contains("--" + option), help);
        assertTrue(PlatformFixture.readInvocations(invocations).isEmpty());
    }

    @Test
    void rejectsMalformedWorkerCountsAndOptionsMasqueradingAsTargets() throws IOException {
        for (String value : List.of("0", "-1", "abc", "2147483648")) {
            var output = runner("elideBuild", "--workers=" + value).buildAndFail().getOutput();
            assertTrue(output.contains("workers must be a positive integer"), output);
        }
        var output = runner("elideBuild", "--target=--no-cache").buildAndFail().getOutput();
        assertTrue(output.contains("Expected an Elide target name"), output);
        assertTrue(PlatformFixture.readInvocations(invocations).isEmpty());
    }

    @Test
    void rejectsMalformedAndReservedBuildOptionsBeforeInvokingElide() throws IOException {
        for (String value : List.of("--select=x", "-v", " ", "=value", "bad name", "select=", "bad--name")) {
            var output = runner("elideBuild", "--option=" + value).buildAndFail().getOutput();
            assertTrue(output.contains("Expected an Elide build option as name or name=value"), output);
        }
        for (String value : List.of("workers=2", "inspect", "offline", "no-offline", "release", "rote-facts",
                "no-cache", "no-elide-cache", "flag=a=b", "no-color", "progress=quiet", "project=elsewhere")) {
            var output = runner("elideBuild", "--option=" + value).buildAndFail().getOutput();
            assertTrue(output.contains("is reserved by the Gradle task"), output);
        }
        assertTrue(PlatformFixture.readInvocations(invocations).isEmpty());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void rendersOnlyTheRedactedTextOfMessagesAndDiagnostics() throws IOException {
        Files.writeString(executable, """
                #!/bin/sh
                cat >&2 <<'END'
                {"type":"message","level":"error","text":"No such target fixture-secret","file":"private-file"}
                {"type":"diagnostic","message":"Bad input fixture-secret","metadata":"private-field"}
                {"type":"diagnostic","diagnostic":{"message":"Nested diagnostic","raw":"private-data"}}
                {"type":"task-finished","outcome":"failure","message":"Compilation failed"}
                END
                exit 1
                """);
        var environment = new HashMap<>(System.getenv());
        environment.put("ELIDE_TEST_TOKEN", "fixture-secret");
        var output = runner("elideBuild").withEnvironment(environment).buildAndFail().getOutput();
        assertTrue(output.contains("No such target [redacted]"), output);
        assertTrue(output.contains("Bad input [redacted]"), output);
        assertTrue(output.contains("Nested diagnostic"), output);
        assertTrue(output.contains("Compilation failed"), output);
        for (String omitted : List.of("fixture-secret", "private-file", "private-field", "private-data"))
            assertFalse(output.contains(omitted), output);
        assertEquals(List.of("{\"type\":\"message\"}", "{\"type\":\"diagnostic\"}", "{\"type\":\"diagnostic\"}",
                        "{\"type\":\"task-finished\",\"outcome\":\"failure\"}"),
                Files.readAllLines(project.resolve("build/reports/elide/elideBuild/events.jsonl")));
    }
}
