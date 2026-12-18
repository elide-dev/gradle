package dev.elide.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.*;
import org.gradle.work.DisableCachingByDefault;
import java.util.Map;

/** One immutable object identified by build, kind and filename. */
@DisableCachingByDefault(because = "Cloud operations depend on the current account and permissions.")
public abstract class ElideCloudArtifact extends DefaultTask implements ElideOfflineMode {
    /** Scoped CLI client. */
    @Internal public abstract Property<ElideCloudService> getClientService();
    /** Cloud build identifier. */
    @Input public abstract Property<String> getBuildId();
    /** Object kind, such as artifact or report. */
    @Input public abstract Property<String> getKind();
    /** Flat remote filename. */
    @Input public abstract Property<String> getFilename();

    Map<String, String> address() {
        if (!getBuildId().get().matches("[A-Za-z0-9_-]{1,128}")
                || !getKind().get().matches("[a-z][a-z0-9_-]{0,63}")
                || !getFilename().get().matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}"))
            throw new GradleException("Invalid Cloud build identifier, kind or filename.");
        return Map.of("build", getBuildId().get(), "kind", getKind().get(), "filename", getFilename().get());
    }
    ElideCloudClient online() {
        if (isOfflineMode()) throw new GradleException("Cloud transfers are unavailable offline.");
        return getClientService().get().client();
    }
}
