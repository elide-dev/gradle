package dev.elide.gradle;

import org.gradle.api.tasks.testing.TestEventReporterFactory;
import org.gradle.api.tasks.testing.TestOutputEvent;

import javax.inject.Inject;
import java.time.Instant;

/** Loaded only on Gradle versions with the public three-argument reporter factory. */
abstract class ElideTestEvents {
    @Inject public ElideTestEvents() {}

    @Inject protected abstract TestEventReporterFactory getFactory();

    void publish(ElideTest task, ElideTap tap, Instant started) {
        var end = Instant.now();
        try (var root = getFactory().createTestEventReporter(task.getPath(), task.getBinaryResultsDirectory().get(),
                task.getReportDirectory().dir("html").get())) {
            root.started(started);
            if (!tap.output().isEmpty()) root.output(end, TestOutputEvent.Destination.StdOut, tap.output());
            for (var suite : tap.suites().entrySet()) {
                try (var group = root.reportTestGroup(suite.getKey())) {
                    group.started(started);
                    boolean failed = false;
                    for (var point : suite.getValue()) {
                        try (var test = group.reportTest(point.name() + " #" + point.number(), point.name())) {
                            test.started(end.minusNanos(Math.round(point.millis() * 1_000_000)));
                            if (!point.output().isEmpty()) test.output(end, TestOutputEvent.Destination.StdOut, point.output());
                            switch (point.status()) {
                                case SKIPPED -> test.skipped(end);
                                case PASS -> test.succeeded(end);
                                case FAILED -> {
                                    failed = true;
                                    test.failed(end, point.name(), point.detail());
                                }
                            }
                        }
                    }
                    if (failed) group.failed(end);
                    else group.succeeded(end);
                }
            }
            if (tap.failures() > 0) root.failed(end);
            else root.succeeded(end);
        }
    }
}
