package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisabledOnOs(OS.WINDOWS)
class ElideOfflineFunctionalTest {
    @ParameterizedTest
    @ValueSource(strings = {"7.4.2", "9.9.3"})
    void offlineTracksEachInvocationWithTheSameTaskGraph(String version, @TempDir Path project) throws Exception {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'offline-replay'\n");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    install = true
                    runtime { executable = layout.projectDirectory.file('elide') }
                }
                """);
        Path manifest = project.resolve("elide.pkl");
        Files.writeString(manifest, "name = \"initial\"\n");
        var executable = project.resolve("elide");
        Files.writeString(executable, """
                #!/bin/sh
                case "$1" in
                    install) mkdir -p .dev/dependencies/m2; echo install >> installs ;;
                    uv) echo "$* UV_OFFLINE=${UV_OFFLINE:-}" > uv-args ;;
                    --no-color) echo "$*" > build-args ;;
                esac
                """);
        assertTrue(executable.toFile().setExecutable(true));
        var runner = GradleRunner.create().withPluginClasspath().withGradleVersion(version).withProjectDir(project.toFile());
        var online = List.of("elideInstall", "elideBuild", "elideUvInstall", "--configuration-cache",
                "--configuration-cache-problems=fail", "--max-workers=2", "--warning-mode=fail");
        var offline = new ArrayList<>(online);
        offline.add("--offline");
        runner.withArguments(online).build();
        assertFalse(Files.readString(project.resolve("build-args")).contains("--offline"));
        var replay = runner.withArguments(offline).build();
        if (version.equals("7.4.2")) assertTrue(replay.getOutput().contains("Reusing configuration cache"), replay.getOutput());
        assertEquals(TaskOutcome.UP_TO_DATE, replay.task(":elideInstall").getOutcome(), replay.getOutput());
        assertTrue(Files.readString(project.resolve("build-args")).contains("--offline"));
        assertTrue(Files.readString(project.resolve("uv-args")).contains("--offline UV_OFFLINE=1"));
        runner.withArguments(online).build();
        assertFalse(Files.readString(project.resolve("build-args")).contains("--offline"));
        assertFalse(Files.readString(project.resolve("uv-args")).contains("--offline"));
        Files.writeString(manifest, "name = \"changed\"\n");
        var failure = runner.withArguments(offline).buildAndFail();
        assertTrue(failure.getOutput().contains("elideInstall cannot run with --offline"), failure.getOutput());
        assertEquals(List.of("install"), Files.readAllLines(project.resolve("installs")));
    }
}
