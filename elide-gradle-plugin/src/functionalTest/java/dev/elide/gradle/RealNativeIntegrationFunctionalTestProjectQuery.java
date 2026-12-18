package dev.elide.gradle;

import com.google.gson.JsonParser;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class RealNativeIntegrationFunctionalTestProjectQuery {
    @Test
    void queriesTheSelectedProjectAndPreservesReportsOnFailure(@TempDir Path root) throws Exception {
        Path runtime = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE")).toAbsolutePath();
        var version = new ProcessBuilder(runtime.toString(), "--version").start();
        String reported = new String(version.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, version.waitFor());
        assumeFalse(reported.strip().startsWith("1.6."), "Project reports require Elide 1.7");

        Path nested = Files.createDirectories(root.resolve("nested project"));
        Path manifest = nested.resolve("elide.pkl");
        Files.writeString(root.resolve("elide.pkl"), "The root manifest must never be queried.");
        Files.writeString(manifest, """
                amends "elide:project.pkl"
                name = build.flags.string("title") ?? "selected-project"
                version = "1.2.3"
                """);
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'project-query'\n");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    manifest.set(layout.projectDirectory.file('nested project/elide.pkl'))
                    runtime { executable = layout.projectDirectory.file('%s') }
                }
                elideProjectInfo { flags.put('title', 'flagged-project') }
                tasks.register('projectText', dev.elide.gradle.ElideProjectQuery) {
                    workingDirectory.set(layout.projectDirectory.dir('nested project'))
                    operation.set('info')
                    format.set('text')
                    outputFile.set(layout.buildDirectory.file('reports/elide/project/info.txt'))
                }
                tasks.register('copyProjectInfo', Copy) {
                    from(tasks.named('elideProjectInfo').flatMap { it.outputFile })
                    into(layout.buildDirectory.dir('copied'))
                }
                """.formatted(runtime.toString().replace("\\", "/").replace("'", "\\'")));
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(root.toFile())
                .withArguments("copyProjectInfo", "elideProjectAdvice", "elideProjectPom", "elideProjectIdea", "projectText",
                        "--offline", "--build-cache", "--configuration-cache", "--configuration-cache-problems=fail",
                        "--max-workers=2", "--warning-mode=fail");
        var first = runner.build();
        assertNull(first.task(":elideInstall"));
        assertNull(first.task(":elideBuild"));
        Path reports = root.resolve("build/reports/elide/project");
        var info = JsonParser.parseString(Files.readString(root.resolve("build/copied/info.json"))).getAsJsonObject();
        assertEquals("flagged-project", info.get("name").getAsString());
        assertEquals(nested.toRealPath(), Path.of(info.get("root").getAsString()).toRealPath());
        assertTrue(Files.readString(reports.resolve("info.txt")).contains("selected-project"));
        var advice = Files.readString(reports.resolve("advice.md"));
        assertTrue(advice.contains("## Project Advice") && advice.contains("selected-project"));
        var pom = Files.readString(reports.resolve("pom.xml"));
        assertTrue(pom.contains("<artifactId>selected-project</artifactId>"));
        assertTrue(pom.contains("<version>1.2.3</version>"));
        var idea = JsonParser.parseString(Files.readString(reports.resolve("intellij.json"))).getAsJsonObject();
        assertEquals("elide.intellij.workspace", idea.get("format").getAsString());
        assertEquals("selected-project", idea.get("name").getAsString());

        var repeat = runner.build();
        assertTrue(repeat.getOutput().contains("Reusing configuration cache"), repeat.getOutput());
        assertEquals(TaskOutcome.SUCCESS, repeat.task(":elideProjectInfo").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(":copyProjectInfo").getOutcome());
        Path previous = reports.resolve("info.json");
        byte[] published = Files.readAllBytes(previous);
        Files.writeString(manifest, "Invalid manifest");
        var failure = runner.withArguments("elideProjectInfo", "--offline", "--configuration-cache",
                "--configuration-cache-problems=fail", "--max-workers=2", "--warning-mode=fail").buildAndFail();
        assertEquals(TaskOutcome.FAILED, failure.task(":elideProjectInfo").getOutcome());
        assertArrayEquals(published, Files.readAllBytes(previous));
    }
}
