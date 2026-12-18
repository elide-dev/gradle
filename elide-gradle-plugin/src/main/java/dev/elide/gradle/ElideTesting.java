package dev.elide.gradle;

import org.gradle.api.Project;

final class ElideTesting {
    static void configure(Project project) {
        project.getTasks().withType(ElideTest.class).configureEach(task -> {
            task.setGroup("verification");
            task.setDescription("Runs an Elide test suite and reports individual TAP results.");
            task.getReportDirectory().convention(project.getLayout().getBuildDirectory()
                    .dir("reports/elide/" + task.getName()));
            task.getBinaryResultsDirectory().convention(project.getLayout().getBuildDirectory()
                    .dir("test-results/" + task.getName() + "/binary"));
        });
        project.getTasks().register("elideTest", ElideTest.class);
    }
}
