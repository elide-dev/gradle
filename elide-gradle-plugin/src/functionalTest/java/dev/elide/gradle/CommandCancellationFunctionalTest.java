package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

@DisabledOnOs(OS.WINDOWS)
class CommandCancellationFunctionalTest {
    @ParameterizedTest
    @ValueSource(strings = {"elideRun", "elideServe", "elideDev", "elideTest"})
    void timeoutTerminatesProcessAndAllowsReplay(String task, @TempDir Path root) throws Exception {
        Files.writeString(root.resolve("settings.gradle"), "");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide { runtime { executable = layout.projectDirectory.file('elide') } }
                tasks.named('%s') { timeout.set(java.time.Duration.ofSeconds(2)) }
                """.formatted(task));
        assertTrue(Files.writeString(root.resolve("elide"), """
                #!/bin/sh
                if [ -f finished ]; then
                    echo 'TAP version 13'
                    echo 'ok 1 - recovered'
                    echo '1..1'
                    exit 0
                fi
                echo $$ > pid
                exec sleep 45
                """).toFile().setExecutable(true));
        Path xml = root.resolve("build/reports/elide/elideTest/TEST-elideTest.xml");
        Files.createDirectories(xml.getParent());
        Files.writeString(xml, "stale");
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(root.toFile())
                .withArguments(task, "--configuration-cache", "--configuration-cache-problems=fail", "--warning-mode=fail");
        var failure = runner.buildAndFail().getOutput();
        assertTrue(failure.contains("timeout"), failure);
        long pid = Long.parseLong(Files.readString(root.resolve("pid")).trim());
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        if (task.equals("elideTest")) assertFalse(Files.exists(xml));
        Files.createFile(root.resolve("finished"));
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache"));
        if (task.equals("elideTest")) assertTrue(Files.readString(xml).contains("recovered"));
    }
}
