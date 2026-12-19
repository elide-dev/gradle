package dev.elide.gradle;

import org.gradle.StartParameter;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;

import javax.inject.Inject;

/** Offline policy evaluated for the current Gradle invocation, including configuration-cache replays. */
public interface ElideOfflineMode {
    // Gradle before 7.6 reuses the same configuration-cache entry with and without --offline.
    /** The start parameters supplied to this execution of Gradle. */
    @Inject StartParameter getStartParameter();

    /** Optionally request offline operation for this task even when Gradle is online. */
    @Internal Property<Boolean> getOffline();

    /** A task override may restrict network use, but cannot cancel Gradle's offline request. */
    @Input default boolean isOfflineMode() {
        return getStartParameter().isOffline() || getOffline().getOrElse(false);
    }
}
