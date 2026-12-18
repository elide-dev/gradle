package dev.elide.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.initialization.Settings;

/** Registers the Elide Cloud remote cache type. The build selects it explicitly in buildCache. */
public final class ElideCloudCachePlugin implements Plugin<Settings> {
    @Override public void apply(Settings settings) {
        settings.getBuildCache().registerBuildCacheService(ElideCloudCache.class, ElideCloudCache.Factory.class);
        if (org.gradle.util.GradleVersion.current().compareTo(org.gradle.util.GradleVersion.version("7.5")) < 0) {
            settings.getGradle().settingsEvaluated(configured -> {
                if (configured.getBuildCache().getRemote() instanceof ElideCloudCache remote) {
                    remote.setEnabled(false);
                    org.gradle.api.logging.Logging.getLogger(ElideCloudCachePlugin.class).info(
                            "Elide Cloud remote caching requires Gradle 7.5 or newer for configuration cache replay.");
                }
            });
        }
    }
}
