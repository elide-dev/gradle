package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class RealNativeIntegrationFunctionalTestBuildOptions {
    @TempDir Path project;

    @BeforeEach
    void configureProject() throws Exception {
        Path tool = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE")).toAbsolutePath();
        var version = new ProcessBuilder(tool.toString(), "--version").start();
        String reported = new String(version.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, version.waitFor());
        assumeFalse(reported.strip().startsWith("1.6."), "Elide build progress and Rote facts require Elide 1.7");
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'build-options'");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file('%s') }
                    build { targets.add('overridden-default') }
                }
                """.formatted(tool.toString().replace("\\", "/").replace("'", "\\'")));
    }

    private GradleRunner runner(String... options) {
        var args = new ArrayList<>(List.of("--offline", "--build-cache", "--max-workers=2",
                "--warning-mode=fail", "--configuration-cache", "--configuration-cache-problems=fail", "elideBuild"));
        args.addAll(List.of(options));
        return GradleRunner.create().withPluginClasspath().withProjectDir(project.toFile()).withArguments(args);
    }

    @Test
    void compilesJavaAndReportsNativeErrorsWithoutPersistingMessages() throws Exception {
        Files.writeString(project.resolve("elide.pkl"), "amends \"elide:project.pkl\"\nname = \"example\"\n");
        var source = Files.createDirectories(project.resolve("src/main/java")).resolve("Example.java");
        Files.writeString(source, "public class Example {}");
        var build = runner("--workers=2", "--no-elide-cache", "--rote-facts", "--target=deps",
                "--target=:compile", "--arg=--workers=999", "--arg=one token");
        build.build();
        assertTrue(build.build().getOutput().contains("Reusing configuration cache"));
        var events = project.resolve("build/reports/elide/elideBuild/events.jsonl");
        assertTrue(Files.readString(events).contains("compile-java-main"));

        Files.writeString(source, "public class Example { MissingType value; }");
        var compileError = build.buildAndFail().getOutput();
        assertTrue(compileError.contains("cannot find symbol"), compileError);
        assertFalse(Files.readString(events).contains("MissingType"));
        var targetError = runner("--target=absent-task").buildAndFail().getOutput();
        assertTrue(targetError.contains("Task 'absent-task' is not present"), targetError);
        assertFalse(Files.readString(events).contains("absent-task"));
    }

    @Test
    void acceptsReleaseForAnAndroidManifestWithoutDownloadingAnSdk() throws Exception {
        Files.writeString(project.resolve("elide.pkl"), """
                amends "elide:project.pkl"
                import "elide:Android.pkl" as Android
                name = "app"
                android {
                  namespace = "dev.elide.sample"
                  compileSdk = 36
                  minSdk = 30
                }
                artifacts { ["app"] = new Android.AndroidApk {} }
                """);
        runner("--target=android-manifest-app", "--release").build();
        Path root = project.resolve(".dev");
        Path target = root.resolve("out/android-manifest-app");
        // RC2 publishes a pointer to the active output tree. Older runs can coexist in trees/.
        if (Files.exists(target.resolve("latest.tree"))) {
            String tree = Files.readString(target.resolve("latest.tree")).strip();
            assertTrue(tree.matches("[A-Za-z0-9_-]+"), tree);
            root = target.resolve("trees").resolve(tree);
        }
        assertTrue(Files.readString(root.resolve("android/app/AndroidManifest.xml")).contains("dev.elide.sample"));
    }
    @Test void packagesGradleOwnedLibraryWithoutTouchingUserManifest() throws Exception {
        Files.writeString(project.resolve("elide.pkl"), "preserve this manifest");
        Path source = Files.createDirectories(project.resolve("src/main/java")).resolve("Demo.java");
        Files.writeString(source, "public class Demo {}");
        Files.writeString(project.resolve("build.gradle"), """
                elide {
                    jvmJar('core') {
                        groupId.set('org.example')
                        projectVersion.set('1.2.3')
                        summary.set('quote " newline\\\\n \\\\(throw("never")) ☃')
                        roteFacts.set(true)
                    }
                }
                """, java.nio.file.StandardOpenOption.APPEND);
        var run = GradleRunner.create().withPluginClasspath().withProjectDir(project.toFile()).withArguments(
                "elideJvmJarCore", "--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--offline", "--stacktrace");
        run.build();
        assertTrue(run.build().getOutput().contains("Reusing configuration cache"));
        Path archive = project.resolve("build/elide/jvm/elideJvmJarCore/core.jar");
        try (var jar = new java.util.jar.JarFile(archive.toFile())) {
            assertNotNull(jar.getEntry("Demo.class"));
            assertTrue(jar.getEntry("META-INF/indexes/org.example/core/rote-facts.bin").getSize() > 0);
        }
        byte[] before = Files.readAllBytes(archive);
        Files.writeString(source, "invalid java");
        run.buildAndFail();
        assertArrayEquals(before, Files.readAllBytes(archive));
        assertEquals("preserve this manifest", Files.readString(project.resolve("elide.pkl")));
        assertFalse(Files.exists(project.resolve(".dev")));
    }
}
