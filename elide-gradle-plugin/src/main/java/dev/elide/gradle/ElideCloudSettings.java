package dev.elide.gradle;

import org.gradle.api.provider.Property;

/** Non-secret options for the build's Cloud artifact tasks. */
public interface ElideCloudSettings {
    /** Cloud CLI executable, defaults to elide-cloud. */
    Property<String> getExecutable();
    /** Project for automatic lease acquisition. Omit to supply a build lease externally. */
    Property<String> getProject();
    /** Explicit organization sharing, defaults to user-private. */
    Property<Boolean> getOrganization();
    /** Immutable artifact build identifier. */
    Property<String> getBuildId();
}
