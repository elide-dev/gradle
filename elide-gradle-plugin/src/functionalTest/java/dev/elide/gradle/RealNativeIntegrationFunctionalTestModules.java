package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Compile a modular application whose generated Java source depends on a separate processor project. */
class RealNativeIntegrationFunctionalTestModules {
    @TempDir Path root;

    private void write(String file, String text) throws Exception {
        var target = root.resolve(file);
        Files.createDirectories(target.getParent());
        Files.writeString(target, text);
    }

    private void processor(int number) throws Exception {
        write("processor/src/main/java/codegen/Generate.java", """
                package codegen;
                import java.util.Set;
                import javax.annotation.processing.*;
                import javax.lang.model.SourceVersion;
                import javax.lang.model.element.TypeElement;

                @SupportedAnnotationTypes("*")
                public class Generate extends AbstractProcessor {
                    private boolean written;
                    public SourceVersion getSupportedSourceVersion() { return SourceVersion.latestSupported(); }
                    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
                        if (written || round.processingOver()) return false;
                        written = true;
                        try (var output = processingEnv.getFiler().createSourceFile("demo.Value").openWriter()) {
                            output.write("package demo; final class Value { static final int NUMBER = %d; }");
                        } catch (java.io.IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                        return false;
                    }
                }
                """.formatted(number));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void modulePathAndProcessorClasspathStaySeparate(boolean worker) throws Exception {
        write("settings.gradle", """
                rootProject.name = 'module-probe'
                include 'processor', 'library'
                buildCache { local { directory = file('cache') } }
                """);
        write("processor/build.gradle", "plugins { id 'java' }");
        write("processor/src/main/resources/META-INF/services/javax.annotation.processing.Processor", "codegen.Generate\n");
        processor(40);
        write("library/build.gradle", "plugins { id 'java-library' }");
        write("library/src/main/java/module-info.java", "module demo.library { exports math; }");
        write("library/src/main/java/math/Maths.java",
                "package math; public class Maths { public static int plusTwo(int n) { return n + 2; } }");
        write("build.gradle", """
                plugins { id 'application'; id 'dev.elide' }
                elide {
                    runtime { executable = layout.projectDirectory.file(System.getenv('ELIDE_INTEGRATION_EXECUTABLE')) }
                    dependencyMode.set(dev.elide.gradle.ElideDependencyMode.GRADLE)
                    persistentCompiler.set(%s)
                }
                dependencies {
                    implementation project(':library')
                    annotationProcessor project(':processor')
                }
                compileJava.options.release.set(17)
                application { mainModule.set('demo.app'); mainClass.set('demo.Main') }
                """.formatted(worker));
        write("src/main/java/module-info.java", "module demo.app { requires demo.library; }");
        write("src/main/java/demo/Main.java", """
                package demo;
                public class Main {
                    public static void main(String[] args) {
                        System.out.println("Generated result " + math.Maths.plusTwo(Value.NUMBER));
                    }
                }
                """);
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(root.toFile())
                .withArguments("run", "--parallel", "--offline", "--max-workers=2", "--no-watch-fs",
                        "--configuration-cache", "--configuration-cache-problems=fail", "--build-cache",
                        "--warning-mode=fail", "--stacktrace");
        assertTrue(runner.build().getOutput().contains("Generated result 42"));
        var unchanged = runner.build();
        assertTrue(unchanged.getOutput().contains("Reusing configuration cache"));
        assertEquals(TaskOutcome.UP_TO_DATE, unchanged.task(":compileJava").getOutcome());
        processor(41);
        var changed = runner.build();
        assertEquals(TaskOutcome.SUCCESS, changed.task(":compileJava").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, changed.task(":library:compileJava").getOutcome());
        assertTrue(changed.getOutput().contains("Generated result 43"), changed.getOutput());
    }
}
