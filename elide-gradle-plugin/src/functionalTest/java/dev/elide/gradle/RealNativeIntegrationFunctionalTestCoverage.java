package dev.elide.gradle;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class RealNativeIntegrationFunctionalTestCoverage {
    @TempDir Path root;
    private final String executable = System.getenv("ELIDE_INTEGRATION_EXECUTABLE");

    private String cli(int expected, String report, String... args) throws Exception {
        var command = new ArrayList<>(List.of(executable));
        command.addAll(List.of(args));
        var log = root.resolve("output.log");
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().remove("ELIDE_COVERAGE_REPORT");
        if (report != null) builder.environment().put("ELIDE_COVERAGE_REPORT", root.resolve(report).toString());
        var process = builder.start();
        try {
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "Elide timed out");
            var output = Files.readString(log);
            assertEquals(expected, process.exitValue(), output);
            return output;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @BeforeEach void requireFixes() throws Exception {
        String version = cli(0, null, "--version").strip();
        assumeFalse(version.startsWith("1.6.") || version.matches("1\\.7\\.0-rc\\.1(\\+.*)?"),
                "These CLI fixes landed in 1.7.0 RC2");
        Files.writeString(root.resolve("demo.js"), "exports.value = () => 1;");
        Files.writeString(root.resolve("demo.test.js"),
                "require('node:test').test('reads value', () => { require('./demo.js').value(); });");
    }

    private JsonObject coverage(Path file) throws Exception {
        var doc = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertTrue(doc.get("complete").getAsBoolean(), doc::toString);
        return doc;
    }

    @Test void globalCoverageAndTestCoverageMeasureTheSameSources() throws Exception {
        cli(0, "before.json", "--coverage", "test", "--reporter=tap");
        cli(0, "after.json", "test", "--coverage", "--reporter=tap");
        var before = coverage(root.resolve("before.json"));
        var after = coverage(root.resolve("after.json"));
        // Independent coverage runs may enumerate files in different orders.
        assertEquals(java.util.Set.copyOf(after.getAsJsonArray("files").asList()),
                java.util.Set.copyOf(before.getAsJsonArray("files").asList()));
        assertTrue(before.getAsJsonArray("files").asList().stream()
                .anyMatch(row -> row.getAsJsonObject().get("path").getAsString().equals("demo.js")
                        && row.getAsJsonObject().getAsJsonArray("lines").get(0).getAsJsonObject().get("covered").getAsBoolean()));
    }

    @Test void mixedCoverageFeedsGradleAndNumericBailStopsJUnit() throws Exception {
        Files.writeString(root.resolve("elide.pkl"), "amends \"elide:project.pkl\"\nname = \"sample\"\n");
        Files.writeString(Files.createDirectories(root.resolve("src/main/java")).resolve("Demo.java"),
                "public class Demo { public int value() { return 1; } }");
        Path tests = Files.createDirectories(root.resolve("src/test/java")).resolve("DemoTest.java");
        Files.writeString(tests, "import org.junit.jupiter.api.Test; public class DemoTest { @Test void reads() { new Demo().value(); } }");
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name='mixed'");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file(System.getenv('ELIDE_INTEGRATION_EXECUTABLE')) }
                    test { coverage.set(true) }
                }
                """);
        var runner = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withEnvironment(new java.util.HashMap<>(System.getenv()))
                .withArguments("elideTest", "--configuration-cache", "--configuration-cache-problems=fail",
                        "--warning-mode=fail", "--max-workers=2");
        runner.build();
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache"));
        Path reports = root.resolve("build/reports/elide/elideTest");
        coverage(reports.resolve("coverage/coverage.json"));
        var lcov = Files.readString(reports.resolve("coverage/lcov.info")).replace('\\', '/');
        assertTrue(lcov.contains("demo.js") && lcov.contains("src/main/java/Demo.java"), lcov);
        assertTrue(Files.readString(reports.resolve("TEST-elideTest.xml")).contains("tests=\"2\""));

        Files.writeString(tests, """
                import org.junit.jupiter.api.*;
                @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
                public class DemoTest {
                    @Test @Order(1) void first() { Assertions.fail("first assertion"); }
                    @Test @Order(2) void later() { Assertions.fail("second assertion"); }
                }
                """);
        String tap = cli(1, null, "test", "--bail=1", "--concurrency=1", "--reporter=tap");
        assertTrue(tap.contains("first assertion") && !tap.contains("second assertion"), tap);
    }
}
