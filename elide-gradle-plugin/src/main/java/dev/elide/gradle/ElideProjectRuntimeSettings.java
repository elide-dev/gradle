package dev.elide.gradle;

import org.gradle.api.file.RegularFile;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/** Clean project-level overrides for build-wide runtime conventions. */
public final class ElideProjectRuntimeSettings {
    private final Property<ElideRuntimeMode> mode;
    private final Property<String> version;
    private final RegularFileProperty executable;

    ElideProjectRuntimeSettings(
            Property<ElideRuntimeMode> mode,
            Property<String> version,
            RegularFileProperty executable) {
        this.mode = mode;
        this.version = version;
        this.executable = executable;
    }

    /** Current runtime selection policy. */
    public ElideRuntimeMode getMode() {
        return mode.get();
    }

    /** Overrides the build-wide selection policy for this project. */
    public void setMode(ElideRuntimeMode value) {
        mode.set(value);
    }

    /** Managed runtime version or minimum PATH version. */
    public String getVersion() {
        return version.get();
    }

    /** Overrides the runtime version inherited from settings. */
    public void setVersion(String value) {
        version.set(value);
    }

    /** The explicit binary, or null when automatic selection is used. */
    public RegularFile getExecutable() {
        return executable.getOrNull();
    }

    /** Selects a local executable without probing its version. */
    public void setExecutable(RegularFile value) {
        executable.set(value);
    }
}
