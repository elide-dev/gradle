package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ElideProjectQueryFunctionalTest {
    @ParameterizedTest
    @ValueSource(strings = {"7.4.2", "9.9.3"})
    void rejectsMalformedReportsEvenAfterASuccessfulExit(String version, @TempDir Path root) throws Exception {
        var executable = root.resolve(PlatformFixture.executableName("elide"));
        Files.writeString(executable, PlatformFixture.isWindows()
                ? "@echo off\r\ntype response\r\n" : "#!/bin/sh\ncat response\n");
        if (!PlatformFixture.isWindows()) assertTrue(executable.toFile().setExecutable(true));
        Files.writeString(root.resolve("elide.pkl"), "name = \"fixture\"\n");
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'queries'\n");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide { runtime { executable = layout.projectDirectory.file('%s') } }
                tasks.register('query', dev.elide.gradle.ElideProjectQuery) {
                    operation.set('export')
                    format.set(providers.gradleProperty('reportFormat').orElse('json'))
                    outputFile.set(layout.buildDirectory.file('report'))
                }
                """.formatted(executable.getFileName()));
        var runner = GradleRunner.create().withGradleVersion(version).withPluginClasspath().withProjectDir(root.toFile())
                .withArguments("query", "--offline", "--warning-mode=fail", "--configuration-cache",
                        "--configuration-cache-problems=fail", "--max-workers=2");
        var response = root.resolve("response");
        var output = root.resolve("build/report");
        String valid = "{\"name\":\"fixture\"}";
        Files.writeString(response, valid);
        runner.build();
        assertEquals(valid, Files.readString(output));
        Files.writeString(response, valid + " arbitrary-trailing-report-content");
        var invalid = runner.buildAndFail();
        assertTrue(invalid.getOutput().contains("Reusing configuration cache"), invalid.getOutput());
        assertTrue(invalid.getOutput().contains("Expected a JSON object"), invalid.getOutput());
        assertFalse(invalid.getOutput().contains("arbitrary-trailing-report-content"));
        assertEquals(valid, Files.readString(output));
        Files.writeString(response, "<project><modelVersion>4.0.0</modelVersion>");
        var pom = runner.withArguments("query", "-PreportFormat=pom", "--offline", "--warning-mode=fail",
                "--max-workers=2").buildAndFail();
        assertTrue(pom.getOutput().contains("Expected a Maven POM"), pom.getOutput());
        assertEquals(valid, Files.readString(output));
        var unknown = runner.withArguments("query", "-PreportFormat=unknown", "--offline", "--warning-mode=fail",
                "--max-workers=2").buildAndFail();
        assertTrue(unknown.getOutput().contains("for elide project export"), unknown.getOutput());
        assertEquals(valid, Files.readString(output));
    }
}
