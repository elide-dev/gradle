package dev.elide.gradle;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.MalformedJsonException;
import org.gradle.api.GradleException;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Optional per-invocation report index proposed in elide-dev/runtime#4043. */
record ElideReportManifest(String outcome, boolean complete, List<Entry> reports) {
    record Entry(String kind, String format, String path) {}

    static Optional<ElideReportManifest> read(Path root) throws IOException {
        Path index = root.resolve("reports.json");
        if (Files.isSymbolicLink(root)) throw invalid("report root is a symbolic link");
        if (Files.notExists(index, NOFOLLOW_LINKS)) return Optional.empty();
        if (!Files.isRegularFile(index, NOFOLLOW_LINKS)) throw invalid("index must be a regular file");

        try (var input = Files.newInputStream(index, NOFOLLOW_LINKS);
             var json = new JsonReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()))) {
            json.setStrictness(Strictness.STRICT);
            var manifest = parse(json);
            if (json.peek() != JsonToken.END_DOCUMENT) throw invalid("unexpected trailing data");
            manifest.validateFiles(root.toRealPath());
            return Optional.of(manifest);
        } catch (MalformedJsonException | EOFException | CharacterCodingException | IllegalStateException ignored) {
            // The parser's exception can contain raw values and user-provided property names.
            throw invalid("expected a valid UTF-8 JSON document");
        } catch (InvalidPathException ignored) {
            throw invalid("invalid report path");
        } catch (IOException ignored) {
            throw new IOException("Unable to read or verify Elide reports.json and its files.");
        }
    }

    private static ElideReportManifest parse(JsonReader json) throws IOException {
        var fields = new HashSet<String>();
        String outcome = null;
        Boolean complete = null;
        List<Entry> reports = null;
        json.beginObject();
        while (json.hasNext()) {
            switch (field(json, fields)) {
                case "schemaVersion" -> {
                    if (json.peek() != JsonToken.NUMBER || !json.nextString().equals("1"))
                        throw invalid("expected schemaVersion 1");
                }
                case "outcome" -> outcome = text(json);
                case "complete" -> complete = json.nextBoolean();
                case "reports" -> {
                    reports = new ArrayList<>();
                    json.beginArray();
                    while (json.hasNext()) reports.add(entry(json));
                    json.endArray();
                }
                default -> json.skipValue();
            }
        }
        json.endObject();
        if (!fields.contains("schemaVersion") || outcome == null || complete == null || reports == null)
            throw invalid("required fields are schemaVersion, outcome, complete and reports");
        return new ElideReportManifest(outcome, complete, List.copyOf(reports));
    }

    private static Entry entry(JsonReader json) throws IOException {
        var fields = new HashSet<String>();
        String kind = null;
        String format = null;
        String path = null;
        json.beginObject();
        while (json.hasNext()) {
            switch (field(json, fields)) {
                case "kind" -> kind = text(json);
                case "format" -> format = text(json);
                case "path" -> path = text(json);
                default -> json.skipValue();
            }
        }
        json.endObject();
        if (kind == null || format == null || path == null)
            throw invalid("each report requires kind, format and path");
        return new Entry(kind, format, path);
    }

    private static String field(JsonReader json, Set<String> fields) throws IOException {
        String name = json.nextName();
        if (!fields.add(name)) throw invalid("duplicate field");
        return name;
    }

    private static String text(JsonReader json) throws IOException {
        if (json.peek() != JsonToken.STRING) throw invalid("expected a string");
        var value = json.nextString();
        if (value.isBlank()) throw invalid("expected a nonempty string");
        return value;
    }

    private void validateFiles(Path root) throws IOException {
        var paths = new HashSet<Path>();
        paths.add(root.resolve("reports.json").toRealPath());
        for (var entry : reports) {
            String name = entry.path();
            // Require portable, forward-slash paths even when the current host accepts other spellings.
            if (name.contains("\\") || name.contains(":") || name.chars().anyMatch(Character::isISOControl))
                throw invalid("expected a relative report path");
            Path file = root;
            for (var part : name.split("/", -1)) {
                if (part.isEmpty() || part.equals(".") || part.equals(".."))
                    throw invalid("expected a relative report path without empty or dot segments");
                file = file.resolve(part);
                if (Files.isSymbolicLink(file)) throw invalid("report path contains a symbolic link");
            }
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw invalid("report must be an existing regular file");
            var actual = file.toRealPath();
            if (!actual.startsWith(root)) throw invalid("report escapes its root");
            if (!paths.add(actual)) throw invalid("duplicate or reserved report path");
        }
    }

    private static GradleException invalid(String detail) {
        return new GradleException("Invalid Elide reports.json: " + detail);
    }
}
