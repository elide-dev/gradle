package dev.elide.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.*;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.*;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.util.Set;
import java.util.stream.Collectors;

/** Replays restored findings and applies the current verification policy on every invocation. */
@DisableCachingByDefault(because = "Verification must run even when the analysis was restored.")
public abstract class ElideCheck extends DefaultTask {
    /** Findings produced by the analysis task. */
    @InputFile @PathSensitive(PathSensitivity.NONE) public abstract RegularFileProperty getFindings();
    /** Optional previously reviewed findings in Elide JSON format. */
    @InputFile @Optional @PathSensitive(PathSensitivity.NONE) public abstract RegularFileProperty getBaseline();
    /** Fail on error, warning, or never. Tool failures always fail. */
    @Input public abstract Property<String> getFailOn();
    /** Source root for resolving diagnostic locations. */
    @Internal public abstract DirectoryProperty getSourceRoot();

    @TaskAction public void verify() throws IOException {
        var threshold = getFailOn().get();
        if (!Set.of("warning", "error", "never").contains(threshold))
            throw new GradleException("failOn must be warning, error or never");
        Set<String> accepted = getBaseline().isPresent()
                ? ElideFinding.read(getBaseline().get().getAsFile().toPath()).stream().map(ElideFinding::identity)
                        .collect(Collectors.toSet()) : Set.of();
        int failures = 0;
        for (var finding : ElideFinding.read(getFindings().get().getAsFile().toPath())) {
            if (accepted.contains(finding.identity())) continue;
            getLogger().lifecycle("{}", finding.identity());
            report(finding);
            if (!threshold.equals("never") && (finding.severity().equals("error")
                    || threshold.equals("warning") && finding.severity().equals("warning"))) failures++;
        }
        if (failures > 0) throw new GradleException("Elide check failed with " + failures + " findings.");
    }

    void report(ElideFinding finding) {}
}
