package dev.elide.gradle;

import org.gradle.api.file.ProjectLayout;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Zip;

/** Registers an optional archive and local preview of the rendered site. */
final class ElideSiteTasks {
    private ElideSiteTasks() {}

    static void register(ProjectLayout layout, TaskContainer tasks, TaskProvider<ElideStaticSite> site) {
        String suffix = site.getName().substring("elideSite".length());
        String fileName = suffix.isEmpty() ? "elide-site.zip" : "elide-site-" + suffix + ".zip";
        tasks.register(site.getName() + "Preview", ElideSitePreview.class, preview -> {
            preview.setGroup("Elide");
            preview.setDescription("Previews " + site.getName() + " on localhost until cancelled.");
            preview.getSiteDirectory().set(site.map(task -> task.getDestinationDirectory().get()));
            preview.getPrefix().set(site.flatMap(ElideStaticSite::getPrefix));
            preview.getPort().convention(8080);
        });
        tasks.register(site.getName() + "Zip", Zip.class, zip -> {
            zip.setGroup("distribution");
            zip.setDescription("Archives the rendered output of " + site.getName() + ".");
            zip.from(site);
            zip.getDestinationDirectory().set(layout.getBuildDirectory().dir("distributions"));
            zip.getArchiveFileName().set(fileName);
            zip.setIncludeEmptyDirs(false);
            zip.setReproducibleFileOrder(true);
            zip.setPreserveFileTimestamps(false);
            zip.setMetadataCharset("UTF-8");
        });
    }
}
