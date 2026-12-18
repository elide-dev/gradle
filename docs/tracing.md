# Trace selected Gradle tasks

The development checkout provides `dev.elide.tracing` as a standalone settings plugin. It needs no Elide
installation, project plugin, or build scan. Export is **off by default**. Try it with a local OpenTelemetry
collector that accepts [OTLP/HTTP JSON](https://opentelemetry.io/docs/specs/otlp/#json-protobuf-encoding).
To send authenticated traces through the Cloud CLI, configure [Cloud tracing](cloud.md#configure-the-remote-build-cache).
Export requires **Gradle 7.6 or newer**. Older versions can reuse online configuration during an offline
build. The plugin skips export there and explains why at `--info`.

Add this to `settings.gradle.kts`, merging the plugin management block with any existing one.

```kotlin
pluginManagement {
    includeBuild("/absolute/path/to/gradle")
}

plugins {
    id("dev.elide.tracing")
}

elideTracing {
    enabled.set(providers.gradleProperty("traceBuild").map { it == "true" }.orElse(false))
    endpoint.set("http://127.0.0.1:4318/v1/traces")
    taskNames.set(setOf("compileJava", "elideTest", "publish"))
}
```

Run `./gradlew check -PtraceBuild=true --configuration-cache --build-cache` twice with a matching task.
A configuration cache hit starts a fresh trace. To see a cache restore, repeat a cacheable compilation
after cleaning the build directory. Gradle reports a restored compilation as `from-cache`.
With a compiled plugin on Gradle 7.x, use `configure<dev.elide.gradle.ElideTracingSettings> { ... }`
in place of the `elideTracing { ... }` accessor.

## What leaves the build

The [task completion listener](https://docs.gradle.org/current/javadoc/org/gradle/build/event/BuildEventsListenerRegistry.html)
records one span per matching completed task across all projects in this build. The enclosing `gradle.tasks`
span covers the earliest start to latest finish of those tasks, including overlapping work. The trace excludes
configuration time, unrelated tasks and included builds with their own settings. It cannot measure individual
Elide subprocesses, remote cache requests, or publishing requests. Those durations are part of the containing
task. A failure marks the affected task and its enclosing span. A cancelled build can report only events
delivered before Gradle closes the service. An abrupt termination can lose the entire trace.

| Exported field | Content |
| --- | --- |
| Resource and scope | `service.name` is `elide-gradle`. Scope is `dev.elide.tracing`. |
| Span identifiers and timing | Trace, span and parent IDs, sampled flag, start and finish in nanoseconds with millisecond precision |
| Task span name | `gradle.task.` followed by a [built-in name](../elide-gradle-plugin/src/main/java/dev/elide/gradle/ElideTracingPlugin.java), `publish`, or `custom` |
| `gradle.task.outcome` | `executed`, `failed`, `from-cache`, `up-to-date`, or `skipped` |
| `gradle.tasks.dropped` | Number of selected completions beyond the retention limit, on the enclosing span |

The default selection covers common Elide tools, Java compilation, testing, packaging, verification and
publishing. Selection uses case-sensitive task names without project paths. Selecting `publish` groups
all names starting with `publish`. Replace the selection with `taskNames.set(...)` or extend it with
`taskNames.add("elideBuildDocs")`. Names outside the built-in list always appear as `custom`.

The payload omits project names, task paths, command lines, file paths, environment variables, failure messages,
diagnostics, host identifiers and repository URLs. Activity, timings and task categories can still reveal build
patterns. Choose a trusted collector. The direct HTTP transport reads no ambient tracing or authentication variables and adds
no scan links or process environment variables.

With `cloudExecutable` selected, the CLI uses its Cloud access token and service routing. The CLI
limits telemetry requests to 112 KiB. Lower `maxTaskSpans` if an export exceeds this size. The timeout
includes CLI startup. Delivery is best effort.

## Limits and transport

| Setting | Default | Behavior |
| --- | --- | --- |
| `enabled` | `false` | Disabled and `--offline` builds register no listener. |
| `endpoint` | Unset | Required when enabled online. Supply the complete traces URL. |
| `sampleRate` | `1.0` | Probability from zero through one for a new trace, sampled once per build. |
| `traceParent` | Unset | Optional W3C version 00 parent with lowercase hex IDs and flags `00` or `01`. The parent's sampling choice wins. |
| `maxTaskSpans` | `256` | Retain the first 1–1024 selected task completions plus the enclosing span. |
| `timeoutMillis` | `1000` | Wait up to 1–5000 ms for the single HTTP request, including response consumption. |

For an upstream parent, explicitly set `traceParent` from a trusted per-invocation Gradle property.
Gradle treats that value as configuration input, so changing it can invalidate the configuration cache.
Avoid hardcoding a parent shared by unrelated runs. No context is forwarded to spawned commands.

Use HTTPS, or HTTP on `127.0.0.1`, `[::1]` or `localhost`. Endpoint credentials, query parameters and fragments
are rejected. Keep secrets out of the path too. For authenticated upstream delivery, configure a local collector
to forward traces. The plugin sends JSON directly over HTTP/1.1 with no proxy, redirects, retries, custom
authentication headers, gRPC or on-disk queue.

The build service sends at most one batch on close. Unsampled builds and builds without selected tasks send
nothing. Invalid settings fail configuration. A timeout, rejected request or unavailable collector leaves the
build outcome intact and emits a generic message at `--info`. A successful HTTP response ends delivery.
The plugin does not inspect per-span rejection details.
