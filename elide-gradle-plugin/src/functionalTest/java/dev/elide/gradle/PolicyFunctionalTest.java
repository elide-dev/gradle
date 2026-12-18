package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PolicyFunctionalTest {
    @Test void earlyCompileRealizationHonorsFinalPolicyInIsolatedProjects(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("settings.gradle"), "include 'a', 'b'");
        for (String name : java.util.List.of("a", "b")) {
            Path module = Files.createDirectories(root.resolve(name));
            Files.writeString(module.resolve("build.gradle"), """
                    plugins { id 'java'; id 'dev.elide' }
                    tasks.named('compileJava').get()
                    elide {
                        compiler = false
                        dependencyMode.set(dev.elide.gradle.ElideDependencyMode.GRADLE)
                        runtime { executable = layout.projectDirectory.file('missing') }
                    }
                    tasks.register('unused') { throw new GradleException('eager task') }
                    """);
            Files.writeString(Files.createDirectories(module.resolve("src/main/java")).resolve("Demo.java"), "class Demo {}");
        }
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(root.toFile())
                .withArguments("compileJava", "--parallel", "--offline", "--configuration-cache",
                        "--configuration-cache-problems=fail", "--warning-mode=fail", "--max-workers=2",
                        "-Dorg.gradle.unsafe.isolated-projects=true");
        var result = runner.build();
        assertNull(result.task(":a:prepareElideRuntime"));
        assertNull(result.task(":b:elideInstall"));
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache"));
    }

    @Test @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void doctorReportsEffectivePolicyWithoutProducingReports(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("settings.gradle"), "");
        assertTrue(Files.writeString(root.resolve("elide"), "#!/bin/sh\necho runtime-info\n").toFile().setExecutable(true));
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                layout.buildDirectory.set(layout.projectDirectory.dir('out'))
                elide { runtime { executable = layout.projectDirectory.file('elide') } }
                """);
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(root.toFile())
                .withArguments("elideDoctor", "-Pelide.builder.javac.enable=false", "--offline",
                        "--configuration-cache", "--configuration-cache-problems=fail", "--warning-mode=fail");
        runner.build();
        String output = runner.build().getOutput();
        assertTrue(output.contains("runtime=EXPLICIT compiler=gradle dependencies=LEGACY offline=true"), output);
        assertTrue(output.contains("out/reports/elide") && output.contains("runtime-info"));
        assertFalse(Files.exists(root.resolve("out/reports/elide")));
    }
}
