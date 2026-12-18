package dev.elide.gradle;

import com.google.gson.*;
import org.gradle.api.GradleException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

record ElideFinding(String tool, String rule, String path, String severity, String message,
                    String help, int line, int column, JsonObject raw) {
    record Report(List<ElideFinding> findings, JsonArray tools) {}

    static List<ElideFinding> read(Path source) throws IOException {
        return readReport(source).findings();
    }

    static Report readReport(Path source) throws IOException {
        var result = new ArrayList<ElideFinding>();
        try (var reader = Files.newBufferedReader(source)) {
            var doc = JsonParser.parseReader(reader).getAsJsonObject();
            if (doc.get("version").getAsInt() != 1) throw new GradleException("Unknown report version in " + source);
            for (var item : doc.getAsJsonArray("findings")) result.add(parse(item.getAsJsonObject()));
            return new Report(result, doc.has("tools") ? doc.getAsJsonArray("tools") : new JsonArray());
        }
    }

    static ElideFinding parse(JsonObject item) {
        String tool = item.get("tool").getAsString();
        String rule = item.has("rule") ? item.get("rule").getAsString() : item.get("category").getAsString();
        String path = item.get("path").getAsString().replace('\\', '/');
        String level = item.get("severity").getAsString();
        JsonObject start = item.getAsJsonObject("start");
        int line = start == null ? 1 : start.get("line").getAsInt();
        int column = start == null ? 1 : start.get("column").getAsInt();
        if (!Set.of("error", "warning", "info").contains(level) || line < 1 || column < 1
                || path.isBlank() || path.startsWith("/") || path.matches("^[A-Za-z]:.*")
                || Path.of(path).normalize().startsWith(".."))
            throw new GradleException("Invalid " + tool + " finding for " + path);
        return new ElideFinding(tool, rule, path, level, item.get("message").getAsString(),
                item.has("help") ? item.get("help").getAsString() : "", line, column, item);
    }

    String identity() {
        return path + ":" + line + ":" + column + ": " + severity + " [" + tool + "/" + rule + "] " + message;
    }
}
