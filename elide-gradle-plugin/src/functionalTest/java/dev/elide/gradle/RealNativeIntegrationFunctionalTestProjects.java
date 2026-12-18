package dev.elide.gradle;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class RealNativeIntegrationFunctionalTestProjects {
    @TempDir Path root;
    private Path executable;

    @BeforeEach void configure() throws Exception {
        executable = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE")).toAbsolutePath();
        var version = new ProcessBuilder(executable.toString(), "--version").start();
        String text = new String(version.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, version.waitFor());
        assumeFalse(text.strip().startsWith("1.6."), "Project graph discovery requires Elide 1.7");
        write("settings.gradle.kts", "rootProject.name = \"projects\"");
        write("elide.pkl", "amends \"elide:project.pkl\"\nname = \"multi\"\nworkspace { members { \"web\" } }");
        write("web/elide.pkl", """
                amends "elide:project.pkl"
                name = "front"
                extensions { "file:build.js" }
                """);
        write("web/build.js", """
                import { appendFileSync } from 'node:fs';
                export default ({task}) => {
                    task("prepare", {description: "nonexported description"}, () => appendFileSync("runs", "A"));
                    task("say-hi", {dependsOn: ["prepare"]}, () => appendFileSync("runs", "B"));
                }
                """);
        write("tools/elide.pkl", """
                amends "elide:project.pkl"
                name = build.flags.string("title") ?? "fallback"
                extensions { "file:tools.js" }
                """);
        write("tools/tools.js", """
                import { writeFileSync } from 'node:fs';
                export default ({task}) => {
                    task("generate", {}, () => writeFileSync("generated.txt", "Hello from Elide"));
                }
                """);
    }

    private void write(String file, String text) throws Exception {
        Path location = root.resolve(file);
        Files.createDirectories(location.getParent());
        Files.writeString(location, text);
    }

    private void script(String block) throws Exception {
        write("build.gradle.kts", """
                plugins { id("dev.elide") }
                elide {
                    runtime { executable = layout.projectDirectory.file("%s") }
                }
                """.formatted(executable.toString().replace('\\', '/').replace("$", "\\$")) + block);
    }

    private GradleRunner run(String... args) {
        var flags = new ArrayList<>(List.of("--offline", "--warning-mode=fail", "--configuration-cache",
                "--configuration-cache-problems=fail", "--build-cache", "--max-workers=2", "--stacktrace"));
        flags.addAll(List.of(args));
        return GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath().withArguments(flags);
    }

    private JsonObject json(String name) throws Exception {
        return JsonParser.parseString(Files.readString(root.resolve("build/reports/elide/project/" + name)))
                .getAsJsonObject();
    }

    @Test void workspaceDiscoveryShowsRealEdgesThenRunsTheRequestedTargetOnce() throws Exception {
        script("");
        var listing = run("elideProjectTasks", "--target=front:say-hi", "--json");
        var first = listing.build();
        assertNull(first.task(":elideBuild"));
        var model = json("tasks.json");
        assertTrue(first.getOutput().contains(model.toString()), first.getOutput());
        var graph = model.getAsJsonObject("graph");
        assertEquals("multi", graph.get("project").getAsString());
        var nodes = graph.getAsJsonArray("nodes");
        assertEquals(2, nodes.size());
        assertEquals("front:prepare", nodes.get(1).getAsJsonObject().getAsJsonArray("prerequisites")
                .get(0).getAsString());
        var path = model.getAsJsonObject("tasks").getAsJsonObject("front:say-hi").get("path").getAsString();
        assertEquals(":elideBuild.front+say-hi", path);
        assertFalse(model.toString().contains("nonexported description"));
        assertFalse(Files.exists(root.resolve("runs")));
        var target = run(path);
        var executed = target.build();
        assertEquals(TaskOutcome.SUCCESS, executed.task(path).getOutcome());
        assertNull(executed.task(":elideBuild.front+prepare"));
        assertEquals("AB", Files.readString(root.resolve("runs")));
        assertTrue(target.build().getOutput().contains("Reusing configuration cache"));
        assertEquals("ABAB", Files.readString(root.resolve("runs")));
        var failure = run("elideProjectTasks", "--target=front:unknown").buildAndFail();
        assertTrue(failure.getOutput().contains("build/graph"));
        assertEquals(model, json("tasks.json"));
    }

    @Test void importsTargetsOnDemandAndConsumesNestedReportsAndArtifacts() throws Exception {
        script("""
                val tools = elide.includeProject("utils") {
                    directory.set(layout.projectDirectory.dir("tools"))
                    flags.put("title", "helpers")
                    importTargets()
                }
                """);
        var inventory = run("elideTargets", "--json");
        assertFalse(inventory.build().getOutput().contains("elideBuildUtils.generate"));
        var listed = run("elideProjectTasksUtils", "--graph", "elideProjectInfoUtils", "elideProjectExportUtils");
        var first = listed.build();
        assertNull(first.task(":elideInstall"));
        assertNull(first.task(":elideBuildUtils"));
        assertEquals("helpers", json("utils/info.json").get("name").getAsString());
        assertEquals("helpers", json("utils/export.json").get("name").getAsString());
        assertEquals("helpers", json("utils/tasks.json").getAsJsonObject("graph").get("project").getAsString());
        assertTrue(inventory.build().getOutput().contains("elideBuildUtils.generate"));
        assertTrue(inventory.build().getOutput().contains("Reusing configuration cache"));
        script("""
                val tools = elide.includeProject("utils") {
                    directory.set(layout.projectDirectory.dir("tools"))
                    val generate = target("generate") {
                        artifacts.from(layout.projectDirectory.file("tools/generated.txt"))
                    }
                    check(generate === target(":generate"))
                }
                val generated = tools.target("generate")
                tasks.register<Sync>("consume") {
                    from(generated.map { it.artifacts })
                    into(layout.buildDirectory.dir("staged"))
                }
                """);
        var build = run("consume");
        var result = build.build();
        assertEquals(TaskOutcome.SUCCESS, result.task(":elideBuildUtils.generate").getOutcome());
        assertNull(result.task(":elideBuildUtils"));
        assertEquals("Hello from Elide", Files.readString(root.resolve("build/staged/generated.txt")));
        assertTrue(build.build().getOutput().contains("Reusing configuration cache"));
    }
}
