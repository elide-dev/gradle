package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisabledOnOs(OS.WINDOWS)
class ElideReportingFunctionalTest {
    @TempDir Path root;

    private GradleRunner project(String version, boolean failure) throws Exception {
        Files.writeString(root.resolve("settings.gradle"), """
                rootProject.name = "aggregate"
                include 'alpha', 'beta', 'reports'
                project(':alpha').projectDir = file('modules/a space')
                """);
        for (String path : List.of("modules/a space", "beta")) {
            var dir = Files.createDirectories(root.resolve(path));
            Files.createDirectories(dir.resolve("src"));
            Files.writeString(dir.resolve("src/file.js"), "let x = 1;\n");
            Files.writeString(dir.resolve("build.gradle"), """
                    plugins { id 'dev.elide' }
                    elide { runtime { executable = layout.projectDirectory.file('elide') } }
                    """);
            var executable = dir.resolve("elide");
            Files.writeString(executable, """
                    #!/bin/sh
                    case "$*" in
                        *--reporter=tap*)
                            echo run >> tests.log
                            echo 'TAP version 13'
                            echo '%s 1 - example'
                            echo '1..1'
                            exit %d ;;
                        *check*)
                            echo '{"version":1,"tools":[],"findings":[{"tool":"formatter","rule":"style","severity":"error","message":"quote <here>","path":"src/file.js"}]}'
                            exit 1 ;;
                        *) exit 2 ;;
                    esac
                    """.formatted(failure ? "not ok" : "ok", failure ? 1 : 0));
            assertTrue(executable.toFile().setExecutable(true));
        }
        Files.createDirectories(root.resolve("reports"));
        Files.writeString(root.resolve("reports/build.gradle"), """
                plugins { id 'dev.elide.reporting' }
                dependencies {
                    elideCheckReports project(':alpha')
                    elideCheckReports project(':beta')
                    elideTestReports project(':beta')
                }
                """);
        var arguments = new ArrayList<>(List.of(":reports:elideAggregateReports", "--configuration-cache",
                "--configuration-cache-problems=fail", "--warning-mode=fail", "--continue", "--parallel",
                "--max-workers=2", "--stacktrace"));
        if (GradleConsumers.nativeReports(version)) arguments.add(":reports:elideAggregateTestReport");
        if (version.equals("9.9.3")) arguments.add("-Dorg.gradle.unsafe.isolated-projects=true");
        return GradleRunner.create().withPluginClasspath().withGradleVersion(version).withProjectDir(root.toFile())
                .withArguments(arguments);
    }

    @ParameterizedTest
    @MethodSource("dev.elide.gradle.GradleConsumers#versions")
    void selectsOnlyRequestedVerificationVariants(String version) throws Exception {
        var runner = project(version, false);
        var first = runner.build();
        assertNull(first.task(":alpha:elideCheck"));
        assertNull(first.task(":alpha:elideTest"));
        assertEquals(TaskOutcome.SUCCESS, first.task(":reports:elideAggregateReports").getOutcome());
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache"));
        var reports = root.resolve("reports/build/reports/elide");
        String sarif = Files.readString(reports.resolve("aggregate/check.sarif"));
        assertTrue(sarif.contains("modules/a%20space/src/file.js"), sarif);
        assertTrue(sarif.contains("beta/src/file.js"), sarif);
        assertFalse(sarif.contains(root.toString()), sarif);
        var html = Files.readString(reports.resolve("aggregate/index.html"));
        assertTrue(html.contains("quote &lt;here&gt;"), html);
        assertTrue(html.contains(":beta tests"), html);
        assertTrue(Files.readString(reports.resolve("aggregate/junit/TEST-1.xml")).contains("example"));
        assertEquals(2, Files.readAllLines(root.resolve("beta/tests.log")).size());
        assertEquals(GradleConsumers.nativeReports(version), Files.exists(reports.resolve("aggregate-tests/index.html")));
    }

    @Test
    void collectsFailedTestOutputsWithContinue() throws Exception {
        var result = project("9.9.3", true).buildAndFail();
        assertNotNull(result.task(":reports:elideAggregateReports"), result.getOutput());
        assertTrue(Files.readString(root.resolve("reports/build/reports/elide/aggregate/index.html")).contains("1 failed"));
    }
}
