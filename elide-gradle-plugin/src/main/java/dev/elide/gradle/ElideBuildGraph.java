package dev.elide.gradle;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.gradle.api.GradleException;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Selected fields of Elide's MCP build/inspect and build/graph structuredContent. */
record ElideBuildGraph(String project, List<String> targets, List<String> prelude, List<Node> nodes) {
    record Node(String name, List<String> prerequisites, List<String> groups) {}

    private static final Pattern MAVEN_PHASE = Pattern.compile("maven-graph-[a-f0-9]+(?:-selection)?");

    static List<String> inspect(JsonObject inspection) {
        return List.copyOf(options(inspection).keySet());
    }

    /** Only public target and option names are suitable for registration. Keep internal nodes in the graph. */
    static Map<String, List<String>> options(JsonObject inspection) {
        var result = new TreeMap<String, List<String>>();
        var seen = new HashSet<String>();
        for (var entry : array(inspection, "tasks")) {
            var task = object(entry, "task");
            var name = name(task.get("name"), "task");
            if (!seen.add(name)) throw invalid("duplicate inspected task");
            if (MAVEN_PHASE.matcher(name.substring(name.lastIndexOf(':') + 1)).matches()) continue;
            var flags = new TreeSet<String>();
            if (task.has("options")) {
                for (var option : array(task, "options")) {
                    flags.add(name(object(option, "option").get("name"), "option"));
                }
            }
            result.put(name, List.copyOf(flags));
        }
        return Collections.unmodifiableMap(result);
    }

    /** Accumulates consecutive pages of one graph request. Edges can point into later pages. */
    static final class Pages {
        private record Header(String project, List<String> targets, List<String> prelude, int total) {}

        private final Map<String, Node> nodes = new TreeMap<>();
        private Header header;
        private boolean complete;

        /** Returns the offset for the next request, or null once all nodes have arrived. */
        Integer add(JsonObject page) {
            if (complete) throw invalid("unexpected page after the final page");
            if (!"task -> prerequisite".equals(string(page.get("edgeDirection"), "edgeDirection")))
                throw invalid("unsupported edge direction");
            var project = page.get("project");
            var current = new Header(project == null || project.isJsonNull() ? null : string(project, "project"),
                    names(page, "targets"), names(page, "prelude"), count(page.get("total"), "total"));
            if (header == null) header = current;
            else if (!header.equals(current)) throw invalid("graph metadata changed between pages");

            int previous = nodes.size();
            for (var item : array(page, "nodes")) {
                var task = object(item, "node");
                var name = name(task.get("name"), "node");
                var node = new Node(name, sortedNames(task, "prerequisites"), sortedNames(task, "groups"));
                if (nodes.putIfAbsent(name, node) != null) throw invalid("duplicate graph node");
            }

            var next = page.get("nextOffset");
            if (next == null || next.isJsonNull()) {
                if (nodes.size() != header.total()) throw invalid("node count differs from total");
                complete = true;
                return null;
            }
            int offset = count(next, "nextOffset");
            if (offset != nodes.size() || offset <= previous || offset >= header.total())
                throw invalid("inconsistent nextOffset");
            return offset;
        }

        ElideBuildGraph finish() {
            if (!complete) throw invalid("incomplete graph");
            // Count incoming edges in Elide's task -> prerequisite direction. Process iteratively
            // because large workspaces can have chains deeper than the Java call stack.
            var incoming = new HashMap<String, Integer>();
            for (var node : nodes.values()) {
                for (var prerequisite : node.prerequisites()) {
                    if (!nodes.containsKey(prerequisite)) throw invalid("missing prerequisite node");
                    incoming.merge(prerequisite, 1, Integer::sum);
                }
            }
            var queue = new ArrayDeque<String>();
            for (var name : nodes.keySet()) if (!incoming.containsKey(name)) queue.add(name);
            int visited = 0;
            while (!queue.isEmpty()) {
                visited++;
                for (var prerequisite : nodes.get(queue.remove()).prerequisites()) {
                    if (incoming.merge(prerequisite, -1, Integer::sum) == 0) queue.add(prerequisite);
                }
            }
            if (visited != nodes.size()) throw invalid("cycle in task prerequisites");
            return new ElideBuildGraph(header.project(), header.targets(), header.prelude(), List.copyOf(nodes.values()));
        }
    }

    private static List<String> sortedNames(JsonObject node, String field) {
        var values = names(node, field);
        var sorted = new TreeSet<>(values);
        if (sorted.size() != values.size()) throw invalid("duplicate entry in " + field);
        return List.copyOf(sorted);
    }

    private static List<String> names(JsonObject object, String field) {
        var values = new ArrayList<String>();
        for (var entry : array(object, field)) values.add(name(entry, field));
        return List.copyOf(values);
    }

    private static JsonArray array(JsonObject object, String field) {
        var value = object.get(field);
        if (value == null || !value.isJsonArray()) throw invalid("expected array for " + field);
        return value.getAsJsonArray();
    }

    private static JsonObject object(JsonElement entry, String field) {
        if (!entry.isJsonObject()) throw invalid("expected object for " + field);
        return entry.getAsJsonObject();
    }

    private static String name(JsonElement value, String field) {
        var text = string(value, field);
        if (text.startsWith("-")) throw invalid("unexpected flag in " + field);
        return text;
    }

    private static String string(JsonElement value, String field) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw invalid("expected string for " + field);
        var text = value.getAsString();
        if (text.isBlank() || text.chars().anyMatch(Character::isISOControl)) throw invalid("invalid " + field);
        return text;
    }

    private static int count(JsonElement value, String field) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try {
                int count = Integer.parseInt(value.getAsString());
                if (count >= 0) return count;
            } catch (NumberFormatException ignored) {
                // Avoid including raw content from the project in diagnostics.
            }
        }
        throw invalid("expected nonnegative integer for " + field);
    }

    private static GradleException invalid(String detail) {
        return new GradleException("Invalid Elide MCP build response: " + detail);
    }
}
