package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class NamedTargetFunctionalTest {
    @TempDir Path project;

    private GradleRunner runner(String version, String configuration) throws Exception {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'targets'");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide {
                    runtime { mode = dev.elide.gradle.ElideRuntimeMode.MANAGED }
                    %s
                }
                """.formatted(configuration));
        return GradleRunner.create().withGradleVersion(version).withPluginClasspath().withProjectDir(project.toFile())
                .withArguments("elideTargets", "--json", "--offline", "--configuration-cache",
                        "--configuration-cache-problems=fail", "--warning-mode=fail", "--max-workers=2");
    }

    @ParameterizedTest
    @MethodSource("dev.elide.gradle.GradleConsumers#versions")
    void listsTargetsWithoutRealizingThem(String version) throws Exception {
        var run = runner(version, """
                bundle('admin') { throw new AssertionError('unexpected bundle realization') }
                site('docs') { throw new AssertionError('unexpected site realization') }
                build('server') { flags.put('private', 'do-not-log') }
                test('smoke') { paths.add('private-path') }
                python('tools') { throw new AssertionError('unexpected script realization') }
                """);
        var result = run.build();
        assertNull(result.task(":prepareElideRuntime"));
        assertTrue(result.getOutput().contains("\"elideSiteDocs\":\"generated-site\""));
        assertTrue(result.getOutput().contains("\"elideBundleAdmin\":\"entry-file\""));
        assertFalse(result.getOutput().contains("do-not-log"));
        assertFalse(result.getOutput().contains("private-path"));
        assertTrue(run.build().getOutput().contains("Reusing configuration cache"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bundle('../escape') {}", "site('zip') {}", "site('docsZip') {}",
            "python('') {}", "test('Suite') {}", "bundle('x') {}; bundle('x') {}"})
    void rejectsAmbiguousNames(String block) throws Exception {
        var output = runner(org.gradle.util.GradleVersion.current().getVersion(), block).buildAndFail().getOutput();
        assertTrue(output.contains("target name") || output.contains("reserved"), output);
    }
}
