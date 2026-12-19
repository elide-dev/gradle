package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ElideReportIndexFunctionalTest {
    @TempDir Path project;

    private Path write(String file, String contents) throws IOException {
        Path path = project.resolve(file);
        Files.createDirectories(path.getParent());
        return Files.writeString(path, contents);
    }

    private GradleRunner runner(String inputs) throws IOException {
        write("settings.gradle", "rootProject.name = 'report-index'");
        write("build.gradle", """
                plugins { id 'dev.elide' }

                abstract class Producer extends DefaultTask {
                    @OutputDirectory abstract DirectoryProperty getReports()
                    @TaskAction void emit() { reports.file('summary.md').get().asFile.text = 'Results' }
                }
                def selected = tasks.register('selected', Producer) {
                    reports.set(layout.buildDirectory.dir('runs/selected'))
                }
                tasks.register('otherSuite') { throw new AssertionError('unused task was realized') }
                tasks.register('bundleReports', dev.elide.gradle.ElideReportIndex) {
                    destinationDirectory.set(layout.buildDirectory.dir('bundle'))
                    %s
                }
                """.formatted(inputs));
        // Fixture files change between consecutive TestKit runs, before file watchers necessarily deliver events.
        return GradleRunner.create().withPluginClasspath().withProjectDir(project.toFile()).withArguments(
                "bundleReports", "--offline", "--no-watch-fs", "--build-cache", "--configuration-cache", "--max-workers=2",
                "--configuration-cache-problems=fail", "--warning-mode=fail");
    }

    @ParameterizedTest
    @ValueSource(strings = {"7.4.2", "9.9.3"})
    void bundlesOnlySelectedTreesWithPortableLinksAndExplicitOutcome(String version) throws IOException {
        write("suite & checks/reports.json", """
                {"schemaVersion":1,"outcome":"failed <unsafe>","complete":false,"reports":[
                    {"kind":"check <unsafe>","format":"html","path":"tests/results #1.html"}]}
                """);
        write("suite & checks/tests/results #1.html", "<link rel=\"stylesheet\" href=\"assets/theme.css\">");
        write("suite & checks/tests/assets/theme.css", "body{color:black}");
        write("otherSuite/unused.html", "not selected");
        var run = runner("reportDirectories.from(selected.flatMap { it.reports }, file('suite & checks'))")
                .withGradleVersion(version);
        var first = run.build();
        assertEquals(TaskOutcome.SUCCESS, first.task(":selected").getOutcome());
        assertNull(first.task(":otherSuite"));
        var repeat = run.build();
        assertTrue(repeat.getOutput().contains("Reusing configuration cache"), repeat.getOutput());
        assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(":bundleReports").getOutcome());

        var relocated = Files.move(project.resolve("build/bundle"), project.resolve("offline"));
        var index = Files.readString(relocated.resolve("index.html"));
        assertTrue(index.contains("suite &amp; checks"), index);
        assertTrue(index.contains("failed &lt;unsafe&gt; · incomplete"), index);
        assertTrue(index.contains("check &lt;unsafe&gt;"), index);
        assertTrue(index.contains("suite%20%26%20checks/tests/results%20%231.html"), index);
        assertTrue(index.contains("selected/summary.md"), index);
        assertFalse(index.contains("otherSuite"));
        assertFalse(index.contains(project.toString()));
        var links = Pattern.compile("href=\"([^\"]+)\"").matcher(index);
        while (links.find()) {
            var target = Path.of(relocated.toUri().resolve(links.group(1)));
            assertTrue(target.startsWith(relocated) && Files.isRegularFile(target), target.toString());
        }
        assertEquals("body{color:black}", Files.readString(relocated.resolve("suite & checks/tests/assets/theme.css")));
        assertEquals(TaskOutcome.SUCCESS, run.build().task(":bundleReports").getOutcome());
    }

    @Test
    void invalidatesSwappedFilesAndRenamedOrRemovedRoots() throws IOException {
        write("a/index.html", "alpha");
        write("b/index.html", "B");
        var run = runner("reportDirectories.from('a', 'b')");
        run.build();
        write("a/index.html", "B");
        write("b/index.html", "alpha");
        assertEquals(TaskOutcome.SUCCESS, run.build().task(":bundleReports").getOutcome());
        var output = project.resolve("build/bundle");
        assertEquals("B", Files.readString(output.resolve("a/index.html")));
        assertEquals("alpha", Files.readString(output.resolve("b/index.html")));
        Files.move(project.resolve("a"), project.resolve("renamed"));
        var renamed = runner("reportDirectories.from('renamed', 'b')");
        var change = renamed.build();
        assertEquals(TaskOutcome.SUCCESS, change.task(":bundleReports").getOutcome(), change.getOutput());
        assertFalse(Files.exists(output.resolve("a")));
        assertTrue(Files.exists(output.resolve("renamed/index.html")));
        Files.delete(project.resolve("b/index.html"));
        renamed.build();
        assertFalse(Files.exists(output.resolve("b/index.html")));
        runner("").build();
        assertFalse(Files.exists(output.resolve("renamed")));
        assertTrue(Files.readString(output.resolve("index.html")).contains("No reports selected"));
    }

    @Test
    void rejectsOverlapsAndConflictingTaskNames() throws IOException {
        write("a/suite/result.html", "safe");
        write("b/suite/result.html", "another suite");
        var collision = runner("reportDirectories.from('a/suite', 'b/suite')").buildAndFail();
        assertTrue(collision.getOutput().contains("distinct report directory names"), collision.getOutput());
        for (String inputs : new String[]{"'a', 'a/suite'", "'build/bundle/nested'", "'build'"}) {
            var overlap = runner("reportDirectories.from(" + inputs + ")").buildAndFail();
            assertTrue(overlap.getOutput().contains("must not overlap"), overlap.getOutput());
        }
        assertEquals("safe", Files.readString(project.resolve("a/suite/result.html")));
    }

    @Test
    void rejectsUntrackedOutputEvenWhenInputsAreUnchanged() throws IOException {
        write("suite/report.md", "original");
        var run = runner("reportDirectories.from('suite')");
        run.build();
        assertEquals(TaskOutcome.UP_TO_DATE, run.build().task(":bundleReports").getOutcome());

        var unrelated = write("build/bundle/suite/private-note.txt", "keep");
        var failure = run.buildAndFail();
        assertTrue(failure.getOutput().contains("unrecognized or edited files"), failure.getOutput());
        assertEquals("keep", Files.readString(unrelated));
        assertEquals("original", Files.readString(project.resolve("build/bundle/suite/report.md")));
    }

    @Test
    void invalidManifestAndUnrelatedOutputFilesCannotEraseThePreviousBundle() throws IOException {
        write("suite/report.md", "first run");
        var run = runner("reportDirectories.from('suite')");
        run.build();
        var manifest = write("suite/reports.json", """
                {"schemaVersion":1,"outcome":"ok","complete":true,
                 "reports":[{"kind":"test","format":"html","path":"../elsewhere"}]}
                """);
        write("suite/report.md", "second run");
        assertTrue(run.buildAndFail().getOutput().contains("reports.json"));
        var copy = project.resolve("build/bundle/suite/report.md");
        assertEquals("first run", Files.readString(copy));
        Files.delete(manifest);
        var unrelated = write("build/bundle/suite/user-note.txt", "keep");
        assertTrue(run.buildAndFail().getOutput().contains("dedicated output directory"));
        assertEquals("keep", Files.readString(unrelated));
        assertEquals("first run", Files.readString(copy));
        Files.delete(unrelated);
        Files.writeString(copy, "user edit");
        assertTrue(run.buildAndFail().getOutput().contains("edited files"));
        assertEquals("user edit", Files.readString(copy));
        Files.delete(copy);
        run.build();
        assertEquals("second run", Files.readString(copy));
    }

    @Test
    void rejectsSymbolicLinksEvenWhenContentsAreIdentical() throws IOException {
        var original = write("suite/report.md", "unchanged");
        var external = write("other/report.md", "unchanged");
        var run = runner("reportDirectories.from('suite')");
        run.build();
        Files.delete(original);
        try {
            Files.createSymbolicLink(original, external);
        } catch (UnsupportedOperationException | IOException denied) {
            assumeTrue(false, "Symbolic links unavailable on this platform");
        }
        var failure = run.buildAndFail();
        assertTrue(failure.getOutput().contains("symbolic link"), failure.getOutput());
        assertEquals("unchanged", Files.readString(external));
    }
}
