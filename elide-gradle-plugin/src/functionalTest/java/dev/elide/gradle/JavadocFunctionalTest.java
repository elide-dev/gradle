package dev.elide.gradle;

import static org.junit.jupiter.api.Assertions.*;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import javax.tools.ToolProvider;

/** Runs the JDK documentation tool behind the Elide CLI boundary on every supported host. */
class JavadocFunctionalTest {
    @TempDir Path root;

    @Test
    void docsAreIndependentRelocatableAndInvalidateOnSourceEdits() throws Exception {
        var fixture = root.resolve("fixture");
        Files.createDirectories(fixture);
        var command = fixture.resolve("javadoc.java");
        Files.writeString(command, """
                public class javadoc {
                    public static void main(String[] args) {
                        if (!java.util.Arrays.asList(args).subList(0,3).equals(
                                java.util.List.of("--theme", "default", "--"))) throw new AssertionError();
                        int status = javax.tools.ToolProvider.getSystemDocumentationTool().run(
                                null, null, null, java.util.Arrays.copyOfRange(args, 3, args.length));
                        System.exit(status);
                    }
                }
                """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, command.toString()));
        Path executable = Path.of(System.getProperty("java.home"), "bin",
                PlatformFixture.isWindows() ? "java.exe" : "java");
        var environment = new HashMap<>(System.getenv());
        environment.put("CLASSPATH", fixture.toString());
        var runner = GradleRunner.create().withPluginClasspath().withEnvironment(environment)
                .withArguments("elideJavadoc", "--warning-mode=fail", "--configuration-cache",
                        "--configuration-cache-problems=fail", "--build-cache", "--max-workers=2");
        for (String checkout : new String[] {"first", "second checkout"}) {
            Path project = root.resolve(checkout);
            Path source = project.resolve("other sources/example/Api.java");
            Files.createDirectories(source.getParent());
            Files.writeString(source, "package example; /** Example class. */ public final class Api { private Api() {} }");
            Files.writeString(project.resolve("settings.gradle"), """
                    rootProject.name='api'
                    buildCache { local { directory = file('../cache') } }
                    """);
            Files.writeString(project.resolve("build.gradle"), """
                    plugins { id 'dev.elide'; id 'java' }
                    elide { compiler = false; runtime { executable = layout.projectDirectory.file('%s') } }
                    sourceSets.main.java.srcDir('other sources')
                    tasks.compileJava.options.release.set(17)
                    """.formatted(executable.toString().replace("\\", "/").replace("'", "\\'")));
            var build = runner.withProjectDir(project.toFile()).build();
            assertNull(build.task(":compileJava"));
            assertNull(build.task(":javadoc"));
            assertEquals(checkout.equals("first") ? TaskOutcome.SUCCESS : TaskOutcome.FROM_CACHE,
                    build.task(":elideJavadoc").getOutcome(), build.getOutput());
            Path page = project.resolve("build/docs/elideJavadoc/example/Api.html");
            String html = Files.readString(page);
            assertTrue(html.contains("Example class."));
            assertFalse(html.contains(root.toString()));
            assertFalse(html.contains("name=\"dc.created\""));
            var second = runner.build();
            assertTrue(second.getOutput().contains("Reusing configuration cache."), second.getOutput());
            assertEquals(TaskOutcome.UP_TO_DATE, second.task(":elideJavadoc").getOutcome());
            if (checkout.equals("first")) {
                Files.writeString(source, Files.readString(source).replace("Example class.", "Updated class."));
                assertEquals(TaskOutcome.SUCCESS, runner.build().task(":elideJavadoc").getOutcome());
                assertTrue(Files.readString(page).contains("Updated class."));
                Files.delete(source);
                runner.build();
                assertFalse(Files.exists(page));
            }
        }
    }
}
