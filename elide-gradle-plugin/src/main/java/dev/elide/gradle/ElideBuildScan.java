package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.util.GradleVersion;

/** Adds fixed policy values and an optional upstream trace link to a scan controlled by the build owner. */
final class ElideBuildScan {
    private static final String DEVELOCITY = "com.gradle.develocity.agent.gradle.DevelocityConfiguration";
    private static final String ENTERPRISE = "com.gradle.enterprise.gradleplugin.GradleEnterpriseExtension";

    static void attach(Project project, ElideExtension extension, Provider<Boolean> compilerEnabled) {
        var extensions = project.getExtensions();
        for (var entry : extensions.getExtensionsSchema().getElements()) {
            var type = entry.getPublicType().getConcreteClass();
            if (!type.getName().equals(DEVELOCITY) && !type.getName().equals(ENTERPRISE)) continue;

            // These optional plugins can be loaded by sibling classloaders. Invoke their public
            // interface methods through the published extension type, without linking either SDK.
            try {
                var getBuildScan = type.getMethod("getBuildScan");
                var scan = getBuildScan.invoke(extensions.getByName(entry.getName()));
                var api = getBuildScan.getReturnType();
                var tag = api.getMethod("tag", String.class);
                var value = api.getMethod("value", String.class, String.class);
                String compiler = !compilerEnabled.get() ? "gradle"
                        : extension.getPersistentCompiler().get() ? "worker" : "one-shot";
                boolean nativeReports = GradleVersion.current().compareTo(GradleVersion.version("8.13")) >= 0;

                // Never read version strings, executable paths, project names or task arguments.
                tag.invoke(scan, "Elide");
                value.invoke(scan, "Elide runtime policy", extension.getRuntime().getMode().name());
                value.invoke(scan, "Elide compiler policy", compiler);
                value.invoke(scan, "Elide dependency policy", extension.getDependencyMode().get().name());
                value.invoke(scan, "Elide verification reports", nativeReports ? "gradle-and-portable" : "portable");
                var registration = project.getGradle().getSharedServices().getRegistrations().findByName("dev.elide.tracing");
                if (registration != null && registration.getParameters() instanceof ElideTraceService.Parameters tracing
                        && tracing.getScanLinkBase().isPresent()) {
                    String url = tracing.getScanLinkBase().get() + tracing.getTraceParent().get().substring(3, 35);
                    api.getMethod("link", String.class, String.class).invoke(scan, "Elide trace", url);
                }
                return;
            } catch (ReflectiveOperationException error) {
                throw new GradleException("Unable to add Elide build scan metadata. Check the scan plugin version "
                        + "or disable elide.buildScan.", error);
            }
        }
    }
}
