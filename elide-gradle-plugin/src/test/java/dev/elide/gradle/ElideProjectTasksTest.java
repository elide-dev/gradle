package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ElideProjectTasksTest {
    @ParameterizedTest
    @ValueSource(strings = {"compile-java-main", "member:task", "member+task", "with spaces", "a.b.", "pack/x?*", "é", "%3A"})
    void taskNamesRoundTrip(String name) {
        String encoded = ElideTargetName.encode(name);
        assertEquals(name, ElideTargetName.decode(encoded));
        assertFalse(encoded.contains(":") || encoded.contains("/") || encoded.endsWith("."));
    }

    @Test void rejectsAmbiguousAddressesAndOptions() {
        assertEquals("core+compile", ElideTargetName.encode("core:compile"));
        assertEquals("core%2Bcompile", ElideTargetName.encode("core+compile"));
        for (String bad : List.of("", "-", "--deploy", "bad%", "abc%00", "abc%0A", "+test", "%78", "trailing."))
            assertNull(ElideTargetName.decode(bad), bad);
    }

    private static final String INITIALIZED = """
            {"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18"}}
            """;
    private static final String INSPECTED = """
            {"jsonrpc":"2.0","id":2,"result":{"structuredContent":{"tasks":[]},"content":[{"text":"private"}]}}
            """;

    @Test void readsOnlyTheRequestedStructuredContent() {
        String notification = """
                {"jsonrpc":"2.0","method":"notifications/message","params":{"text":"private"}}
                """;
        var reply = ElideProjectTasks.response("build/inspect", List.of(INITIALIZED, notification, INSPECTED));
        assertEquals("{\"tasks\":[]}", reply.toString());
    }

    @Test void rejectsIncompleteMalformedDuplicateAndFailedSessionsWithoutEchoingPayloads() {
        for (List<String> replies : List.of(List.of(INITIALIZED), List.of(INSPECTED),
                List.of(INITIALIZED, INSPECTED, INSPECTED), List.of(INITIALIZED, "private"),
                List.of(INITIALIZED, INSPECTED.replace("\"structuredContent\"", "\"isError\":true,\"structuredContent\"")),
                List.of(INITIALIZED, INSPECTED.replace("\"result\"", "\"error\"")))) {
            var failure = assertThrows(GradleException.class, () -> ElideProjectTasks.response("build/inspect", replies));
            assertTrue(failure.getMessage().contains("build/inspect"));
            assertFalse(failure.getMessage().contains("private"));
        }
    }
}
