package dev.elide.gradle;

import org.gradle.api.Project;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.util.GradleVersion;
import java.util.List;

final class ElideTools {
    static void configure(Project project, ElideRuntimeResolution runtime) {
        var layout = project.getLayout();
        var root = layout.getProjectDirectory();
        var build = layout.getBuildDirectory();
        var tasks = project.getTasks();
        tasks.withType(ElideCommand.class).configureEach(task -> {
            ElideTraceService.wire(project, task, task.getTraceService());
            task.getElideExecutable().convention(runtime.executable());
            task.getWorkingDirectory().convention(root);
            if (!(task instanceof ElideSitePreview)
                    && !task.getName().equals("elideServe") && !task.getName().equals("elideDev"))
                task.getTimeout().convention(java.time.Duration.ofMinutes(30));
            ElideTaskInputs.runtime(task, runtime);
            task.dependsOn(runtime.preparationTask());
        });
        tasks.withType(ElideReportingCommand.class).configureEach(task -> {
            var nativeReports = task.getReports();
            nativeReports.getOutputDirectory().convention(build.dir("reports/elide/embedded/" + task.getName()));
            task.getEmbeddedReportDirectory().set(nativeReports.getOutputDirectory().map(
                    directory -> nativeReports.producesFiles() ? directory : null));
            task.getEmbeddedReportDirectory().disallowChanges();
        });
        tasks.register("elideReportIndex", ElideReportIndex.class, task -> {
            task.setGroup("verification");
            task.setDescription("Collects explicitly selected native report trees into an offline index.");
            task.getDestinationDirectory().convention(build.dir("reports/elide/index"));
        });
        var extension = project.getExtensions().getByType(ElideExtension.class);
        var manifest = extension.getManifest();
        var projectDirectory = layout.dir(manifest.getAsFile().map(ElideTools::manifestDirectory));
        tasks.withType(ElideBuild.class).configureEach(task -> {
            task.setGroup("build");
            task.getWorkingDirectory().convention(projectDirectory);
            task.mustRunAfter("elideInstall");
            task.getProgressFile().convention(build.file("reports/elide/" + task.getName() + "/events.jsonl"));
        });
        extension.registerMainProject(projectDirectory);
        tasks.withType(ElideTool.class).configureEach(task -> {
            task.setGroup("Elide");
        });
        extension.targets.registerDefaults();
        tool(project, "elideUvList", "uv", "list");
        tool(project, "elideUvShow", "uv", "show");
        tool(project, "elideUvInstall", "uv", "install");
        tool(project, "elideUvTool", "uv", "tool");
        tool(project, "elideUvFreeze", "uv", "freeze").configure(task ->
                task.getOutputFile().convention(build.file("reports/elide/python/freeze.txt")));
        tool(project, "elideRun", "run");
        for (String op : List.of("serve", "dev")) {
            tool(project, "elide" + Character.toUpperCase(op.charAt(0)) + op.substring(1), op);
        }
        tasks.register("elideDoctor", ElideDoctor.class, task -> {
            task.setDescription("Explains runtime, compiler and dependency policies and shows runtime information.");
            task.getCommand().convention(List.of("info"));
            task.getRuntimeSource().set(runtime.source());
            task.getCompilerPolicy().set(ElideGradlePlugin.enableJavaCompiler(project, extension)
                    .zip(extension.getPersistentCompiler(), (enabled, worker) ->
                            !enabled ? "gradle" : worker ? "worker" : "one-shot"));
            task.getDependencyPolicy().set(extension.getDependencyMode());
            task.getReportsRoot().set(build.dir("reports/elide"));
        });
        tool(project, "elideFix", "check", "--fix", "src");
        tool(project, "elideFixUnsafe", "check", "--fix", "--fix-unsafe", "src");

        tasks.withType(ElideAnalysis.class).configureEach(task -> {
            task.setGroup("verification");
            task.getReportFile().convention(build.file("reports/elide/" + task.getName() + "/findings.json"));
            task.getConfigurationFiles().from(project.fileTree(root, files -> files.include(
                    "*.pkl", "*.toml", "*.json", "*.jsonc", "*.lock", ".gitignore", ".editorconfig",
                    ".ox*", ".ruff*", ".dev/*lock*.bin")));
        });
        var analysis = tasks.register("elideAnalyze", ElideAnalysis.class, task -> {
            task.setDescription("Collects Elide check findings without applying a severity threshold.");
            task.getSources().from(root.dir("src"));
        });
        var reports = tasks.register("elideCheckReport", ElideCheckReport.class, task -> {
            task.setGroup("verification");
            task.setDescription("Renders Elide check findings to HTML, Markdown and SARIF.");
            task.getFindings().set(analysis.flatMap(ElideAnalysis::getReportFile));
            task.getDestinationDirectory().convention(build.dir("reports/elide/check"));
        });
        var checkType = GradleVersion.current().compareTo(GradleVersion.version("8.13")) >= 0
                ? ElideProblemCheck.class : ElideCheck.class;
        tasks.withType(ElideCheck.class).configureEach(task -> {
            task.setGroup("verification");
            task.getSourceRoot().convention(root);
            task.getFailOn().convention("error");
        });
        tasks.register("elideCheck", checkType, task -> {
            task.setDescription("Verifies Elide findings after writing reports.");
            task.dependsOn(reports);
            task.getFindings().set(analysis.flatMap(ElideAnalysis::getReportFile));
        });
        project.getPluginManager().withPlugin("java", ignored ->
                project.getExtensions().getByType(SourceSetContainer.class).configureEach(source -> {
                    String name = source.getName();
                    String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
                    var compile = tasks.named(source.getCompileJavaTaskName(), JavaCompile.class);
                    var jvm = tasks.register("elideAnalyze" + suffix + "Jvm", ElideAnalysis.class, task -> {
                        task.getSources().from(source.getAllJava());
                        task.getJvm().set(true);
                        task.getClasspath().from(source.getCompileClasspath());
                        task.getRelease().convention(compile.get().getOptions().getRelease());
                    });
                    tasks.register("elideCheck" + suffix + "Jvm", checkType, task -> {
                        task.setDescription("Checks the " + name + " JVM sources with Gradle's compile classpath.");
                        task.getFindings().set(jvm.flatMap(ElideAnalysis::getReportFile));
                    });
                }));
    }

    static java.io.File manifestDirectory(java.io.File manifest) {
        if (!"elide.pkl".equals(manifest.getName())) {
            throw new org.gradle.api.GradleException("Set elide.manifest to an elide.pkl file. "
                    + "Use a separate project directory for each manifest.");
        }
        return manifest.getParentFile();
    }

    private static org.gradle.api.tasks.TaskProvider<ElideTool> tool(Project project, String name, String... command) {
        return project.getTasks().register(name, ElideTool.class, task -> {
            task.setDescription("Runs elide " + String.join(" ", command) + ".");
            task.getCommand().convention(List.of(command));
        });
    }
}
