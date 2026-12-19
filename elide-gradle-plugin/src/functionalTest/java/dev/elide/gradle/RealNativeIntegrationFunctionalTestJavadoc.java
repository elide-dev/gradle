package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.*;

class RealNativeIntegrationFunctionalTestJavadoc {
    @Test
    void cliDocsAndPublishedJavadocHaveDistinctProducers(@TempDir Path root) throws Exception {
        Path executable = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE"));
        var runner = GradleRunner.create().withPluginClasspath()
                .withArguments("elideJavadoc", "publish", "--offline", "--max-workers=2",
                        "--configuration-cache", "--configuration-cache-problems=fail",
                        "--build-cache", "--warning-mode=fail");
        for (String name : new String[] {"original", "relocated checkout"}) {
            Path project = root.resolve(name);
            var source = project.resolve("src/main/java/example/Model.java");
            Files.createDirectories(source.getParent());
            Files.writeString(source, "package example; /** Portable API. */ public class Model { private Model() {} }");
            Files.writeString(project.resolve("settings.gradle"), """
                    rootProject.name = 'sample'
                    buildCache { local { directory = file('../cache') } }
                    """);
            Files.writeString(project.resolve("build.gradle"), """
                    plugins { id 'java'; id 'maven-publish'; id 'dev.elide' }
                    group = 'example'
                    version = '1'
                    java { withJavadocJar() }
                    elide { compiler = false; runtime { executable = layout.projectDirectory.file('%s') } }
                    publishing {
                        publications { main(MavenPublication) { from components.java } }
                        repositories { maven { url = uri(layout.buildDirectory.dir('repo')) } }
                    }
                    """.formatted(executable.toAbsolutePath().toString().replace("\\", "/").replace("'", "\\'")));
            var build = runner.withProjectDir(project.toFile()).build();
            assertEquals(name.equals("original") ? TaskOutcome.SUCCESS : TaskOutcome.FROM_CACHE,
                    build.task(":elideJavadoc").getOutcome(), build.getOutput());
            String page = "example/Model.html";
            String html = Files.readString(project.resolve("build/docs/elideJavadoc").resolve(page));
            assertTrue(html.contains("Portable API."));
            assertFalse(html.contains("name=\"dc.created\""));
            assertFalse(html.contains(root.toString()));
            var jar = project.resolve("build/repo/example/sample/1/sample-1-javadoc.jar");
            try (var archive = new JarFile(jar.toFile())) {
                assertArrayEquals(Files.readAllBytes(project.resolve("build/docs/javadoc").resolve(page)),
                        archive.getInputStream(archive.getJarEntry(page)).readAllBytes());
            }
            var repeat = runner.build();
            assertTrue(repeat.getOutput().contains("Reusing configuration cache."));
            assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(":elideJavadoc").getOutcome());
        }
    }
}
