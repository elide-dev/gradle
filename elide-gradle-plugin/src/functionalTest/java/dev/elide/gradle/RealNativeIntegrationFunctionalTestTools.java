package dev.elide.gradle;

import com.google.gson.JsonElement;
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

class RealNativeIntegrationFunctionalTestTools {
    @TempDir Path root;
    private Path tool;

    @BeforeEach void setUp() throws Exception {
        tool = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE")).toAbsolutePath();
        var version = new ProcessBuilder(tool.toString(), "--version").start();
        String reported = new String(version.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, version.waitFor());
        org.junit.jupiter.api.Assumptions.assumeFalse(reported.strip().startsWith("1.6."),
                "Unified checks and build events require Elide 1.7");
    }

    private Path consumer(String name) throws Exception {
        Path dir = Files.createDirectories(root.resolve(name));
        Files.writeString(dir.resolve("settings.gradle"), """
                rootProject.name = 'tools'
                buildCache { local { directory = file('../shared-cache') } }
                """);
        Files.writeString(dir.resolve("build.gradle"), """
                plugins { id 'java'; id 'dev.elide' }
                elide { runtime { executable = layout.projectDirectory.file('%s') } }
                compileJava { options.release.set(17) }
                elideAnalyze { closedInputs.set(true); checks.set(['fmt', 'lint']) }
                elideCheck { failOn.set(providers.gradleProperty('threshold').orElse('error')) }
                elideBundle { entryFile.set(file('src/entry.ts')) }
                """.formatted(tool.toString().replace("\\", "/").replace("'", "\\'")));
        Files.createDirectories(dir.resolve("src"));
        Files.writeString(dir.resolve("src/entry.ts"), "export const x= 1\n");
        return dir;
    }

    private GradleRunner runner(Path dir, String... tasks) {
        var args = new ArrayList<>(List.of("--configuration-cache", "--configuration-cache-problems=fail",
                "--build-cache", "--offline", "--warning-mode=fail", "--max-workers=2", "--stacktrace"));
        args.addAll(List.of(tasks));
        return GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath().withArguments(args);
    }

    @Test void rendersNativeUnicodeSarifWithPortablePaths() throws Exception {
        var dir = consumer("unicode");
        Files.delete(dir.resolve("src/entry.ts"));
        Files.writeString(dir.resolve("src/é #🙃.ts"), """
                const emoji = "😄"; const unused = "美";
                export function test() { const a = "😀"; debugger; if (true) return a == null; }
                """);
        var cli = new ProcessBuilder(tool.toString(), "--no-env", "--no-properties", "--no-color",
                "check", "--format=sarif", "--only=fmt,lint", "./src")
                .directory(dir.toFile()).redirectOutput(dir.resolve("native.sarif").toFile())
                .redirectError(dir.resolve("native.log").toFile()).start();
        assertEquals(1, cli.waitFor(), Files.readString(dir.resolve("native.log")));
        var expected = JsonParser.parseString(Files.readString(dir.resolve("native.sarif")));
        removeCheckoutBase(expected);
        runner(dir, "elideCheckReport").build();
        var generated = Files.readString(dir.resolve("build/reports/elide/check/check.sarif"));
        assertFalse(generated.contains("file:/"));
        assertTrue(generated.contains("eslint/no-debugger"), generated);
        assertTrue(generated.contains("%20%23%F0%9F%99%83.ts"), generated);
        assertTrue(generated.contains("\"startColumn\":41"), generated);
        assertTrue(generated.contains("\"byteOffset\":87"), generated);
        assertEquals(expected, JsonParser.parseString(generated));
    }

    private static void removeCheckoutBase(JsonElement value) {
        if (value.isJsonArray()) value.getAsJsonArray().forEach(RealNativeIntegrationFunctionalTestTools::removeCheckoutBase);
        if (value.isJsonObject()) {
            var object = value.getAsJsonObject();
            object.remove("originalUriBaseIds");
            object.remove("uriBaseId");
            object.entrySet().forEach(entry -> removeCheckoutBase(entry.getValue()));
        }
    }

    @Test void previewsStagedStylesAndNeverFormatsExcludedTrees() throws Exception {
        var dir = consumer("format");
        Files.writeString(dir.resolve("build.gradle"), """
                elideJavaFormat { arguments.set(['--aosp']) }
                elideKtfmt { arguments.set(['--kotlinlang-style']) }
                """, java.nio.file.StandardOpenOption.APPEND);
        Files.writeString(dir.resolve(".oxfmtrc.json"), "{\"singleQuote\":true,\"semi\":false}\n");
        Files.writeString(dir.resolve("src/Example.java"), "class Example { int x=1; }\n");
        Files.writeString(dir.resolve("src/Example.kt"), "class Example { val x=1 }\n");
        for (String extension : List.of("js", "ts"))
            Files.writeString(dir.resolve("src/entry." + extension), "export const x=\"hello\";\n");
        for (String excluded : List.of("generated", "build", ".dev", ".venv", "node_modules")) {
            Path nested = Files.createDirectories(dir.resolve("src/app/" + excluded));
            for (String extension : List.of("java", "kt", "kts", "js", "ts", "tsx", "py", "pyi"))
                Files.writeString(nested.resolve("Excluded." + extension), "deliberately invalid!\n");
        }
        var sourceNames = List.of("Example.java", "Example.kt", "entry.js", "entry.ts");
        var check = runner(dir, "elideCheckFormat", "--diff");
        var preview = check.buildAndFail().getOutput();
        for (String name : sourceNames) {
            assertTrue(preview.contains("--- a/src/" + name), preview);
            assertTrue(preview.contains("+++ b/src/" + name), preview);
        }
        assertTrue(preview.contains("+export const x = 'hello'"), preview);
        assertTrue(preview.contains("-export const x=\"hello\";"), preview);
        assertTrue(preview.contains("+    int x = 1;"), preview);
        assertTrue(preview.contains("+    val x = 1"), preview);
        assertFalse(preview.contains("Excluded."), preview);
        assertEquals("class Example { int x=1; }\n", Files.readString(dir.resolve("src/Example.java")));
        assertTrue(check.buildAndFail().getOutput().contains("Reusing configuration cache"));
        assertFalse(runner(dir, "elideCheckFormat").buildAndFail().getOutput().contains("--- a/"));
        var applied = runner(dir, "elideFormat", "--diff").build().getOutput();
        for (String name : sourceNames) assertTrue(applied.contains("+++ b/src/" + name), applied);
        assertEquals("export const x = 'hello'\n", Files.readString(dir.resolve("src/entry.ts")).replace("\r\n", "\n"));
        assertFalse(Files.exists(dir.resolve("build/elide/formatted/web/.oxfmtrc.json")));
        try (var paths = Files.walk(dir.resolve("build/elide/formatted"))) {
            assertFalse(paths.anyMatch(file -> file.getFileName().toString().startsWith("Excluded.")));
        }
        runner(dir, "elideCheckFormat").build();
    }

    @Test void restoresFindingsAndReplaysPolicyInAnotherCheckout() throws Exception {
        Path first = consumer("first");
        var rejected = runner(first, "elideCheck").buildAndFail();
        assertEquals(TaskOutcome.SUCCESS, rejected.task(":elideAnalyze").getOutcome());
        assertTrue(rejected.getOutput().contains("File is not formatted"), rejected.getOutput());
        var second = consumer("second");
        var restored = runner(second, "elideCheck", "-Pthreshold=never").build();
        assertEquals(TaskOutcome.FROM_CACHE, restored.task(":elideAnalyze").getOutcome());
        assertEquals(TaskOutcome.FROM_CACHE, restored.task(":elideCheckReport").getOutcome());
        var report = second.resolve("build/reports/elide/check");
        assertTrue(Files.readString(report.resolve("index.html")).contains("src/entry.ts"));
        assertTrue(Files.readString(report.resolve("check.md")).contains("File is not formatted"));
        String sarif = Files.readString(report.resolve("check.sarif"));
        assertFalse(sarif.contains("file:/"));
        var run = JsonParser.parseString(sarif).getAsJsonObject().getAsJsonArray("runs").get(0).getAsJsonObject();
        assertTrue(run.getAsJsonArray("results").size() > 0);
        var repeat = runner(second, "elideCheck", "-Pthreshold=never").build();
        assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(":elideAnalyze").getOutcome());
        assertTrue(repeat.getOutput().contains("Reusing configuration cache"));
        assertEquals(TaskOutcome.FAILED, runner(second, "elideCheck").buildAndFail().task(":elideCheck").getOutcome());
        runner(second, "elideCheckFormat").buildAndFail();
        assertEquals("export const x= 1\n", Files.readString(second.resolve("src/entry.ts")));
        runner(second, "elideFormat").build();
        assertTrue(Files.readString(second.resolve("src/entry.ts")).contains("x = 1;"));
        assertEquals(TaskOutcome.SUCCESS, runner(second, "elideCheck").build().task(":elideAnalyze").getOutcome());
    }

    @Test void runsOfflineBuildAndBundleAndChecksJvmTypes() throws Exception {
        Path dir = consumer("tools");
        Files.writeString(dir.resolve("elide.pkl"), "amends \"elide:project.pkl\"\nname = \"example\"\n");
        var run = runner(dir, "elideBuild", "elideProjectExport", "elideBundle");
        run.build();
        assertTrue(run.build().getOutput().contains("Reusing configuration cache"));
        assertTrue(Files.readString(dir.resolve("build/reports/elide/elideBuild/events.jsonl")).contains("build-started"));
        assertTrue(Files.isRegularFile(dir.resolve("build/elide/bundle/entry.js")));
        assertTrue(JsonParser.parseString(Files.readString(dir.resolve("build/reports/elide/project/export.json"))).isJsonObject());
        Path sources = Files.createDirectories(dir.resolve("src/main/java"));
        Files.writeString(sources.resolve("Broken.java"), "public class Broken {\n  Missing value;\n}\n");
        var failed = runner(dir, "elideCheckMainJvm").buildAndFail();
        assertTrue(failed.getOutput().contains("cannot find symbol"), failed.getOutput());
    }
}
