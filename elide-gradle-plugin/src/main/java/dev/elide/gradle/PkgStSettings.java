package dev.elide.gradle;

/** Options for routing this build's public repositories through pkg.st. */
public class PkgStSettings {
    private boolean strict;

    /** Returns whether the build rejects project-level dependency repositories. Defaults to false. */
    public boolean getStrict() {
        return strict;
    }

    /** Enables Gradle's FAIL_ON_PROJECT_REPOS mode when true. Otherwise Gradle's existing policy applies. */
    public void setStrict(boolean strict) {
        this.strict = strict;
    }
}
