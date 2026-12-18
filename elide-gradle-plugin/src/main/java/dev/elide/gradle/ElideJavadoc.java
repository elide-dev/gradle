package dev.elide.gradle;

import java.time.Duration;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.javadoc.Javadoc;

final class ElideJavadoc {
    static void configure(Project project) {
        project.getPluginManager().withPlugin("java", ignored -> {
            var java = project.getExtensions().getByType(JavaPluginExtension.class);
            var main = java.getSourceSets().named(SourceSet.MAIN_SOURCE_SET_NAME);
            var compile = project.getTasks().named("compileJava", JavaCompile.class);
            var documentation = project.getTasks().register("elideJavadoc", ElideJavadocTask.class, task -> {
                task.setGroup("documentation");
                task.setDescription("Generates main Java API documentation with Elide's javadoc command.");
                task.getWorkingDirectory().set(project.getLayout().getBuildDirectory().dir("tmp/elideJavadoc"));
                task.getTimeout().convention(Duration.ofMinutes(10));
                task.getSources().from(main.map(SourceSet::getAllJava));
                task.getClasspath().from(main.map(SourceSet::getCompileClasspath));
                task.getAdditionalInputs().from(main.map(sourceSet ->
                        sourceSet.getJava().getSourceDirectories().getAsFileTree().matching(
                                tree -> tree.include("**/snippet-files/**", "**/doc-files/**", "**/package.html"))));
                // Snapshot settings, without introducing a compileJava -> documentation dependency.
                task.getRelease().convention(project.provider(() -> {
                    var release = compile.get().getOptions().getRelease().getOrNull();
                    return release != null ? release : Integer.valueOf(java.getSourceCompatibility().getMajorVersion());
                }));
                task.getDestinationDirectory().convention(project.getLayout().getBuildDirectory().dir("docs/elideJavadoc"));
            });

            // Reuse the companion plugin's original (uninstrumented) jar. Neither docs task runs the other.
            project.getPluginManager().withPlugin("dev.elide.doclet", companion -> {
                var javadoc = project.getTasks().named("javadoc", Javadoc.class);
                documentation.configure(task -> {
                    task.getDoclet().convention(ElideJavadocTask.ELIDE_DOCLET);
                    task.getDocletPath().from(project.provider(() -> javadoc.get().getOptions().getDocletpath()));
                    task.getTheme().convention(project.getProviders().gradleProperty("elideDoclet.theme").orElse("elide"));
                });
            });
        });
    }
}
