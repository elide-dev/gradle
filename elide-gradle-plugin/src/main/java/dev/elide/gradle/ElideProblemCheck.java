package dev.elide.gradle;

import org.gradle.api.problems.*;
import org.gradle.util.GradleVersion;
import org.gradle.work.DisableCachingByDefault;
import javax.inject.Inject;
import java.util.Locale;

/** Gradle 8.13 and newer can show findings in their own problems report. */
@DisableCachingByDefault(because = "Replays verification findings.")
public abstract class ElideProblemCheck extends ElideCheck {
    @Inject protected abstract Problems getProblems();

    @Override void report(ElideFinding finding) {
        String rule = finding.tool() + "-" + finding.rule();
        String id = rule.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]+", "-");
        var identifier = GradleVersion.current().compareTo(GradleVersion.version("9.9.0")) >= 0
                ? getProblems().getGroups().getVerification().getCodeQuality().problemId("elide-" + id)
                : legacyId(id, rule);
        getProblems().getReporter().report(identifier, spec -> {
            spec.contextualLabel(finding.severity() + ": " + finding.message());
            spec.lineInFileLocation(getSourceRoot().file(finding.path()).get().getAsFile().getAbsolutePath(),
                    finding.line(), finding.column());
            if (!finding.help().isBlank()) spec.solution(finding.help());
        });
    }

    @SuppressWarnings("deprecation") // Public API before Gradle 9.9 introduced predefined groups.
    private static ProblemId legacyId(String id, String displayName) {
        return ProblemId.create(id, displayName, ProblemGroup.create("elide", "Elide"));
    }
}
