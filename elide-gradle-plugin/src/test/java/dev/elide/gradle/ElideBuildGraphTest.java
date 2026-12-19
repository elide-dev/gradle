package dev.elide.gradle;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ElideBuildGraphTest {
    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test void inspectionRetainsOnlySortedPublicNamesAndOptionKeys() {
        var inspection = json("""
                {"projectName":"sample","tasks":[
                  {"name":"demo:hello-world","description":"user-supplied text","extra":true},
                  {"name":"demo:maven-graph-0c7da1b19967038a"},
                  {"name":"maven-graph-ab0d0a01517b86e7-selection"},
                  {"name":"custom task"},
                  {"name":"demo:greet","options":[{"name":"output","description":"private"},
                                                   {"name":"dry-run"},{"name":"output"}]}
                ],"globalOptions":[{"name":"workers"}]}
                """);
        assertEquals(List.of("custom task", "demo:greet", "demo:hello-world"), ElideBuildGraph.inspect(inspection));
        var options = ElideBuildGraph.options(inspection);
        assertEquals(List.of("dry-run", "output"), options.get("demo:greet"));
        assertEquals(List.of(), options.get("demo:hello-world"));
        assertFalse(options.toString().contains("private"));
        assertTrue(ElideBuildGraph.inspect(json("{\"tasks\":[]}")).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"tasks\":false}", "{\"tasks\":[{\"name\":\"--help\"}]}",
            "{\"tasks\":[{\"name\":1}]}", "{\"tasks\":[{\"name\":\"a\"},{\"name\":\"a\"}]}",
            "{\"tasks\":[{\"name\":\"a\",\"options\":[{}]}]}"})
    void rejectsInconsistentOrInvalidInspections(String content) {
        assertThrows(GradleException.class, () -> ElideBuildGraph.inspect(json(content)));
    }

    private static JsonObject page(int total, Integer offset, String nodes) {
        return json("""
                {"project":"sample","targets":["demo:greet"],"nodes":[%s],"total":%d,
                 "nextOffset":%s,"prelude":[],"edgeDirection":"task -> prerequisite","extra":{}}
                """.formatted(nodes, total, offset));
    }

    private static final String GREET = """
            {"name":"demo:greet","description":"private","prerequisites":["demo:hello-world"],"groups":["default"]}
            """;
    private static final String HELLO = """
            {"name":"demo:hello-world","prerequisites":[],"groups":["default","compilation"],"future":true}
            """;

    @Test void paginatedWorkspacePreservesCrossPageEdges() {
        var pages = new ElideBuildGraph.Pages();
        assertEquals(1, pages.add(page(2, 1, GREET)));
        assertThrows(GradleException.class, pages::finish);
        assertNull(pages.add(page(2, null, HELLO)));
        var graph = pages.finish();
        assertEquals("sample", graph.project());
        assertEquals(List.of("demo:greet"), graph.targets());
        assertEquals(List.of(
                new ElideBuildGraph.Node("demo:greet", List.of("demo:hello-world"), List.of("default")),
                new ElideBuildGraph.Node("demo:hello-world", List.of(), List.of("compilation", "default"))),
                graph.nodes());
        assertThrows(GradleException.class, () -> pages.add(page(2, null, HELLO)));
    }

    @Test void driverOnlyPlansHaveNoTaskNodes() {
        var pages = new ElideBuildGraph.Pages();
        assertNull(pages.add(json("""
                {"project":"sample","targets":["clean"],"nodes":[],"total":0,"nextOffset":null,
                 "prelude":["clean"],"edgeDirection":"task -> prerequisite"}
                """)));
        assertEquals(List.of("clean"), pages.finish().prelude());
        assertEquals(List.of(), pages.finish().nodes());
    }

    @Test void rejectsCyclesAndMissingEdgesAfterReceivingAllPages() {
        var pages = new ElideBuildGraph.Pages();
        pages.add(page(1, null, GREET));
        assertThrows(GradleException.class, pages::finish);
        var cyclic = new ElideBuildGraph.Pages();
        cyclic.add(page(2, 1, GREET));
        cyclic.add(page(2, null, HELLO.replace("[]", "[\"demo:greet\"]")));
        assertThrows(GradleException.class, cyclic::finish);
    }

    @Test void rejectsDuplicateNodesAndChangesBetweenPages() {
        for (String field : List.of("project", "targets", "prelude", "edgeDirection", "total")) {
            var pages = new ElideBuildGraph.Pages();
            pages.add(page(2, 1, GREET));
            var second = page(2, null, HELLO);
            second.add(field, json("""
                    {"project":"other","targets":[],"prelude":["clean"],"edgeDirection":"opposite","total":3}
                    """).get(field));
            assertThrows(GradleException.class, () -> pages.add(second));
        }
        var pages = new ElideBuildGraph.Pages();
        pages.add(page(2, 1, GREET));
        assertThrows(GradleException.class, () -> pages.add(page(2, null, GREET)));
    }

    @Test void rejectsPartialPagesWithoutProgressAndInvalidOffsets() {
        for (var broken : List.of(page(3, null, GREET), page(1, 1, GREET), page(3, 2, GREET),
                page(1, 0, ""), page(2, -1, GREET))) {
            assertThrows(GradleException.class, () -> new ElideBuildGraph.Pages().add(broken));
        }
        var partial = page(2, 1, GREET);
        partial.addProperty("nextOffset", 1.5);
        assertThrows(GradleException.class, () -> new ElideBuildGraph.Pages().add(partial));
    }
}
