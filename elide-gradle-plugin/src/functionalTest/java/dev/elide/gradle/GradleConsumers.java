package dev.elide.gradle;

import org.gradle.util.GradleVersion;
import org.junit.jupiter.params.provider.Arguments;

import java.util.Arrays;
import java.util.stream.Stream;

/** Default PR subset, or explicitly selected scheduled lanes. Always run these consumers on JDK 17. */
public final class GradleConsumers {
    private GradleConsumers() {}

    public static Stream<String> versions() {
        return Arrays.stream(System.getProperty("elide.consumerGradle", "7.4.2,7.6.4,8.14.5,9.7.1,9.9.3").split(","))
                .map(String::trim).distinct().map(version -> GradleVersion.version(version).getVersion());
    }

    public static Stream<Arguments> compilerModes() {
        return versions().flatMap(v -> Stream.of(Arguments.of(v, false), Arguments.of(v, true)));
    }

    static boolean nativeReports(String version) {
        return GradleVersion.version(version).compareTo(GradleVersion.version("8.13")) >= 0;
    }
}
