package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class RealNativeIntegrationFunctionalTestTargets {
    @TempDir Path project;

    private GradleRunner consumer(String script, String... tasks) throws Exception {
        var tool = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE")).toAbsolutePath();
        Process version = new ProcessBuilder(tool.toString(), "--version").start();
        String output = new String(version.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, version.waitFor());
        assumeFalse(output.strip().startsWith("1.6."), "Named web builds and TAP require Elide 1.7");
        write("settings.gradle.kts", "rootProject.name = \"targets\"");
        write("build.gradle.kts", """
                import java.time.Duration
                plugins { java; id("dev.elide") }
                elide {
                    compiler = false
                    runtime { executable = layout.projectDirectory.file("%s") }
                }
                """.formatted(tool.toString().replace('\\', '/').replace("$", "\\$")) + script);
        var args = new ArrayList<>(List.of("--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--build-cache", "--parallel", "--max-workers=2", "--stacktrace"));
        args.addAll(List.of(tasks));
        return GradleRunner.create().withPluginClasspath().withProjectDir(project.toFile()).withArguments(args);
    }

    private void write(String name, String body) throws Exception {
        Path file = project.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body);
    }

    @Test void multipleSitesAndBundlesProduceIndependentArtifacts() throws Exception {
        write("src/sites/docs/index.md", "# Documentation");
        write("src/sites/help/index.md", "# Help");
        write("src/web/app.ts", "console.log('app');");
        write("src/web/admin.ts", "console.log('admin');");
        write("server/elide.pkl", "amends \"elide:project.pkl\"\nname = \"server\"\n");
        var run = consumer("""
                elide {
                    site("docs") {}
                    site("help") {}
                    build("server") { workingDirectory.set(layout.projectDirectory.dir("server")) }
                    val app = bundle("app") { entryFile.set(layout.projectDirectory.file("src/web/app.ts")) }
                    bundle("admin") { entryFile.set(layout.projectDirectory.file("src/web/admin.ts")) }
                    python("unused") { error("realized unused target") }
                    tasks.register<Sync>("stageApp") {
                        from(app.flatMap { it.bundleDirectory })
                        into(layout.buildDirectory.dir("stage"))
                    }
                }
                """, "--offline", "elideTargets", "--json", "elideSiteDocsZip", "elideSiteHelpZip",
                "elideBuildServer", "stageApp", "elideBundleAdmin");
        var first = run.build();
        assertTrue(first.getOutput().contains("\"elidePythonUnused\":\"script\""));
        assertNull(first.task(":elideBundle"));
        var repeat = run.build();
        assertTrue(repeat.getOutput().contains("Reusing configuration cache"));
        for (String name : List.of("elideSiteDocs", "elideSiteHelp", "elideSiteDocsZip", "elideSiteHelpZip")) {
            assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(":" + name).getOutcome());
        }
        assertFalse(Files.exists(project.resolve("elide.pkl")));
        assertTrue(Files.isRegularFile(project.resolve("build/stage/app.js")));
        assertFalse(Files.exists(project.resolve("build/stage/admin.js")));
        assertTrue(Files.isRegularFile(project.resolve("build/elide/bundles/admin/admin.js")));
        assertTrue(Files.isRegularFile(project.resolve("build/reports/elide/elideBuildServer/events.jsonl")));
        write("src/sites/docs/index.md", "# New content");
        var changed = run.build();
        assertEquals(TaskOutcome.UP_TO_DATE, changed.task(":elideSiteHelpZip").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, changed.task(":elideSiteDocsZip").getOutcome());
        assertTrue(Files.readString(project.resolve("build/elide/sites/docs/index.html")).contains("New content"));
    }

    @Test void previewServesOnlyTheMountedSiteAndStopsOnTimeout() throws Exception {
        int port;
        var loopback = java.net.InetAddress.getByName("127.0.0.1");
        try (var socket = new java.net.ServerSocket(0, 1, loopback)) {
            port = socket.getLocalPort();
        }
        write("src/sites/docs/index.md", "# Preview content");
        var run = consumer("""
                elide { site("docs") { prefix.set("/guide/") } }
                tasks.named("elideSiteDocsPreview") {
                    timeout.set(Duration.ofSeconds(6))
                }
                """, "elideSiteDocsPreview", "--port=" + port, "--offline");
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var execution = pool.submit(() -> run.buildAndFail());
            var url = java.net.URI.create("http://127.0.0.1:" + port + "/guide/index.html").toURL();
            String page = "";
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(90);
            while (!execution.isDone() && page.isEmpty() && System.nanoTime() < deadline) {
                try {
                    var connection = url.openConnection(java.net.Proxy.NO_PROXY);
                    connection.setConnectTimeout(500);
                    connection.setReadTimeout(1500);
                    try (var stream = connection.getInputStream()) {
                        page = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    }
                } catch (java.io.IOException waiting) {
                    Thread.sleep(100);
                }
            }
            var result = execution.get(60, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(page.contains("Preview content"), result.getOutput());
            assertTrue(result.getOutput().contains("timeout"), result.getOutput());
            assertThrows(java.net.ConnectException.class, () -> {
                try (var socket = new java.net.Socket()) {
                    socket.connect(new java.net.InetSocketAddress(loopback, port), 1500);
                }
            });
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void mixedJvmAndNestedJavaScriptTestsAlongsideGradle() throws Exception {
        write("suite/elide.pkl", "amends \"elide:project.pkl\"\nname = \"mixed\"\n");
        write("suite/src/main/java/demo/Add.java", """
                package demo;
                public class Add { public static int sum(int a, int b) { return a + b; } }
                """);
        write("suite/src/test/java/demo/SumTest.java", """
                package demo;
                import org.junit.jupiter.api.*;
                public class SumTest {
                    @Test void handlesZero() { Assertions.assertEquals(0, Add.sum(0,0)); }
                    @Test void handlesInts() { Assertions.assertEquals(42, Add.sum(40,2)); }
                }
                """);
        write("suite/src/web/api.test.js", """
                const { test } = require('node:test');
                test('outer', async t => {
                    await t.test('duplicate', () => {});
                    await t.test('duplicate', () => {});
                });
                """);
        write("src/test/java/example/OwnerTest.java", """
                package example;
                public class OwnerTest { @org.junit.jupiter.api.Test void onlyInGradle() {} }
                """);
        // Use the plugin test classpath for Gradle's suite, independently from Elide's JUnit runtime.
        for (String type : List.of("org.junit.jupiter.api.Test", "org.junit.jupiter.engine.JupiterTestEngine",
                "org.junit.platform.launcher.Launcher", "org.junit.platform.engine.TestEngine",
                "org.junit.platform.commons.JUnitException", "org.opentest4j.AssertionFailedError",
                "org.apiguardian.api.API")) {
            var jar = Path.of(Class.forName(type).getProtectionDomain().getCodeSource().getLocation().toURI());
            Files.createDirectories(project.resolve("libs"));
            Files.copy(jar, project.resolve("libs").resolve(jar.getFileName()));
        }
        var run = consumer("""
                dependencies { testImplementation(fileTree("libs")) }
                tasks.test { useJUnitPlatform() }
                elide {
                    val mixed = test("mixed") {
                        workingDirectory.set(layout.projectDirectory.dir("suite"))
                        concurrency.set(2)
                    }
                    tasks.check { dependsOn(mixed) }
                }
                """, "check");
        run.build();
        var second = run.build();
        assertTrue(second.getOutput().contains("Reusing configuration cache"));
        assertEquals(TaskOutcome.SUCCESS, second.task(":elideTestMixed").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":test").getOutcome());
        assertNull(second.task(":elideTest"));
        String gradle = Files.readString(project.resolve("build/test-results/test/TEST-example.OwnerTest.xml"));
        assertTrue(gradle.contains("onlyInGradle"));
        Path reports = project.resolve("build/reports/elide/elideTestMixed");
        String xml = Files.readString(reports.resolve("TEST-elideTestMixed.xml"));
        assertTrue(xml.contains("tests=\"5\""), xml);
        assertTrue(xml.contains("duplicate [2]"), xml);
        assertTrue(xml.contains("handlesInts"), xml);
        assertFalse(xml.contains("onlyInGradle"));
        assertTrue(Files.isRegularFile(reports.resolve("html/index.html")));
        write("suite/src/web/api.test.js", "require('node:test').test('broken', () => { throw Error('broken'); });");
        var failed = run.buildAndFail();
        assertEquals(TaskOutcome.FAILED, failed.task(":elideTestMixed").getOutcome());
        assertTrue(Files.readString(reports.resolve("TEST-elideTestMixed.xml")).contains("broken"));
    }
}
