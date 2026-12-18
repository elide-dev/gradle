package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BuildScanFunctionalTest {
    @TempDir Path directory;

    @ParameterizedTest
    @CsvSource({
            "com.gradle.develocity.agent.gradle,DevelocityConfiguration,develocity",
            "com.gradle.enterprise.gradleplugin,GradleEnterpriseExtension,gradleEnterprise",
            "unrelated,OtherExtension,develocity"
    })
    void addsOnlyPolicyValuesToAnExistingScanWhenEnabled(String namespace, String api, String extension) throws Exception {
        Files.writeString(directory.resolve("settings.gradle"), "rootProject.name='private-project-name'");
        var fixture = directory.resolve(api + ".java");
        Files.writeString(fixture, """
                package %s;
                public class %s {
                    public RecordingScan getBuildScan() { return new RecordingScan(); }
                    public static class RecordingScan {
                        public void tag(String tag) { System.out.println("Captured " + tag); }
                        public void value(String key, String value) { System.out.println("Captured " + key + "=" + value); }
                    }
                }
                """.formatted(namespace, api));
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", directory.resolve("fixture").toString(), fixture.toString()));
        Files.writeString(directory.resolve("build.gradle"), """
                import %s.%s
                buildscript { dependencies { classpath files("fixture") } }
                plugins { id 'dev.elide' }
                extensions.add(%s, '%s', new %s())
                elide {
                    persistentCompiler.set(true)
                    runtime {
                        mode = dev.elide.gradle.ElideRuntimeMode.MANAGED
                        version = 'sensitive-version'
                    }
                }
                """.formatted(namespace, api, api, extension, api));
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(directory.toFile());
        var flags = List.of("--configuration-cache", "--configuration-cache-problems=fail",
                "--warning-mode=fail", "--no-scan", "--offline", "--max-workers=2", "help");
        assertFalse(runner.withArguments(flags).build().getOutput().contains("Captured "));
        var args = new java.util.ArrayList<>(flags);
        args.add("-Pelide.buildScan=true");
        var output = runner.withArguments(args).build().getOutput();
        var expected = namespace.equals("unrelated") ? List.of() : List.of(
                "Captured Elide", "Captured Elide runtime policy=MANAGED",
                "Captured Elide compiler policy=worker", "Captured Elide dependency policy=LEGACY",
                "Captured Elide verification reports=gradle-and-portable");
        assertEquals(expected, output.lines().filter(line -> line.startsWith("Captured ")).toList(), output);
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache."));
    }
}
