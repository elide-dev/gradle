package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyComparisonFunctionalTest {
    @TempDir Path directory;

    @Test
    void comparesMainArtifactsChecksumsAndScopesWithoutInstalling() throws Exception {
        var project = Files.createDirectories(directory.resolve("nested"));
        Files.writeString(project.resolve("elide.pkl"), "fixture");
        String executable = PlatformFixture.executableNameFor("elide", System.getProperty("os.name"));
        Path fixture = directory.resolve(executable);
        Files.writeString(fixture, PlatformFixture.isWindows() ? """
                @echo off
                if not "%~1"=="project" exit /b 1
                if not "%~2"=="lock" exit /b 1
                type lock-input.json
                """ : """
                #!/bin/sh
                test "$*" = "project lock" || exit 1
                cat lock-input.json
                """);
        if (!PlatformFixture.isWindows()) assertTrue(fixture.toFile().setExecutable(true));

        Files.writeString(directory.resolve("settings.gradle"), """
                rootProject.name = 'comparison'
                buildCache { local { directory = file('cache') } }
                """);
        Files.writeString(directory.resolve("build.gradle"), """
                plugins { id 'java'; id 'dev.elide' }
                elide {
                    runtime.executable = layout.projectDirectory.file('%s')
                    manifest.set(layout.projectDirectory.file('nested/elide.pkl'))
                }
                repositories { maven { url = uri('repo') } }
                dependencies {
                    for (name in ['aligned', 'changed', 'newer', 'gradle', 'unpinned']) {
                        implementation "fixture:${name}:1"
                    }
                    implementation files('local.jar')
                }
                """.formatted(executable));
        for (String name : List.of("aligned", "changed", "newer", "gradle", "unpinned")) {
            module(name);
        }
        Files.writeString(directory.resolve("local.jar"), "local");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("fixture".getBytes()));
        Path lock = project.resolve("lock-input.json");
        String graph = """
                {"version":1, "artifacts":[
                  %s, %s, %s, %s, %s, %s
                ]}
                """.formatted(artifact("aligned", "1", "main:compile", digest),
                artifact("changed", "1", "main:runtime", "0".repeat(64)),
                artifact("newer", "2", "main:compile", digest),
                artifact("elide", "1", "main:compile", digest),
                artifact("unpinned", "1", "main:runtime", null),
                artifact("ignored-test", "3", "test:compile", digest));
        Files.writeString(lock, graph);
        Path report = directory.resolve("build/reports/elide/project/dependencies.json");
        var first = run("elideCompareDependencies").build();
        assertNull(first.task(":elideInstall"));
        assertFalse(Files.exists(project.resolve(".dev")));
        assertEquals(graph, Files.readString(directory.resolve("build/reports/elide/project/lock.json")));
        String json = Files.readString(report);
        assertFalse(json.contains(directory.toString()));
        assertFalse(json.contains("ignored-test"));
        assertTrue(json.contains("\"ignoredLocalArtifacts\": 1"));
        assertRow(json, "aligned", "match");
        assertRow(json, "changed", "checksum-mismatch");
        assertRow(json, "newer", "version-mismatch");
        assertRow(json, "elide", "elide-only");
        assertRow(json, "gradle", "gradle-only");
        assertRow(json, "unpinned", "unverified");

        var reused = run("elideCompareDependencies").build();
        assertTrue(reused.getOutput().contains("Reusing configuration cache"), reused.getOutput());
        assertEquals(TaskOutcome.UP_TO_DATE, reused.task(":elideCompareDependencies").getOutcome());
        assertEquals(TaskOutcome.FROM_CACHE, run("clean", "elideCompareDependencies").build()
                .task(":elideCompareDependencies").getOutcome());
        assertEquals(json, Files.readString(report));

        Files.writeString(lock, "{\"version\":2,\"graphs\":{\"second\":" + graph
                + ",\"first\":{\"version\":1,\"artifacts\":[]}}}");
        var changed = run("elideCompareDependencies").build();
        assertEquals(TaskOutcome.SUCCESS, changed.task(":elideCompareDependencies").getOutcome());
        var graphs = Files.readString(report);
        assertTrue(graphs.contains("\"first\"") && graphs.contains("\"second\""));
        assertTrue(graphs.indexOf("\"first\"") < graphs.indexOf("\"second\""));
        assertRow(graphs, "aligned", "gradle-only");
        assertRow(graphs, "aligned", "match");

        Files.writeString(lock, "{\"version\":3}");
        assertTrue(run("elideCompareDependencies").buildAndFail().getOutput().contains("Unsupported Elide Maven lock"));
    }

    private static void assertRow(String json, String name, String status) {
        assertTrue(json.replaceAll("\\s+", "").contains("\"module\":\"fixture:" + name
                + "\",\"status\":\"" + status + "\""), json);
    }

    private static String artifact(String name, String version, String usage, String digest) {
        return """
                {"group":"fixture","artifact":"%s","version":"%s","usages":["%s"],
                 "files":[{"packaging":"jar"%s},{"packaging":"jar","classifier":"sources","sha256":"%s"}]}
                """.formatted(name, version, usage, digest == null ? "" : ",\"sha256\":\"" + digest + "\"", "f".repeat(64));
    }

    private void module(String name) throws IOException {
        var folder = Files.createDirectories(directory.resolve("repo/fixture/" + name + "/1"));
        Files.writeString(folder.resolve(name + "-1.pom"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>fixture</groupId>
                <artifactId>%s</artifactId><version>1</version></project>
                """.formatted(name));
        Files.writeString(folder.resolve(name + "-1.jar"), "fixture");
    }

    private GradleRunner run(String... tasks) {
        var args = new ArrayList<>(List.of(tasks));
        args.addAll(List.of("--build-cache", "--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--offline", "--max-workers=2"));
        return GradleRunner.create().withPluginClasspath().withProjectDir(directory.toFile()).withArguments(args);
    }
}
