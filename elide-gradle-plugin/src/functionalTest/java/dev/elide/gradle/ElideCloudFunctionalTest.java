package dev.elide.gradle;

import org.gradle.testkit.runner.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@DisabledOnOs(OS.WINDOWS)
class ElideCloudFunctionalTest {
    @TempDir Path root;

    private Path project(String name) throws Exception {
        Path project = Files.createDirectory(root.resolve(name));
        Files.writeString(project.resolve("settings.gradle"), """
                plugins { id 'dev.elide.cloud.cache' }
                rootProject.name = 'sample'
                buildCache {
                    local { enabled = false }
                    remote(dev.elide.gradle.ElideCloudCache) {
                        executable = new File(settingsDir, '../cli').absolutePath
                        push = providers.gradleProperty('writer').isPresent()
                    }
                }
                """);
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'java'; id 'dev.elide.cloud' }
                elideCloud {
                    executable.set(file('../cli').absolutePath)
                    buildId.set('demo')
                }
                elideCloudUpload { source.set(tasks.jar.archiveFile) }
                """);
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve("Demo.java"),
                "public class Demo {}");
        return project;
    }

    @BeforeEach void setup() throws Exception {
        Path cli = root.resolve("cli");
        Files.writeString(cli, """
                #!/bin/sh
                set -eu
                cd "$(dirname "$0")"
                cat >/dev/null
                echo "$2" >> calls
                case "$2" in
                  gradle-get)
                    if ! test -e cached; then
                      echo '{"error":{"message":"HTTP 404 Not Found"}}' >&2
                      exit 1
                    fi
                    cp cached "$6"
                    cat receipt ;;
                  gradle-put)
                    cp "$6" cached
                    hash=$(shasum -a 256 cached | cut -d' ' -f1)
                    printf '{"headers":{"etag":"\\\\"%s\\\\""}}' "$hash" > receipt
                    echo '{}' ;;
                  *) echo 'secret-must-not-appear' >&2; exit 3 ;;
                esac
                """);
        assertTrue(cli.toFile().setExecutable(true));
    }

    GradleRunner runner(Path project, String version, String... tasks) {
        var args = new ArrayList<>(List.of("--build-cache", "--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--max-workers=2"));
        args.addAll(List.of(tasks));
        return GradleRunner.create().withPluginClasspath().withProjectDir(project.toFile())
                .withGradleVersion(version).withArguments(args);
    }

    @ParameterizedTest
    @MethodSource("dev.elide.gradle.GradleConsumers#versions")
    void restoresChecksummedCacheAndRespectsOfflineAndReadOnly(String version) throws Exception {
        var first = project("first");
        var second = project("second");
        var calls = root.resolve("calls");
        runner(first, version, "help").build();
        assertFalse(Files.exists(calls));
        runner(first, version, "compileJava", "-Pwriter").build();
        if (org.gradle.util.GradleVersion.version(version).compareTo(org.gradle.util.GradleVersion.version("7.5")) < 0) {
            assertTrue(runner(first, version, "compileJava", "-Pwriter").build().getOutput().contains("Reusing configuration cache"));
            assertFalse(Files.exists(calls));
            return;
        }
        assertEquals(List.of("gradle-get","gradle-put"), Files.readAllLines(calls));
        var restore = runner(second, version, "clean", "compileJava");
        assertEquals(TaskOutcome.FROM_CACHE, restore.build().task(":compileJava").getOutcome());
        assertTrue(restore.build().getOutput().contains("Reusing configuration cache"));
        var before = Files.readAllLines(calls);
        runner(second, version, "clean", "compileJava", "--offline").build();
        assertEquals(before, Files.readAllLines(calls));
        Files.writeString(root.resolve("cached"), "corrupt");
        assertEquals(TaskOutcome.SUCCESS, restore.build().task(":compileJava").getOutcome());
        assertEquals("corrupt", Files.readString(root.resolve("cached")));
    }

    @Test void explicitPublishingPreviewsOfflineAndSuppressesCliErrors() throws Exception {
        var project = project("first");
        var calls = root.resolve("calls");
        var result = runner(project, "9.9.3", "elideCloudUpload", "--preview", "--offline").build();
        assertTrue(result.getOutput().contains("sha256="));
        assertFalse(Files.exists(calls));
        var failed = runner(project, "9.9.3", "elideCloudUpload").buildAndFail();
        assertTrue(failed.getOutput().contains("Cloud access denied"));
        assertFalse(failed.getOutput().contains("secret-must-not-appear"));
    }
}
