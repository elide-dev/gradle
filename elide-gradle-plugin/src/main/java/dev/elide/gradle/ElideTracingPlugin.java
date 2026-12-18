package dev.elide.gradle;

import org.gradle.api.InvalidUserDataException;
import org.gradle.api.Plugin;
import org.gradle.api.initialization.Settings;
import org.gradle.api.logging.Logging;
import org.gradle.build.event.BuildEventsListenerRegistry;
import org.gradle.util.GradleVersion;

import javax.inject.Inject;
import java.net.URI;
import java.util.Set;

/** Opt-in settings plugin for one build's OTLP/HTTP trace export. */
public abstract class ElideTracingPlugin implements Plugin<Settings> {
    static final Set<String> TASKS = Set.of(
            "prepareElideRuntime", "elideInstall", "elideBuild", "elideTest", "elideCheck", "elideAnalyze",
            "elideCheckFormat", "elideFormat", "elideJavaFormat", "elideKtfmt", "elidePythonFormat",
            "elideWebFormat", "elideJavadoc", "elideBundle", "elideSite", "elideCompareDependencies",
            "elideCheckReport", "elideExportDependencies", "elideAnalyzeMainJvm", "elideAnalyzeTestJvm",
            "elidePython", "elideUvCompile", "elideUvCheck", "elideUvSync", "elideUvInstall",
            "elideProjectExport", "elideProjectLock", "elideProjectSbom",
            "elideAggregateReports", "elideAggregateTestReport", "compileJava", "compileTestJava",
            "elideCloudUpload", "elideCloudDownload", "elideCloudMaven", "elideReportIndex", "elideJvmJar", "elideDoctor",
            "test", "check", "build", "jar", "javadoc", "publish");

    /** Supplies Gradle's public task completion listener registry. */
    @Inject
    protected abstract BuildEventsListenerRegistry getEvents();

    @Override
    public void apply(Settings settings) {
        var options = settings.getExtensions().create("elideTracing", ElideTracingSettings.class);
        options.getOperationSpans().convention(false);
        options.getEnabled().convention(false);
        options.getMaxTaskSpans().convention(256);
        options.getTimeoutMillis().convention(1000);
        options.getSampleRate().convention(1.0);
        // Set explicitly so adding a name retains the default selection, including on Gradle 7.
        options.getTaskNames().set(TASKS);
        var gradle = settings.getGradle();
        if (gradle.getStartParameter().isOffline()) return;

        gradle.settingsEvaluated(ignored -> {
            if (!options.getEnabled().get()) return;
            // Earlier releases reuse online configuration for --offline and cannot reliably signal that here.
            if (GradleVersion.current().compareTo(GradleVersion.version("7.6")) < 0) {
                Logging.getLogger(ElideTracingPlugin.class).info(
                        "Elide tracing requires Gradle 7.6 or later to respect --offline on configuration cache hits.");
                return;
            }
            options.getEndpoint().finalizeValue();
            options.getTraceParent().finalizeValue();
            options.getSampleRate().finalizeValue();
            options.getTimeoutMillis().finalizeValue();
            options.getMaxTaskSpans().finalizeValue();
            options.getTaskNames().finalizeValue();
            validate(options);
            var listener = gradle.getSharedServices().registerIfAbsent(
                    "dev.elide.tracing", ElideTraceService.class, spec -> {
                        var params = spec.getParameters();
                        params.getEnabled().set(true);
                        params.getScanLinkBase().set(options.getScanLinkBase());
                        params.getOperationSpans().set(options.getOperationSpans().get());
                        params.getEndpoint().set(options.getEndpoint());
                        params.getCloudExecutable().set(options.getCloudExecutable());
                        params.getMaxTaskSpans().set(options.getMaxTaskSpans());
                        params.getTimeoutMillis().set(options.getTimeoutMillis());
                        params.getTraceParent().set(options.getTraceParent());
                        params.getSampleRate().set(options.getSampleRate());
                        params.getTaskNames().set(options.getTaskNames());
                    });
            getEvents().onTaskCompletion(listener);
            if (options.getOperationSpans().get() && options.getTaskNames().get().contains("cloudCache")
                    && settings.getBuildCache().getRemote() instanceof ElideCloudCache remote)
                remote.trace = listener;
        });
    }

    private static void validate(ElideTracingSettings options) {
        if (options.getCloudExecutable().isPresent()) {
            if (options.getEndpoint().isPresent() || options.getCloudExecutable().get().isBlank())
                throw new InvalidUserDataException("Choose either a Cloud executable or a collector endpoint.");
        } else if (!validEndpoint(options.getEndpoint().getOrElse(""))) {
            throw new InvalidUserDataException("elideTracing.endpoint requires an HTTPS or loopback HTTP URL "
                    + "without credentials, query parameters or fragments.");
        }
        int limit = options.getMaxTaskSpans().get();
        int timeout = options.getTimeoutMillis().get();
        double rate = options.getSampleRate().get();
        if (limit < 1 || limit > 1024 || timeout < 1 || timeout > 5000 || !(rate >= 0 && rate <= 1)) {
            throw new InvalidUserDataException("elideTracing requires maxTaskSpans in 1..1024, "
                    + "timeoutMillis in 1..5000 and sampleRate in 0..1.");
        }
        var parent = options.getTraceParent().getOrNull();
        if (parent != null && !parent.matches("00-(?!0{32})[a-f0-9]{32}-(?!0{16})[a-f0-9]{16}-0[01]")) {
            throw new InvalidUserDataException("elideTracing.traceParent requires a valid W3C version 00 traceparent.");
        }
        if (options.getScanLinkBase().isPresent()) {
            String base = options.getScanLinkBase().get();
            if (!validEndpoint(base) || !base.startsWith("https://") || !base.endsWith("/")
                    || parent == null || !parent.endsWith("-01"))
                throw new InvalidUserDataException("scanLinkBase requires an HTTPS viewer base ending in / "
                        + "and a sampled traceParent.");
        }
    }

    private static boolean validEndpoint(String endpoint) {
        try {
            var uri = URI.create(endpoint);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                    || uri.getFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535) return false;
            return "https".equalsIgnoreCase(uri.getScheme()) || ("http".equalsIgnoreCase(uri.getScheme())
                    && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost()));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }
}
