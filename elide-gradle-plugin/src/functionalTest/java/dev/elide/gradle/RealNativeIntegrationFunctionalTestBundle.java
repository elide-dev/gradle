package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class RealNativeIntegrationFunctionalTestBundle {
    private static String runtime() throws Exception {
        Path runtime = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE")).toAbsolutePath();
        var tool = new ProcessBuilder(runtime.toString(), "--version").start();
        var version = new String(tool.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, tool.waitFor());
        assumeFalse(version.strip().startsWith("1.6."), "Entry file bundling requires Elide 1.7");
        return runtime.toString().replace("\\", "/").replace("'", "\\'");
    }

    @Test
    void bundlesAnEntryWithNoManifestAndWritesTypesAndSourceMaps(@TempDir Path root) throws Exception {
        String runtime = runtime();
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/entry.ts"), """
                import "test-lib";
                export const value: string = __MODE__;
                """);
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'entry-bundle'\n");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file('%s') }
                    bundle {
                        entryFile.set(file('src/entry.ts'))
                        format.set(providers.gradleProperty('moduleFormat').orElse('esm'))
                        platform.set('browser')
                        sourceMap.set('external')
                        library.set(true)
                        types.set(true)
                        minify.set(false)
                        external.add('test-lib')
                        defines.put('__MODE__', '"fixture value"')
                    }
                }
                """.formatted(runtime));
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(root.toFile())
                .withArguments("elideBundle", "--offline", "--warning-mode=fail", "--max-workers=2",
                        "--configuration-cache", "--configuration-cache-problems=fail");
        runner.build();
        var repeat = runner.build();
        assertEquals(TaskOutcome.SUCCESS, repeat.task(":elideBundle").getOutcome());
        assertTrue(repeat.getOutput().contains("Reusing configuration cache"), repeat.getOutput());
        assertFalse(Files.exists(root.resolve("elide.pkl")));
        var output = root.resolve("build/elide/bundle");
        var js = Files.readString(output.resolve("entry.js"));
        assertTrue(js.contains("fixture value") && js.contains("test-lib"), js);
        assertTrue(js.contains("sourceMappingURL=entry.js.map"), js);
        assertTrue(Files.isRegularFile(output.resolve("entry.js.map")));
        assertTrue(Files.readString(output.resolve("entry.d.ts")).contains("value: string"));

        var rejected = runner.withArguments("elideBundle", "-PmoduleFormat=invalid", "--offline",
                "--warning-mode=fail", "--max-workers=2").buildAndFail();
        assertTrue(rejected.getOutput().contains("esm, cjs, iife"), rejected.getOutput());
    }

    @Test
    void tracksImportsAndPublishesOnlySuccessfulBundles(@TempDir Path root) throws Exception {
        String runtime = runtime();
        Path sources = Files.createDirectories(root.resolve("src"));
        Path value = sources.resolve("value.ts");
        Files.writeString(value, "export const value = 'first value'");
        Files.writeString(sources.resolve("indirect.ts"), "export {value} from './value'");
        Files.writeString(sources.resolve("lazy.ts"), "export const loaded = 'lazy value'");
        Path entry = sources.resolve("app.ts");
        String main = "import {value} from './indirect'; console.log(value);";
        Files.writeString(entry, main + "import('./lazy').then(console.log);");
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'bundle-consumer'\n");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'java'; id 'distribution'; id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file('%s') }
                    bundle('frontend') {
                        entryFile.set(file('src/app.ts'))
                        platform.set('browser')
                        minify.set(true)
                        bundleInputs.from(fileTree('src'))
                        closedInputs.set(true)
                    }
                    bundle('node') {
                        entryFile.set(file('src/app.ts'))
                        format.set('cjs')
                        platform.set('node')
                    }
                    bundle('standalone') {
                        entryFile.set(file('src/app.ts'))
                        format.set('iife')
                    }
                }
                def frontend = tasks.named('elideBundleFrontend').flatMap { it.bundleDirectory }
                processResources { from(frontend) { into('public') } }
                distributions.main.contents { from(frontend) { into('public') } }
                """.formatted(runtime));
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(root.toFile())
                .withArguments("processResources", "distZip", "--offline", "--warning-mode=fail", "--max-workers=2",
                        "--configuration-cache", "--configuration-cache-problems=fail");
        var first = runner.build();
        assertEquals(TaskOutcome.SUCCESS, first.task(":elideBundleFrontend").getOutcome());
        Path bundles = root.resolve("build/elide/bundles");
        Path frontend = bundles.resolve("frontend");
        Path resources = root.resolve("build/resources/main/public/app.js");
        assertTrue(Files.readString(resources).contains("first value"));
        Path chunk;
        try (var files = Files.list(frontend)) {
            chunk = files.filter(p -> p.getFileName().toString().startsWith("lazy-")).findFirst().orElseThrow();
        }
        var unchanged = runner.build();
        assertTrue(unchanged.getOutput().contains("Reusing configuration cache"), unchanged.getOutput());
        assertEquals(TaskOutcome.UP_TO_DATE, unchanged.task(":elideBundleFrontend").getOutcome());
        Files.writeString(value, "export const value = 'updated value'");
        assertEquals(TaskOutcome.SUCCESS, runner.build().task(":elideBundleFrontend").getOutcome());
        assertTrue(Files.readString(resources).contains("updated value"));
        String previous = Files.readString(frontend.resolve("app.js"));
        Files.writeString(entry, "import './absent';");
        assertEquals(TaskOutcome.FAILED, runner.buildAndFail().task(":elideBundleFrontend").getOutcome());
        assertEquals(previous, Files.readString(frontend.resolve("app.js")));
        assertTrue(Files.exists(chunk));
        Files.writeString(entry, main);
        runner.build();
        assertFalse(Files.exists(chunk));
        try (var zip = new ZipFile(root.resolve("build/distributions/bundle-consumer.zip").toFile())) {
            assertTrue(zip.stream().anyMatch(e -> e.getName().endsWith("/public/app.js")));
            assertFalse(zip.stream().anyMatch(e -> e.getName().endsWith(chunk.getFileName().toString())));
        }
        Path unowned = frontend.resolve("handwritten.txt");
        Files.writeString(unowned, "preserve");
        var rejected = runner.buildAndFail();
        assertTrue(rejected.getOutput().contains("dedicated empty bundleDirectory"), rejected.getOutput());
        assertEquals("preserve", Files.readString(unowned));
        Files.delete(unowned);
        Files.writeString(frontend.resolve("app.js"), "edited");
        Files.writeString(value, "export const value = 'replacement'");
        runner.buildAndFail();
        assertEquals("edited", Files.readString(frontend.resolve("app.js")));
        Files.writeString(root.resolve("build.gradle"), "\nelide { bundle { entryFile.set(file('src/app.ts')); "
                + "bundleDirectory.set(layout.projectDirectory.dir('src')) } }\n", java.nio.file.StandardOpenOption.APPEND);
        var unsafe = runner.withArguments("elideBundle", "--offline", "--warning-mode=fail", "--max-workers=2").buildAndFail();
        assertTrue(unsafe.getOutput().contains("dedicated bundleDirectory"), unsafe.getOutput());
        assertEquals(main, Files.readString(entry));
        runner.withArguments("elideBundleNode", "elideBundleStandalone", "--offline", "--warning-mode=fail",
                "--max-workers=2", "--configuration-cache", "--configuration-cache-problems=fail").build();
        assertTrue(Files.readString(bundles.resolve("node/app.cjs")).contains("replacement"));
        assertTrue(Files.readString(bundles.resolve("standalone/app.js")).contains("replacement"));
    }
}
