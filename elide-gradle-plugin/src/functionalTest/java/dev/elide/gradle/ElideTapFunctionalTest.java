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
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisabledOnOs(OS.WINDOWS)
class ElideTapFunctionalTest {
    @TempDir Path dir;

    private GradleRunner project(String version, String task, String script) throws Exception {
        Files.writeString(dir.resolve("settings.gradle"), "rootProject.name = 'elide-tests'\n");
        Files.writeString(dir.resolve("build.gradle"), """
                plugins { id 'java'; id 'dev.elide' }
                elide {
                    compiler = false
                    runtime { executable = layout.projectDirectory.file('elide') }
                }
                tasks.register('integrationTests', dev.elide.gradle.ElideTest) {
                    paths.add('src/test')
                    selectors.add('class:example.IntegrationTest')
                    includeTags.add('slow')
                    excludeTags.add('network')
                    namePattern.set('example.+')
                    where.set('true')
                    concurrency.set(2)
                    bail.set(1)
                    testTimeoutMillis.set(5000)
                    minimumLineCoverage.set(0.5d)
                }
                check.dependsOn(integrationTests)
                """);
        var executable = dir.resolve("elide");
        Files.writeString(executable, "#!/bin/sh\nset -eu\ntest \"$ELIDE_TEST_METADATA\" = 1\necho \"$@\" >> calls\n"
                + "echo 'stderr message' >&2\n" + script);
        assertTrue(executable.toFile().setExecutable(true));
        return GradleRunner.create().withPluginClasspath().withGradleVersion(version).withProjectDir(dir.toFile())
                .withArguments(task, "--configuration-cache", "--configuration-cache-problems=fail", "--build-cache",
                        "--warning-mode=fail", "--max-workers=2", "--stacktrace");
    }

    @ParameterizedTest
    @MethodSource("dev.elide.gradle.GradleConsumers#versions")
    void singleExecutionAndNativeReports(String version) throws Exception {
        var runner = project(version, "check", """
                echo '{"version":1,"complete":true,"files":[{"engine":"js","path":"test.js","lines":[{"line":1,"covered":true}]}]}' > "$ELIDE_COVERAGE_REPORT"
                cat <<'TAP'
                TAP version 13
                # start 1: same
                # start 2: same
                # out 1: first
                # out 2: second
                # elide-test: {"version":1,"number":1,"start":2,"name":"same","engine":"js","containers":["outer","inner"],"durationMs":120,"status":"pass"}
                ok 1 - same
                # elide-test: {"version":1,"number":2,"start":1,"name":"same","engine":"js","containers":["outer","inner"],"durationMs":3,"status":"pass"}
                ok 2 - same
                ok 3 - later # TODO
                1..3
                TAP
                """);
        assertNull(runner.build().task(":elideTest"));
        var second = runner.build();
        assertEquals(TaskOutcome.SUCCESS, second.task(":integrationTests").getOutcome());
        assertTrue(second.getOutput().contains("Reusing configuration cache"), second.getOutput());
        var args = Files.readAllLines(dir.resolve("calls"));
        assertEquals(2, args.size());
        assertTrue(args.get(0).startsWith("test --coverage "), args.toString());
        for (String flag : List.of("--reporter=tap", "--reporter-outfile=", "--select=class:example.IntegrationTest",
                "--include-tag=slow", "--exclude-tag=network", "--where=true", "--concurrency=2", "--bail=1",
                "--test-timeout=5000", "--test-name-pattern=example.+", "src/test")) {
            assertTrue(args.get(0).contains(flag), args.toString());
        }
        var report = dir.resolve("build/reports/elide/integrationTests");
        String xml = Files.readString(report.resolve("TEST-integrationTests.xml"));
        assertTrue(xml.contains("same [2]"), xml);
        assertTrue(xml.contains("time=\"0.12\""), xml);
        assertTrue(xml.contains("outer &gt; inner"), xml);
        assertTrue(xml.indexOf("second") < xml.indexOf("first"), xml);
        assertTrue(Files.readString(report.resolve("stderr.log")).contains("stderr message"));
        assertFalse(Files.readString(report.resolve("results.tap")).contains("stderr message"));
        assertTrue(Files.readString(report.resolve("coverage/lcov.info")).contains("DA:1,1"));
        assertEquals(GradleConsumers.nativeReports(version), Files.exists(report.resolve("html/index.html")));
        if (GradleConsumers.nativeReports(version)) {
            try (var paths = Files.list(dir.resolve("build/test-results/integrationTests/binary"))) {
                assertTrue(paths.findAny().isPresent());
            }
        }
    }

    @Test
    void retainsReportsIfProcessFailsAfterPassingTests() throws Exception {
        project("9.9.3", "elideTest", "echo 'ok 1 - hello'\necho '1..1'\nexit 7\n").buildAndFail();
        var report = dir.resolve("build/reports/elide/elideTest");
        assertTrue(Files.readString(report.resolve("TEST-elideTest.xml")).contains("code 7"));
        assertTrue(Files.exists(report.resolve("html/index.html")));
        assertEquals(1, Files.readAllLines(dir.resolve("calls")).size());
    }
}
