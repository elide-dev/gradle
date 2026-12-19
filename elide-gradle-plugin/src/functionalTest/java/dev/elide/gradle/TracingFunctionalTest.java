package dev.elide.gradle;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TracingFunctionalTest {
    @TempDir Path project;
    private final ConcurrentLinkedQueue<String> requests = new ConcurrentLinkedQueue<>();
    private HttpServer collector;
    private String endpoint;
    private volatile int response = 200;
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile boolean stall;
    private volatile boolean collectorGaveUp;

    @BeforeEach
    void start() throws IOException {
        collector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        collector.createContext("/v1/traces", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("Content-Type")
                        + "\n" + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(response, 2);
                if (stall) {
                    try {
                        collectorGaveUp = !release.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                exchange.getResponseBody().write("{}".getBytes(StandardCharsets.UTF_8));
            }
        });
        collector.start();
        endpoint = "http://127.0.0.1:" + collector.getAddress().getPort() + "/v1/traces";
        Files.writeString(project.resolve("build.gradle"), """
                tasks.register('elideBuild') { doLast { println 'private-output' } }
                """);
    }

    @AfterEach
    void stop() {
        release.countDown();
        if (collector != null) collector.stop(0);
    }

    private GradleRunner fixture(String options, String... tasks) throws IOException {
        Files.writeString(project.resolve("settings.gradle"), """
                plugins { id 'dev.elide.tracing' }
                rootProject.name = 'private-project'
                elideTracing {
                    endpoint.set('%s')
                    %s
                }
                """.formatted(endpoint, options));
        var args = new ArrayList<>(List.of("--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--parallel", "--max-workers=2", "--no-scan"));
        args.addAll(List.of(tasks));
        return GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath().withArguments(args);
    }

    private JsonArray spans() {
        assertEquals(1, requests.size());
        var request = requests.remove();
        assertTrue(request.startsWith("POST application/json\n"));
        assertFalse(request.contains("private-"));
        assertFalse(request.contains(project.getFileName().toString()));
        assertFalse(request.contains(endpoint));
        var resource = JsonParser.parseString(request.substring(request.indexOf('\n') + 1))
                .getAsJsonObject().getAsJsonArray("resourceSpans").get(0).getAsJsonObject();
        assertTrue(resource.get("resource").toString().contains("elide-gradle"));
        return resource.getAsJsonArray("scopeSpans").get(0).getAsJsonObject().getAsJsonArray("spans");
    }

    @Test
    void exportsOneRedactedTracePerBuildOnCacheHitsAndParallelTasks() throws IOException {
        Files.createDirectory(project.resolve("private-module"));
        Files.writeString(project.resolve("build.gradle"), """
                allprojects {
                    tasks.register('elideBuild') { doLast { println 'private-output' } }
                    tasks.register('private-task') { doLast { println 'private-output' } }
                    tasks.register('publishPrivatePublication') { doLast { println 'private-output' } }
                }
                """);
        var runner = fixture("enabled.set(true)\ntaskNames.add('private-task')", "elideBuild", "private-task",
                "publishPrivatePublication", "help");
        Files.writeString(project.resolve("settings.gradle"), "include 'private-module'\n",
                java.nio.file.StandardOpenOption.APPEND);
        String previous = null;
        for (int i = 0; i < 2; i++) {
            var output = runner.build().getOutput();
            if (i > 0) assertTrue(output.contains("Reusing configuration cache"), output);
            var spans = spans();
            assertEquals(7, spans.size());
            var root = spans.get(0).getAsJsonObject();
            var trace = root.get("traceId").getAsString();
            assertTrue(trace.matches("[0-9a-f]{32}"));
            assertNotEquals(previous, trace);
            previous = trace;
            assertFalse(root.has("parentSpanId"));
            assertTrue(spans.toString().contains("gradle.task.custom"));
            assertTrue(spans.toString().contains("gradle.task.publish"));
            for (int j = 1; j < spans.size(); j++) {
                var task = spans.get(j).getAsJsonObject();
                assertEquals(root.get("traceId"), task.get("traceId"));
                assertEquals(root.get("spanId"), task.get("parentSpanId"));
                assertTrue(task.get("spanId").getAsString().matches("[0-9a-f]{16}"));
                assertTrue(task.get("startTimeUnixNano").getAsLong() >= root.get("startTimeUnixNano").getAsLong());
                assertTrue(task.get("endTimeUnixNano").getAsLong() <= root.get("endTimeUnixNano").getAsLong());
            }
        }
    }

    @Test
    void pinsSampledParentAndBoundsTaskSpansEvenWhenBuildFails() throws IOException {
        Files.writeString(project.resolve("build.gradle"), """
                tasks.register('elideBuild') { doLast { println 'private-output' } }
                tasks.register('elideTest') {
                    dependsOn 'elideBuild'
                    doLast { throw new GradleException('private-failure') }
                }
                """);
        fixture("""
                enabled.set(true)
                maxTaskSpans.set(1)
                sampleRate.set(0.0d)
                traceParent.set('00-0123456789abcdef0123456789abcdef-0123456789abcdef-01')
                """, "elideTest").buildAndFail();
        var spans = spans();
        assertEquals(2, spans.size());
        var root = spans.get(0).getAsJsonObject();
        assertEquals("0123456789abcdef0123456789abcdef", root.get("traceId").getAsString());
        assertEquals("0123456789abcdef", root.get("parentSpanId").getAsString());
        assertEquals(2, root.getAsJsonObject("status").get("code").getAsInt());
        assertEquals("1", root.getAsJsonArray("attributes").get(0).getAsJsonObject()
                .getAsJsonObject("value").get("intValue").getAsString());
    }

    @Test
    void remainsSilentByDefaultOfflineUnselectedAndUnsampled() throws IOException {
        fixture("", "elideBuild").build();
        fixture("enabled.set(true)", "elideBuild", "--offline").build();
        fixture("enabled.set(true)", "help").build();
        fixture("enabled.set(true)\nsampleRate.set(0.0d)", "elideBuild").build();
        fixture("enabled.set(true)\ntraceParent.set('00-0123456789abcdef0123456789abcdef-0123456789abcdef-00')",
                "elideBuild").build();
        assertTrue(requests.isEmpty());
    }

    @Test
    void collectorErrorsAndShutdownDoNotFailBuild() throws IOException {
        response = 503;
        var runner = fixture("enabled.set(true)\ntimeoutMillis.set(1000)", "elideBuild");
        runner.build();
        spans();
        collector.stop(0);
        collector = null;
        runner.build();
    }

    @Test
    void stalledResponseBodyCannotBlockTheBuildIndefinitely() throws IOException {
        stall = true;
        fixture("enabled.set(true)\ntimeoutMillis.set(1000)", "elideBuild").build();
        spans();
        assertFalse(collectorGaveUp);
    }

    @Test
    void reportsLocalCacheRestoreAsOneTaskOutcome() throws IOException {
        Files.writeString(project.resolve("build.gradle"), "plugins { id 'java' }");
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve("Example.java"),
                "class Example {}");
        var runner = fixture("enabled.set(true)", "--build-cache", "clean", "compileJava");
        Files.writeString(project.resolve("settings.gradle"), "buildCache { local { directory = file('local-cache') } }\n",
                java.nio.file.StandardOpenOption.APPEND);
        runner.build();
        assertTrue(spans().toString().contains("executed"));
        runner.build();
        var restored = spans();
        assertEquals(2, restored.size());
        assertTrue(restored.toString().contains("from-cache"));
    }

    @Test
    void rejectsUnsafeEndpointWithoutRepeatingItsValue() throws IOException {
        endpoint = "https://example.invalid/v1/traces?token=private-secret";
        var output = fixture("enabled.set(true)", "elideBuild").buildAndFail().getOutput();
        assertTrue(output.contains("elideTracing.endpoint"), output);
        assertFalse(output.contains("private-secret"));
    }

    @Test
    void kotlinSettingsHonorTheOfflineSwitchAfterAnOnlineBuild() throws IOException {
        Files.writeString(project.resolve("settings.gradle.kts"), """
                plugins { id("dev.elide.tracing") }
                configure<dev.elide.gradle.ElideTracingSettings> {
                    enabled.set(providers.gradleProperty("traceBuild").map { it == "true" }.orElse(false))
                    endpoint.set("%s")
                    taskNames.set(setOf("elideBuild"))
                }
                """.formatted(endpoint));
        var runner = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath();
        var args = new ArrayList<>(List.of("--warning-mode=fail", "--configuration-cache", "--max-workers=2",
                "--configuration-cache-problems=fail", "--no-scan", "-PtraceBuild=true", "elideBuild"));
        runner.withArguments(args).build();
        assertEquals(2, spans().size());
        args.add("--offline");
        runner.withArguments(args).build();
        assertTrue(requests.isEmpty());
    }
    @Test @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void processSpansHaveRedactedNamesAndRealTaskParents() throws Exception {
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide { runtime { executable = layout.projectDirectory.file('private-elide') } }
                """);
        var tool = project.resolve("private-elide");
        assertTrue(Files.writeString(tool, "#!/bin/sh\necho private-output\n").toFile().setExecutable(true));
        var runner = fixture("taskNames.set(['elideDoctor'] as Set)\nenabled.set(true)\noperationSpans.set(true)", "elideDoctor");
        runner.build();
        assertEquals(3, spans().size());
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache"));
        var trace = spans();
        assertEquals(3, trace.size());
        var child = trace.get(2).getAsJsonObject();
        assertEquals("elide.process", child.get("name").getAsString());
        assertEquals(trace.get(1).getAsJsonObject().get("spanId"), child.get("parentSpanId"));
        Files.writeString(tool, "#!/bin/sh\nexit 2\n");
        runner.buildAndFail();
        assertEquals(2, spans().get(2).getAsJsonObject().getAsJsonObject("status").get("code").getAsInt());
        fixture("taskNames.set(['elideDoctor'] as Set)\nenabled.set(true)", "elideDoctor").buildAndFail();
        assertEquals(2, spans().size());
    }
}
