package dev.elide.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/** Provides explicit Cloud publication and retrieval tasks without changing any lifecycle tasks. */
public class ElideCloudPlugin implements Plugin<Project> {
    @Override public void apply(Project project) {
        var settings = project.getExtensions().create("elideCloud", ElideCloudSettings.class);
        settings.getExecutable().convention("elide-cloud");
        settings.getOrganization().convention(false);
        var tasks = project.getTasks();
        tasks.withType(ElideCloudArtifact.class).configureEach(task -> {
            boolean write = task instanceof ElideCloudUpload;
            var service = project.getGradle().getSharedServices().registerIfAbsent(
                    "dev.elide.cloud." + write + project.getPath(), ElideCloudService.class, spec -> {
                        var params = spec.getParameters();
                        params.getExecutable().set(settings.getExecutable());
                        params.getProject().set(settings.getProject());
                        params.getOrganization().set(settings.getOrganization());
                        params.getWritable().set(write);
                    });
            task.getClientService().set(service);
            task.usesService(service);
            task.getBuildId().convention(settings.getBuildId());
            task.getKind().convention("artifact");
            task.setGroup("elide cloud");
        });
        tasks.register("elideCloudUpload", ElideCloudUpload.class, task ->
                task.setDescription("Publish a selected artifact and verify its remote digest."));
        tasks.register("elideCloudDownload", ElideCloudDownload.class, task ->
                task.setDescription("Download and verify a Cloud artifact."));
        tasks.register("elideCloudMaven", ElideCloudMaven.class, task -> {
            task.setGroup("elide cloud");
            ElideTraceService.wire(project, task, task.getTraceService());
            task.setDescription("Nominate a staged Maven release and optionally promote it.");
        });
    }
}
