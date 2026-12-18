package dev.elide.gradle;

import com.google.gson.Gson;
import org.gradle.api.logging.Logging;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.tooling.events.FinishEvent;
import org.gradle.tooling.events.OperationCompletionListener;
import org.gradle.tooling.events.task.TaskFailureResult;
import org.gradle.tooling.events.task.TaskFinishEvent;
import org.gradle.tooling.events.task.TaskOperationResult;
import org.gradle.tooling.events.task.TaskSkippedResult;
import org.gradle.tooling.events.task.TaskSuccessResult;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/** A build-scoped listener that buffers bounded, redacted task timings and exports once on close. */
public abstract class ElideTraceService implements BuildService<ElideTraceService.Parameters>,
        OperationCompletionListener, AutoCloseable {
    /** Gradle-managed configuration, independent of any project or task instance. */
    public interface Parameters extends BuildServiceParameters, ElideTracingSettings {}

    private record Timing(String name, long start, long end, String outcome) {}

    private final List<Timing> timings = new ArrayList<>();
    private final String parent = getParameters().getTraceParent().getOrNull();
    private final boolean sampled = parent == null
            ? ThreadLocalRandom.current().nextDouble() < getParameters().getSampleRate().get()
            : parent.endsWith("-01");
    private final Set<String> selection = getParameters().getTaskNames().get();
    private final int limit = getParameters().getMaxTaskSpans().get();
    private long first = Long.MAX_VALUE;
    private long last;
    private long dropped;
    private boolean failed;

    @Override
    public synchronized void onFinish(FinishEvent event) {
        if (!sampled || !(event instanceof TaskFinishEvent task)) return;
        String path = task.getDescriptor().getTaskPath();
        String name = path.substring(path.lastIndexOf(':') + 1);
        if (name.startsWith("publish") && selection.contains("publish")) name = "publish";
        if (!selection.contains(name)) return;
        var result = task.getResult();
        first = Math.min(first, result.getStartTime());
        last = Math.max(last, result.getEndTime());
        failed |= result instanceof TaskFailureResult;
        if (timings.size() >= limit) {
            dropped++;
            return;
        }
        String label = ElideTracingPlugin.TASKS.contains(name) ? name : "custom";
        timings.add(new Timing(label, result.getStartTime(), result.getEndTime(), outcome(result)));
    }

    private static String outcome(TaskOperationResult result) {
        if (result instanceof TaskFailureResult) return "failed";
        if (result instanceof TaskSkippedResult) return "skipped";
        if (result instanceof TaskSuccessResult success) {
            if (success.isFromCache()) return "from-cache";
            if (success.isUpToDate()) return "up-to-date";
        }
        return "executed";
    }

    @Override
    public synchronized void close() {
        if (timings.isEmpty()) return;
        try {
            int timeout = getParameters().getTimeoutMillis().get();
            if (getParameters().getCloudExecutable().isPresent()) {
                new ElideCloudClient(getParameters().getCloudExecutable().get(), "", false, false, timeout).trace(payload());
                return;
            }
            var budget = Duration.ofMillis(timeout);
            var request = HttpRequest.newBuilder(URI.create(getParameters().getEndpoint().get()))
                    .timeout(budget).header("Content-Type", "application/json")
                    .header("User-Agent", "dev.elide.tracing")
                    .POST(HttpRequest.BodyPublishers.ofString(payload())).build();
            var client = HttpClient.newBuilder().connectTimeout(budget).proxy(HttpClient.Builder.NO_PROXY)
                    .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
            var pending = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
            try {
                if (pending.get(timeout, TimeUnit.MILLISECONDS).statusCode() == 200) return;
            } finally {
                pending.cancel(true);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception ignored) {
            // Neither the endpoint nor collector diagnostics are safe to print.
        }
        Logging.getLogger(ElideTraceService.class).info("Elide tracing could not export task spans.");
    }

    private String payload() {
        String traceId = parent == null ? id(16) : parent.substring(3, 35);
        String root = id(8);
        var spans = new ArrayList<Map<String, Object>>();
        spans.add(span(traceId, root, parent == null ? null : parent.substring(36, 52), "gradle.tasks",
                first, last, failed, attribute("gradle.tasks.dropped", "intValue", Long.toString(dropped))));
        for (var timing : timings) {
            spans.add(span(traceId, id(8), root, "gradle.task." + timing.name(), timing.start(), timing.end(),
                    "failed".equals(timing.outcome()), attribute("gradle.task.outcome", "stringValue", timing.outcome())));
        }
        var resource = Map.of("attributes", List.of(attribute("service.name", "stringValue", "elide-gradle")));
        var scope = Map.of("scope", Map.of("name", "dev.elide.tracing"), "spans", spans);
        return new Gson().toJson(Map.of("resourceSpans", List.of(
                Map.of("resource", resource, "scopeSpans", List.of(scope)))));
    }

    private static Map<String, Object> attribute(String key, String type, String value) {
        return Map.of("key", key, "value", Map.of(type, value));
    }

    private static Map<String, Object> span(String trace, String id, String parent, String name, long start,
                                             long end, boolean failed, Map<String, Object> attribute) {
        var span = new LinkedHashMap<String, Object>();
        span.put("traceId", trace);
        span.put("spanId", id);
        if (parent != null) span.put("parentSpanId", parent);
        span.put("name", name);
        span.put("kind", 1);
        span.put("flags", 1);
        span.put("startTimeUnixNano", Long.toString(TimeUnit.MILLISECONDS.toNanos(start)));
        span.put("endTimeUnixNano", Long.toString(TimeUnit.MILLISECONDS.toNanos(end)));
        span.put("attributes", List.of(attribute));
        if (failed) span.put("status", Map.of("code", 2));
        return span;
    }

    private static final SecureRandom IDS = new SecureRandom();

    private static String id(int bytes) {
        byte[] value = new byte[bytes];
        // OTLP reserves all-zero IDs for invalid contexts.
        while (true) {
            IDS.nextBytes(value);
            for (byte part : value) if (part != 0) return HexFormat.of().formatHex(value);
        }
    }
}
