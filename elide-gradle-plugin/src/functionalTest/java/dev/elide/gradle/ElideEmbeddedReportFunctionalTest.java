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

/** Single-run streams and embedded trees using the CLI contract in elide-dev/runtime#4043. */
@DisabledOnOs(OS.WINDOWS)
class ElideEmbeddedReportFunctionalTest {
    @TempDir Path temp;

    private Path project(String name, String extra) throws Exception {
        var root = Files.createDirectories(temp.resolve(name));
        Files.writeString(root.resolve("settings.gradle"), """
                rootProject.name = 'consumer'
                buildCache { local { directory = file('../shared') } }
                """);
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/file.js"), "const a = 2;");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file('elide') }
                }
                """ + extra);
        var executable = root.resolve("elide");
        Files.writeString(executable, """
                #!/bin/sh
                set -eu
                mode=default dest='' cmd='' json='' events=''
                for token do
                    case "$token" in
                        check|build) cmd="$token" ;;
                        --format=json) json=1 ;;
                        --progress=json) events=1 ;;
                        --reports=*) mode="${token#*=}" ;;
                        --reports-dir=*) dest="${token#*=}" ;;
                    esac
                done
                echo "$cmd $mode" >> calls
                case "$mode" in
                    none|default) test -z "$dest" ;;
                    *)
                      test -n "$dest"
                      test ! -f "$dest/index.html"
                      if [ ! -e omit ]; then
                        mkdir -p "$dest/assets"
                        echo "<link href='assets/style.css'><h1>$cmd</h1>" > "$dest/index.html"
                        echo 'body {color: blue}' > "$dest/assets/style.css"
                        list='{"kind":"fixture","format":"html","path":"index.html"}'
                        case ",$mode," in *,sarif,*)
                          echo '{"version":"2.1.0","runs":[]}' > "$dest/native.sarif"
                          list="$list"',{"kind":"check","format":"sarif","path":"native.sarif"}' ;;
                        esac
                        complete=true
                        if [ -e partial ]; then complete=false; fi
                        if [ -e empty ]; then list=''; fi
                        echo '{"schemaVersion":1,"complete":'$complete',"outcome":"success","reports":['"$list"']}' > "$dest/reports.json"
                      fi ;;
                esac
                case "$cmd" in
                    build)
                        test "$events" = 1
                        echo '{"type":"build-started","plannedTasks":1}' >&2
                        if [ -f fail ]; then echo 'target failed' >&2; exit 5; fi ;;
                    check)
                        test "$json" = 1
                        if [ -f fail ]; then
                            echo '{"version":1,"tools":[],"findings":[{"tool":"js","rule":"style","severity":"error","message":"found","path":"src/file.js"}]}'
                            exit 1
                        fi
                        echo '{"version":1,"tools":[],"findings":[]}' ;;
                esac
                """);
        assertTrue(executable.toFile().setExecutable(true));
        return root;
    }

    private GradleRunner runner(String version, Path root, String... tasks) {
        var args = new ArrayList<>(List.of("--configuration-cache", "--configuration-cache-problems=fail",
                "--build-cache", "--offline", "--max-workers=2", "--warning-mode=fail"));
        args.addAll(List.of(tasks));
        return GradleRunner.create().withGradleVersion(version).withPluginClasspath()
                .withProjectDir(root.toFile()).withArguments(args);
    }

    @ParameterizedTest
    @MethodSource("dev.elide.gradle.GradleConsumers#versions")
    void providerSelectsOneProducerAndCachesOnlyOptedInPortableReports(String version) throws Exception {
        String config = """
                elide {
                    checks {
                        closedInputs.set(true)
                        cacheEmbeddedReports.set(true)
                        reports { sarif.required.set(true); html.required.set(true) }
                    }
                    build { throw new AssertionError('unused build realized') }
                }
                def analysis = tasks.named('elideAnalyze')
                def disabledSuite = tasks.named('elideTest')
                elide {
                    reportIndex {
                        from(analysis)
                        from(disabledSuite)
                    }
                }
                """;
        var root = project("first", config);
        var run = runner(version, root, "elideReportIndex", "elideCheck");
        var first = run.build();
        assertNull(first.task(":elideBuild"));
        assertNull(first.task(":elideTest"));
        assertEquals(List.of("check html,sarif"), Files.readAllLines(root.resolve("calls")));
        var replay = run.build();
        assertTrue(replay.getOutput().contains("Reusing configuration cache"));
        assertEquals(TaskOutcome.UP_TO_DATE, replay.task(":elideAnalyze").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, replay.task(":elideReportIndex").getOutcome());
        var second = project("relocated checkout", config);
        var cached = runner(version, second, "elideReportIndex", "elideCheck").build();
        assertEquals(TaskOutcome.FROM_CACHE, cached.task(":elideAnalyze").getOutcome(), cached.getOutput());
        assertFalse(Files.exists(second.resolve("calls")));
        var reports = second.resolve("build/reports/elide");
        assertTrue(Files.isRegularFile(reports.resolve("check/check.sarif")));
        assertTrue(Files.isRegularFile(reports.resolve("index/elideAnalyze/native.sarif")));
        assertTrue(Files.readString(reports.resolve("index/elideAnalyze/index.html")).contains("assets/style.css"));
        assertTrue(Files.readString(reports.resolve("index/elideAnalyze/assets/style.css")).contains("blue"));
        assertFalse(Files.readString(reports.resolve("index/index.html")).contains(root.toString()));
        runner(version, second, "elideAnalyze", "--reports=html").build();
        assertFalse(Files.exists(reports.resolve("embedded/elideAnalyze/native.sarif")));
        assertEquals(List.of("check html"), Files.readAllLines(second.resolve("calls")));
    }

    @Test void cachingNativeAttachmentsRequiresAnExplicitOptIn() throws Exception {
        String config = "elide { checks { closedInputs.set(true); reports { html.required.set(true) } } }";
        runner("9.9.3", project("one", config), "elideAnalyze").build();
        var root = project("two", config);
        var result = runner("9.9.3", root, "elideAnalyze").build();
        assertEquals(TaskOutcome.SUCCESS, result.task(":elideAnalyze").getOutcome());
        assertEquals(List.of("check html"), Files.readAllLines(root.resolve("calls")));
    }

    @ParameterizedTest
    @MethodSource("dev.elide.gradle.GradleConsumers#versions")
    void indexSkipsDisabledAndUnconfiguredProducers(String version) throws Exception {
        var root = project("disabled", """
                def analysis = tasks.named('elideAnalyze')
                def buildTarget = tasks.named('elideBuild')
                elide {
                    checks { reports { none() } }
                    reportIndex {
                        from(analysis)
                        from(buildTarget)
                    }
                }
                """);
        var run = runner(version, root, "elideReportIndex");
        var result = run.build();
        assertNull(result.task(":elideAnalyze"));
        assertNull(result.task(":elideBuild"));
        assertTrue(Files.readString(root.resolve("build/reports/elide/index/index.html"))
                .contains("No reports selected"));
        assertEquals(TaskOutcome.UP_TO_DATE, run.build().task(":elideReportIndex").getOutcome());
        assertFalse(Files.exists(root.resolve("calls")));
    }

    @Test void conflictingPathsAndUnownedFilesAreRejectedBeforeLaunching() throws Exception {
        Path root = project("conflict", "elide { build { artifacts.from(file('build/dist/future.jar')) } }");
        Files.createDirectories(root.resolve("build/public"));
        Files.writeString(root.resolve("build/public/notes.txt"), "keep");
        for (String directory : List.of("build/public", "build/reports/elide/elideBuild", "build", "build/dist")) {
            runner("9.9.3", root, "elideBuild", "--reports=all", "--reports-dir=" + directory).buildAndFail();
        }
        runner("9.9.3", root, "elideAnalyze", "--reports=html", "--reports-dir=src/generated").buildAndFail();
        Path alias = Files.createSymbolicLink(temp.resolve("alias"), Files.createDirectory(temp.resolve("external")));
        var external = runner("9.9.3", root, "elideBuild", "--reports=all",
                "--reports-dir=" + alias.resolve("nested")).buildAndFail();
        assertTrue(external.getOutput().contains("symbolic links"), external.getOutput());
        assertEquals("keep", Files.readString(root.resolve("build/public/notes.txt")));
        assertFalse(Files.exists(root.resolve("calls")));
    }

    @Test void ownershipIsSpecificToTheRequestedDirectory() throws Exception {
        Path root = project("redirect", "");
        var first = runner("9.9.3", root, "elideBuild", "--reports=html", "--reports-dir=build/first");
        first.build();
        var original = root.resolve("build/first/index.html");
        var copy = Files.createDirectories(root.resolve("build/second")).resolve("index.html");
        Files.copy(original, copy);
        var second = runner("9.9.3", root, "elideBuild", "--reports=html", "--reports-dir=build/second");
        assertTrue(second.buildAndFail().getOutput().contains("unrecognized or edited"));
        assertEquals(Files.readString(original), Files.readString(copy));
        Files.delete(copy);
        second.build();
        first.build();
        assertEquals(List.of("build html", "build html", "build html"), Files.readAllLines(root.resolve("calls")));
    }

    @Test void emptyAnalysisCannotPublishAnUnownedReport() throws Exception {
        Path root = project("empty-analysis", """
                def analysis = tasks.named('elideAnalyze')
                elide {
                    checks { reports { all() } }
                    reportIndex { from(analysis) }
                }
                """);
        Files.delete(root.resolve("src/file.js"));
        Files.delete(root.resolve("src"));
        var stale = Files.createDirectories(root.resolve("build/reports/elide/embedded/elideAnalyze")).resolve("old.md");
        Files.writeString(stale, "unrelated");
        var index = runner("9.9.3", root, "elideReportIndex");
        assertTrue(index.buildAndFail().getOutput().contains("unrecognized or edited"));
        assertEquals("unrelated", Files.readString(stale));
        Files.delete(stale);
        index.build();
        assertFalse(Files.exists(root.resolve("calls")));
        assertFalse(Files.exists(root.resolve("build/reports/elide/index/elideAnalyze/old.md")));
    }

    @Test void allRequiresAtLeastOneEntryWhenTheRuntimeSuppliesAnIndex() throws Exception {
        Path root = project("empty-manifest", "");
        Files.createFile(root.resolve("empty"));
        var result = runner("9.9.3", root, "elideBuild", "--reports=all").buildAndFail();
        assertTrue(result.getOutput().contains("Empty Elide report index"), result.getOutput());
    }

    @Test void rawProgressAndFailureSurviveWithCustomOutputAndNamedTargets() throws Exception {
        Path root = project("build", """
                elide { target('compile') { reports { all() } } }
                """);
        var run = runner("9.9.3", root, "elideBuild.compile", "--reports-dir=build/special root");
        run.build();
        var output = root.resolve("build/special root/index.html");
        assertTrue(Files.isRegularFile(output));
        Files.createFile(root.resolve("fail"));
        var failure = run.buildAndFail();
        assertTrue(failure.getOutput().contains("exit code 5"), failure.getOutput());
        assertTrue(Files.readString(output).contains(">build<"));
        assertTrue(Files.readString(root.resolve("build/reports/elide/elideBuild.compile/events.jsonl"))
                .contains("build-started"));
        assertEquals(List.of("build all", "build all"), Files.readAllLines(root.resolve("calls")));
    }

    @Test void reportsRemainAvailableWhenGradleFailsVerification() throws Exception {
        Path root = project("verification", "elide { checks { reports { formats.set('html,sarif') } } }");
        Files.createFile(root.resolve("fail"));
        var failure = runner("9.9.3", root, "elideCheck").buildAndFail();
        assertEquals(TaskOutcome.SUCCESS, failure.task(":elideAnalyze").getOutcome());
        assertEquals(TaskOutcome.FAILED, failure.task(":elideCheck").getOutcome());
        assertTrue(Files.isRegularFile(root.resolve("build/reports/elide/embedded/elideAnalyze/native.sarif")));
        assertTrue(Files.readString(root.resolve("build/reports/elide/check/check.sarif")).contains("found"));
        assertEquals(List.of("check html,sarif"), Files.readAllLines(root.resolve("calls")));
    }

    @Test void requiresACompleteReportAndProtectsLocalEdits() throws Exception {
        Path root = project("partial", "");
        var run = runner("9.9.3", root, "elideBuild", "--reports=html");
        Files.createFile(root.resolve("omit"));
        assertTrue(run.buildAndFail().getOutput().contains("produced no embedded reports"));
        Files.delete(root.resolve("omit"));
        Files.createFile(root.resolve("partial"));
        assertTrue(run.buildAndFail().getOutput().contains("Incomplete Elide report set"));
        var html = root.resolve("build/reports/elide/embedded/elideBuild/index.html");
        Files.writeString(html, "edited");
        assertTrue(run.buildAndFail().getOutput().contains("unrecognized or edited"));
        assertEquals("edited", Files.readString(html));
        assertEquals(2, Files.readAllLines(root.resolve("calls")).size());
    }

    @Test void noFlagsByDefaultAndInvalidSelectionsDoNotStartRuntime() throws Exception {
        Path root = project("default", "");
        runner("9.9.3", root, "elideBuild", "elideAnalyze").build();
        assertTrue(Files.readAllLines(root.resolve("calls")).containsAll(List.of("build default", "check default")));
        assertFalse(Files.exists(root.resolve("build/reports/elide/embedded")));
        for (String value : List.of("none,html", "json", "html,", "junit")) {
            runner("9.9.3", root, "elideAnalyze", "--reports=" + value).buildAndFail();
        }
        for (String value : List.of("reports=all", "reports-dir=other")) {
            runner("9.9.3", root, "elideBuild.compile", "--option=" + value).buildAndFail();
        }
        assertEquals(2, Files.readAllLines(root.resolve("calls")).size());
    }
}
