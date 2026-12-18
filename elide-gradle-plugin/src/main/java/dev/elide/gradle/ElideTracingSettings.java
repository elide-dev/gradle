package dev.elide.gradle;

import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;

/** Settings for opt-in export of selected Gradle task timings to an OTLP/HTTP collector. */
public interface ElideTracingSettings {
    /** Optional HTTPS trace viewer base ending in a slash, for scans with a sampled upstream parent. */
    Property<String> getScanLinkBase();

    /** Include bounded child spans for supported Elide commands. Off by default. */
    Property<Boolean> getOperationSpans();

    /** Use this Cloud CLI for authenticated telemetry instead of a direct collector URL. */
    Property<String> getCloudExecutable();
    /** Whether to export traces. Defaults to false. Offline builds never export. */
    Property<Boolean> getEnabled();

    /** Full collector URL. Required when enabled. Only loopback addresses may use plain HTTP. */
    Property<String> getEndpoint();

    /** Maximum number of task spans to retain per build, from 1 to 1024. Defaults to 256. */
    Property<Integer> getMaxTaskSpans();

    /** Time budget in milliseconds for the single export request, from 1 to 5000. Defaults to 1000. */
    Property<Integer> getTimeoutMillis();

    /** Probability of sampling a new trace, from zero to one. Defaults to one. */
    Property<Double> getSampleRate();

    /** Optional version 00 W3C traceparent. The parent's sampling decision takes precedence. */
    Property<String> getTraceParent();

    /** Task basenames to select. Custom names are redacted. The name publish also selects publication tasks. */
    SetProperty<String> getTaskNames();
}
