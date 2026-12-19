package dev.elide.gradle;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Path;

class PkgStConsumerTest {
    @ParameterizedTest(name = "pkg.st routing on Gradle {0}")
    @MethodSource("dev.elide.gradle.GradleConsumers#versions")
    void resolvesThroughMirrors(String gradleVersion, @TempDir Path directory) throws IOException {
        PkgStFunctionalTest.checkRouting(directory, gradleVersion);
    }
}
