package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.junit.jupiter.api.Assertions.*;

class RealNativeIntegrationFunctionalTestElideTest {
    @Test
    void nativeElideStreamsMetadataAndProducesSuiteReports(@TempDir Path project) throws Exception {
        Path executable = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE"));
        var version = new ProcessBuilder(executable.toString(), "--version").start();
        String reported = new String(version.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, version.waitFor());
        org.junit.jupiter.api.Assumptions.assumeTrue(!reported.strip().startsWith("1.6."),
                "Live TAP metadata is tested on the 1.7 release candidate");
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'tap-smoke'\n");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'java'; id 'dev.elide' }
                elide { compiler = false; runtime { executable = layout.projectDirectory.file('%s') } }
                check.dependsOn(elideTest)
                """.formatted(executable.toAbsolutePath().toString().replace("\\", "/").replace("'", "\\'")));
        Files.writeString(project.resolve("arith.test.js"), """
                const { test } = require('node:test');
                test('adds two numbers', () => { console.log('answer = 42'); });
                test.skip('offline', () => {});
                """);
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(project.toFile())
                .withArguments("check", "--warning-mode=fail", "--configuration-cache",
                        "--configuration-cache-problems=fail", "--max-workers=2", "--stacktrace");
        runner.build();
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache"));
        Path reports = project.resolve("build/reports/elide/elideTest");
        String xml = Files.readString(reports.resolve("TEST-elideTest.xml"));
        assertTrue(xml.contains("answer = 42"), xml);
        assertTrue(xml.contains("skipped=\"1\""), xml);
        assertTrue(Files.readString(reports.resolve("results.tap")).contains("# elide-test:"));
        assertTrue(Files.exists(reports.resolve("suites/js/TEST-arith.test.js.tap")));
        assertTrue(Files.exists(reports.resolve("html/index.html")));

        Files.writeString(project.resolve("build.gradle"), "\nelide { test { bail.set(1) } }\n", StandardOpenOption.APPEND);
        Files.writeString(project.resolve("arith.test.js"), """
                const { test } = require('node:test');
                test('first failure', () => { throw Error('stop'); });
                test('should never execute', () => { throw Error('unreachable'); });
                """);
        runner.buildAndFail();
        String failed = Files.readString(reports.resolve("TEST-elideTest.xml"));
        assertTrue(failed.contains("first failure"), failed);
        assertFalse(failed.contains("should never execute") || failed.contains("answer = 42"), failed);

        // Some engines finish the current class even after hitting the bail limit. Never
        // truncate the TAP stream or hide a failure that the runtime actually reported.
        Files.delete(project.resolve("arith.test.js"));
        Files.writeString(project.resolve("elide.pkl"), "amends \"elide:project.pkl\"\nname = \"sample\"\n");
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve("Demo.java"),
                "public class Demo {}");
        Files.writeString(Files.createDirectories(project.resolve("src/test/java")).resolve("BailTest.java"), """
                import org.junit.jupiter.api.*;
                @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
                public class BailTest {
                    @Test @Order(1) void first() { Assertions.fail("first assertion"); }
                    @Test @Order(2) void second() { Assertions.fail("second assertion"); }
                }
                """);
        runner.withArguments("elideTest", "--warning-mode=fail", "--configuration-cache",
                "--configuration-cache-problems=fail", "--max-workers=2").buildAndFail();
        String tap = Files.readString(reports.resolve("results.tap"));
        long failures = tap.lines().filter(line -> line.startsWith("not ok ")).count();
        assertTrue(failures == 1 || failures == 2, tap);
        String jvm = Files.readString(reports.resolve("TEST-elideTest.xml"));
        assertTrue(jvm.contains("first assertion") && jvm.contains("failures=\"" + failures + "\""), jvm);
        assertEquals(failures == 2, jvm.contains("second assertion"), jvm);
        assertFalse(jvm.contains("first failure"), jvm);
    }

    @Test
    void longRunningProgramStopsAndRestartsFromCachedConfiguration(@TempDir Path project) throws Exception {
        Path executable = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE"));
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'cancel-smoke'\n");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide { runtime { executable = layout.projectDirectory.file('%s') } }
                elideRun {
                    entryFile.set(layout.projectDirectory.file("loop.js"))
                    timeout.set(java.time.Duration.ofSeconds(6))
                }
                """.formatted(executable.toAbsolutePath().toString().replace("\\", "/").replace("'", "\\'")));
        Path script = project.resolve("loop.js");
        Files.writeString(script, """
                const fs = require('node:fs');
                fs.writeFileSync('loop.pid', String(process.pid));
                setInterval(() => {}, 1000);
                setTimeout(() => process.exit(1), 45000);
                """);
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(project.toFile())
                .withArguments("elideRun", "--warning-mode=fail", "--configuration-cache",
                        "--configuration-cache-problems=fail", "--max-workers=2");
        var failure = runner.buildAndFail().getOutput();
        assertTrue(failure.contains("timeout"), failure);
        long pid = Long.parseLong(Files.readString(project.resolve("loop.pid")).trim());
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        Files.writeString(script, "console.log('restarted program');");
        var replay = runner.build().getOutput();
        assertTrue(replay.contains("Reusing configuration cache") && replay.contains("restarted program"), replay);
    }
}
