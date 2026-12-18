package dev.elide.gradle;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/** Elide's flat TAP 13 stream. The per-suite files omit start IDs, durations and output. */
final class ElideTap {
    private static final Pattern POINT = Pattern.compile("(not ok|ok)(?:\\s+(\\d+))?(?:\\s+-?\\s*(.*))?");
    private static final Pattern PLAN = Pattern.compile("1\\.\\.(\\d+)(?:\\s+#.*)?");
    private static final Pattern START = Pattern.compile("# start (\\d+): (.*)");
    private static final Pattern OUTPUT = Pattern.compile("# out(?: (\\d+))?: (.*)");
    private static final Pattern DIRECTIVE = Pattern.compile("(?i)(?:^|\\s+)#\\s*(skip|todo)\\b.*");
    private static final String METADATA = "# elide-test: ";
    private static final int MAX_DETAIL = 64 * 1024;
    private static final Gson JSON = new Gson();

    enum Status { PASS, SKIPPED, FAILED }

    record Result(int number, String suite, String name, double millis, Status status,
                  String output, String detail) {}

    private record Start(String label, StringBuilder output) {}

    private final Map<Integer, Start> starts = new LinkedHashMap<>();
    private final Set<String> engines = new TreeSet<>();

    Set<String> executedEngines() {
        return Set.copyOf(engines);
    }

    private final List<Result> results = new ArrayList<>();
    private final StringBuilder output = new StringBuilder();
    private final UnaryOperator<String> redact;
    private JsonObject metadata;
    private int plan = -1;
    private boolean ended;
    private String error = "";

    ElideTap(UnaryOperator<String> redact) {
        this.redact = redact;
    }

    List<Result> results() {
        return results;
    }

    Map<String, List<Result>> suites() {
        var groups = new LinkedHashMap<String, List<Result>>();
        results.forEach(result -> groups.computeIfAbsent(result.suite(), ignored -> new ArrayList<>()).add(result));
        return groups;
    }

    String output() {
        return redact.apply(output.toString());
    }

    String error() {
        return error;
    }

    long failures() {
        return results.stream().filter(r -> r.status() == Status.FAILED).count();
    }

    void fail(String reason) {
        error = error.isEmpty() ? reason : error + "\n" + reason;
        results.add(new Result(results.size() + 1, "Elide", "Runner", 0, Status.FAILED, "", reason));
    }

    // Read the captured stream after execution so reporting stays on the Gradle task thread.
    void parse(Reader source) throws IOException {
        var lines = new BufferedReader(source);
        StringBuilder diagnostic = null;
        try {
            for (String line; (line = lines.readLine()) != null; ) {
                if (diagnostic != null) {
                    if (line.equals("  ...")) {
                        int last = results.size() - 1;
                        var point = results.get(last);
                        results.set(last, new Result(point.number(), point.suite(), point.name(),
                                point.millis(), point.status(), point.output(), redact.apply(diagnostic.toString().strip())));
                        diagnostic = null;
                    } else {
                        require(line.isBlank() || line.startsWith(" "), "Unterminated TAP diagnostic");
                        append(diagnostic, line);
                    }
                } else if (line.strip().equals("---") && !results.isEmpty()) {
                    diagnostic = new StringBuilder();
                } else {
                    line(line);
                }
            }
            require(diagnostic == null && metadata == null, "Truncated TAP diagnostic or metadata");
            require(plan >= 0, "Missing TAP plan. Use a runtime supporting test --reporter=tap");
            require(plan == results.size(), "TAP plan expected " + plan + " tests but received " + results.size());
            starts.values().forEach(start -> append(output, start.output().toString()));
        } catch (IllegalArgumentException | JsonParseException | IllegalStateException
                 | UnsupportedOperationException | NullPointerException invalid) {
            fail(invalid instanceof TapError ? invalid.getMessage() : "Invalid TAP number or test metadata");
        }
    }

    private void line(String line) {
        if (line.isBlank() || line.equals("TAP version 13")) return;
        if (line.startsWith("Bail out!")) throw new TapError(redact.apply(line));
        var planned = PLAN.matcher(line);
        var start = START.matcher(line);
        var out = OUTPUT.matcher(line);
        if (planned.matches()) {
            require(plan < 0, "Duplicate TAP plan");
            plan = Integer.parseInt(planned.group(1));
            ended = !results.isEmpty();
        } else if (start.matches()) {
            int id = Integer.parseInt(start.group(1));
            require(starts.put(id, new Start(start.group(2), new StringBuilder())) == null,
                    "Duplicate active TAP start ID");
        } else if (out.matches()) {
            var active = out.group(1) == null ? null : starts.get(Integer.valueOf(out.group(1)));
            append(active == null ? output : active.output(), out.group(2));
        } else if (line.startsWith(METADATA)) {
            require(metadata == null, "Duplicate TAP metadata");
            var value = JSON.fromJson(line.substring(METADATA.length()), JsonObject.class);
            if (value.get("version").getAsInt() == 1) metadata = value;
        } else if (!line.startsWith("#")) {
            var match = POINT.matcher(line);
            if (!match.matches()) {
                require(!line.startsWith("not ok") && !line.startsWith("TAP version"), "Invalid TAP record");
                // JS output before the node:test import may be unframed.
                append(output, line);
                return;
            }
            int number = results.size() + 1;
            require(!ended && (match.group(2) == null || number == Integer.parseInt(match.group(2))),
                    "Unexpected TAP point after " + results.size() + " results");
            point(number, match.group(1).equals("ok"), match.group(3) == null ? "" : match.group(3));
            metadata = null;
        }
    }

    private void point(int number, boolean passed, String description) {
        var directive = DIRECTIVE.matcher(description);
        String details = directive.find() ? description.substring(directive.start()).strip() : "";
        String label = details.isEmpty() ? description : description.substring(0, directive.start());
        String name = label.replace("\\#", "#").replace("\\\\", "\\");
        var status = !details.isEmpty() ? Status.SKIPPED : passed ? Status.PASS : Status.FAILED;
        String suite = "Elide";
        double millis = 0;
        Start start = null;
        if (metadata != null) {
            require(number == metadata.get("number").getAsInt(), "TAP metadata point number mismatch");
            start = starts.remove(metadata.get("start").getAsInt());
            name = metadata.get("name").getAsString();
            List<String> segments = new ArrayList<>();
            for (String key : List.of("engine", "sourceSet", "file")) {
                if (metadata.has(key)) segments.add(metadata.get(key).getAsString());
            }
            if (metadata.has("containers")) {
                metadata.getAsJsonArray("containers").forEach(item -> segments.add(item.getAsString()));
            }
            if (!segments.isEmpty()) suite = String.join(" > ", segments);
            millis = metadata.get("durationMs").getAsDouble();
            require(Double.isFinite(millis) && millis >= 0 && millis <= Long.MAX_VALUE / 1e6, "Invalid TAP duration");
            String result = metadata.get("status").getAsString();
            if (result.equals("fail") || result.equals("abort")) status = Status.FAILED;
            if (status != Status.SKIPPED && metadata.has("engine")) {
                String engine = metadata.get("engine").getAsString();
                require(engine.matches("[a-zA-Z][a-zA-Z0-9_-]*"), "Invalid TAP engine name");
                engines.add(engine);
            }
        } else {
            // Without the metadata extension only a unique label can associate output safely.
            Integer owner = null;
            for (var entry : starts.entrySet()) {
                if (!label.equals(entry.getValue().label())) continue;
                if (owner != null) {
                    owner = null;
                    break;
                }
                owner = entry.getKey();
            }
            if (owner != null) start = starts.remove(owner);
        }
        results.add(new Result(number, redact.apply(suite), redact.apply(name.isBlank() ? "Test " + number : name),
                millis, status, start == null ? "" : redact.apply(start.output().toString()), redact.apply(details)));
    }

    private static void append(StringBuilder buffer, String value) {
        int remaining = MAX_DETAIL - buffer.length();
        if (remaining > 0) buffer.append(value, 0, Math.min(value.length(), remaining)).append('\n');
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new TapError(reason);
    }

    private static final class TapError extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        TapError(String message) {
            super(message);
        }
    }
}
