package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ElideJvmJarTest {
    @Test void escapesStringContentWithoutAllowingInterpolation() {
        assertEquals("\"a\\n\\r\\t\\\"\\\\(x) ☃\"", ElideJvmJar.literal("a\n\r\t\"\\(x) ☃"));
        assertThrows(GradleException.class, () -> ElideJvmJar.literal("\0"));
        assertThrows(GradleException.class, () -> ElideJvmJar.literal("\uD800"));
    }
}
