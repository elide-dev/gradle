package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ElideReportIndexTest {
    @Test
    void escapesEachSegmentWithoutChangingItsFileName() {
        var path = Path.of("test & check", "café + 100% #1", "%2e%2e", "results.html");
        var link = ElideReportIndex.url(path);
        assertEquals("test%20%26%20check/caf%C3%A9%20%2B%20100%25%20%231/%252e%252e/results.html", link);
        var uri = URI.create(link);
        assertFalse(uri.isAbsolute());
        assertNull(uri.getFragment());
        assertNull(uri.getQuery());
        assertEquals(path, Path.of(uri.getPath()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ".", "..", "folder/../secret", "./report.html"})
    void rejectsPathsThatCouldRedirectTheLink(String path) {
        assertThrows(GradleException.class, () -> ElideReportIndex.url(Path.of(path)));
        assertThrows(GradleException.class, () -> ElideReportIndex.url(Path.of(path).toAbsolutePath()));
    }
}
