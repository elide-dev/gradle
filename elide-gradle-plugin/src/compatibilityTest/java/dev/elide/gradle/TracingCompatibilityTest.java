package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class TracingCompatibilityTest {
    @Test
    void keepsTracingInertWhenOfflineModeIsMissingFromTheCacheKey(@TempDir Path project) throws IOException {
        Files.writeString(project.resolve("settings.gradle"), """
                plugins { id 'dev.elide.tracing' }
                elideTracing { enabled.set(true) }
                """);
        Files.writeString(project.resolve("build.gradle"), "tasks.register('elideBuild') {}");
        var runner = GradleRunner.create().withGradleVersion("7.4.2").withProjectDir(project.toFile())
                .withPluginClasspath().withArguments("--configuration-cache", "--configuration-cache-problems=fail",
                        "--max-workers=2", "--warning-mode=fail", "--info", "elideBuild");
        var output = runner.build().getOutput();
        assertTrue(output.contains("Elide tracing requires Gradle 7.6"), output);
        var reused = runner.build().getOutput();
        assertTrue(reused.contains("Reusing configuration cache"), reused);
    }
}
