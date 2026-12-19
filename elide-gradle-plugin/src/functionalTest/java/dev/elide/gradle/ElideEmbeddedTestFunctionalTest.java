package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises the proposed per-invocation controls from runtime #4043. Only the fixture owns its file layout. */
@DisabledOnOs(OS.WINDOWS)
class ElideEmbeddedTestFunctionalTest {
    private static final String ALL = "html,markdown,junit,lcov";
    @TempDir Path project;

    private void fixture(String coverage) throws Exception {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'embedded-tests'\n");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file('elide') }
                    test {
                        paths.add('primary')
                        %s
                        reports {
                            html.required.set(true)
                            markdown.required.set(true)
                            junitXml.required.set(true)
                            lcov.required.set(true)
                        }
                    }
                    test('smoke') {
                        paths.add('smoke')
                        reports { html.required.set(true) }
                    }
                }
                """.formatted(coverage));
        writeExecutable();
    }

    private void writeExecutable() throws Exception {
        var executable = project.resolve("elide");
        Files.writeString(executable, """
                #!/bin/sh
                set -eu
                formats='' destination='' coverage=no tap=no
                for arg do
                    case "$arg" in
                        --reports=*) formats="${arg#*=}" ;;
                        --reports-dir=*) destination="${arg#*=}" ;;
                        --reporter=tap) tap=yes ;;
                        --reporter-outfile=*) suites="${arg#*=}" ;;
                        --coverage) coverage=yes ;;
                        primary|smoke|left|right) suite="$arg" ;;
                    esac
                done
                echo "$formats" >> "calls-$suite"
                # Neither subproject can finish until both processes have entered this working directory.
                if [ "$suite" = left ] || [ "$suite" = right ]; then
                    attempts=0
                    until [ -s calls-left ] && [ -s calls-right ]; do
                        if [ "$attempts" -ge 150 ]; then echo "Timed out waiting for both suites" >&2; exit 42; fi
                        sleep 0.1
                        attempts=$((attempts + 1))
                    done
                fi
                test "$ELIDE_TEST_METADATA" = 1
                test "$tap" = yes
                mkdir -p "$suites"
                echo "$suite" > "$suites/fixture.txt"
                if [ "$formats" != none ]; then
                    case "$destination" in /*) ;; *) exit 41 ;; esac
                    mkdir -p "$destination/pages/assets"
                    echo "<link href='assets/theme.css'><h1>$suite</h1>" > "$destination/pages/index.html"
                    echo "/* $suite */" > "$destination/pages/assets/theme.css"
                fi
                case ",$formats," in *,markdown,*) echo "# $suite" > "$destination/summary.md" ;; esac
                case ",$formats," in *,junit,*)
                    echo "<testsuite tests='1'><testcase name='$suite'/></testsuite>" > "$destination/native.xml" ;;
                esac
                case ",$formats," in *,lcov,*) echo "SF:$suite.js" > "$destination/native.info" ;; esac
                complete=true
                if [ -f partial ]; then complete=false; fi
                if [ "$coverage" = yes ]; then
                    echo '{"version":1,"complete":'$complete',"files":[{"engine":"js","path":"primary.js","lines":[{"line":1,"covered":true}]}]}' > "$ELIDE_COVERAGE_REPORT"
                else
                    test -z "${ELIDE_COVERAGE_REPORT:-}"
                fi
                echo "diagnostic $suite" >&2
                echo "ok 1 - $suite"
                echo '1..1'
                if [ "$complete" = false ]; then exit 7; fi
                """);
        assertTrue(executable.toFile().setExecutable(true));
    }

    private GradleRunner runner(String... tasks) {
        var args = new ArrayList<>(List.of(tasks));
        args.addAll(List.of("--parallel", "--max-workers=2", "--offline", "--warning-mode=fail",
                "--configuration-cache", "--configuration-cache-problems=fail"));
        return GradleRunner.create().withGradleVersion("9.9.3").withPluginClasspath()
                .withProjectDir(project.toFile()).withArguments(args);
    }

    @Test
    void concurrentSuitesShareAWorkingDirectoryButIsolateReports() throws Exception {
        writeExecutable();
        Files.writeString(project.resolve("settings.gradle"), "include 'left', 'right'\n");
        var suites = List.of("left", "right");
        for (String suite : suites) {
            var child = Files.createDirectory(project.resolve(suite));
            Files.writeString(child.resolve("build.gradle"), """
                    plugins { id 'dev.elide' }
                    def shared = layout.projectDirectory.dir('..')
                    elide {
                        runtime { executable = shared.file('elide') }
                        test {
                            workingDirectory.set(shared)
                            paths.add('%s')
                            reports { html.required.set(true) }
                        }
                    }
                    """.formatted(suite));
        }
        runner(":left:elideTest", ":right:elideTest").build();
        for (String suite : suites) {
            assertEquals(List.of("html"), Files.readAllLines(project.resolve("calls-" + suite)));
            var reports = project.resolve(suite).resolve("build/reports/elide");
            var asset = reports.resolve("embedded/elideTest/pages/assets/theme.css");
            assertEquals("/* " + suite + " */", Files.readString(asset).strip());
            assertEquals("ok 1 - " + suite + "\n1..1\n", Files.readString(reports.resolve("elideTest/results.tap")));
        }
    }

    @Test
    void runsEachSuiteOnceAndDisablesOnlyItsEmbeddedReports() throws Exception {
        fixture("coverage.set(true)");
        var run = runner("elideTest", "elideTestSmoke");
        run.build();
        var reports = project.resolve("build/reports/elide");
        var embedded = reports.resolve("embedded/elideTest");
        var smoke = reports.resolve("embedded/elideTestSmoke");
        assertEquals(List.of(ALL), Files.readAllLines(project.resolve("calls-primary")));
        assertEquals(List.of("html"), Files.readAllLines(project.resolve("calls-smoke")));
        assertTrue(Files.readString(smoke.resolve("pages/index.html")).contains("smoke"));
        assertFalse(Files.exists(smoke.resolve("native.xml")));
        assertFalse(Files.exists(reports.resolve("elideTestSmoke/coverage/coverage.json")));
        assertEquals("# primary", Files.readString(embedded.resolve("summary.md")).strip());
        assertEquals("SF:primary.js", Files.readString(embedded.resolve("native.info")).strip());
        assertTrue(Files.readString(embedded.resolve("native.xml")).contains("name='primary'"));
        assertGradleReports(reports.resolve("elideTest"));
        var moved = Files.move(embedded, project.resolve("offline copy"));
        var page = Files.readString(moved.resolve("pages/index.html"));
        assertTrue(page.contains("primary") && page.contains("assets/theme.css"));
        assertEquals("/* primary */", Files.readString(moved.resolve("pages/assets/theme.css")).strip());

        var replay = run.build();
        assertTrue(replay.getOutput().contains("Reusing configuration cache"), replay.getOutput());
        assertTrue(Files.isRegularFile(embedded.resolve("native.xml")));
        assertEquals(List.of(ALL, ALL), Files.readAllLines(project.resolve("calls-primary")));
        assertEquals(List.of("html", "html"), Files.readAllLines(project.resolve("calls-smoke")));

        runner("elideTest", "--reports=none").build();
        assertEquals(List.of(ALL, ALL, "none"), Files.readAllLines(project.resolve("calls-primary")));
        if (Files.exists(embedded)) {
            try (var files = Files.walk(embedded)) { assertFalse(files.anyMatch(Files::isRegularFile)); }
        }
        assertTrue(Files.isRegularFile(smoke.resolve("pages/assets/theme.css")));
        assertGradleReports(reports.resolve("elideTest"));
    }

    private static void assertGradleReports(Path portable) throws Exception {
        assertEquals("ok 1 - primary\n1..1\n", Files.readString(portable.resolve("results.tap")));
        assertTrue(Files.readString(portable.resolve("TEST-elideTest.xml")).contains("tests=\"1\""));
        assertTrue(Files.readString(portable.resolve("stderr.log")).contains("diagnostic primary"));
        assertEquals("primary", Files.readString(portable.resolve("suites/fixture.txt")).strip());
        assertTrue(Files.readString(portable.resolve("coverage/lcov.info")).contains("DA:1,1"));
        assertTrue(Files.isRegularFile(portable.resolve("html/index.html")));
    }

    @Test
    void preservesAvailableReportsOnPartialCoverageAndProcessFailure() throws Exception {
        fixture("minimumLineCoverage.set(0.5d)");
        Files.createFile(project.resolve("partial"));
        var failed = runner("elideTest").buildAndFail();
        assertEquals(TaskOutcome.FAILED, failed.task(":elideTest").getOutcome());
        assertEquals(List.of(ALL), Files.readAllLines(project.resolve("calls-primary")));
        var reports = project.resolve("build/reports/elide");
        assertTrue(Files.isRegularFile(reports.resolve("embedded/elideTest/pages/assets/theme.css")));
        assertTrue(Files.isRegularFile(reports.resolve("embedded/elideTest/native.xml")));
        var xml = Files.readString(reports.resolve("elideTest/TEST-elideTest.xml"));
        assertTrue(xml.contains("code 7") && xml.contains("Incomplete Elide coverage"), xml);
        assertTrue(Files.readString(reports.resolve("elideTest/coverage/lcov.info")).contains("DA:1,1"));
    }

    @Test
    void lcovAloneCannotEnableInstrumentation() throws Exception {
        fixture("");
        var failed = runner("elideTest").buildAndFail();
        assertTrue(failed.getOutput().toLowerCase(Locale.ROOT).contains("coverage"), failed.getOutput());
        assertFalse(Files.exists(project.resolve("calls-primary")));
    }
}
