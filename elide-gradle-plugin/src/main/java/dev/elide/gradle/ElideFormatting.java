package dev.elide.gradle;

import org.gradle.api.Project;
import org.gradle.api.file.ConfigurableFileTree;
import org.gradle.api.tasks.TaskProvider;

import java.util.List;

final class ElideFormatting {
    static void configure(Project project, ElideRuntimeResolution runtime) {
        var java = sources(project, "**/*.java");
        var kotlin = sources(project, "**/*.kt", "**/*.kts");
        var web = sources(project, "**/*.js", "**/*.ts", "**/*.jsx", "**/*.tsx", "**/*.mjs", "**/*.cjs",
                "**/*.mts", "**/*.cts");
        var python = sources(project, "**/*.py", "**/*.pyi");
        var formatters = List.of(
                stage(project, runtime, "elideJavaFormat", "javaformat", "java", java),
                stage(project, runtime, "elideKtfmt", "ktfmt", "kotlin", kotlin),
                stage(project, runtime, "elideWebFormat", "format", "web", web),
                stage(project, runtime, "elidePythonFormat", "format", "python", python));
        for (String name : List.of("elideCheckFormat", "elideFormat")) {
            project.getTasks().register(name, ElideFormatSourcesTask.class, task -> {
                task.setGroup("formatting");
                task.setDescription(name.equals("elideFormat")
                        ? "Applies Elide formatting to project sources."
                        : "Checks project formatting without modifying sources.");
                task.getApplyChanges().set(name.equals("elideFormat"));
                task.getSourceRoot().set(project.getLayout().getProjectDirectory());
                for (var stage : formatters) {
                    task.getSources().from(stage.map(ElideFormatTask::getSources));
                    task.getFormattedDirectories().from(stage.flatMap(ElideFormatTask::getDestinationDirectory));
                }
            });
        }
    }

    private static ConfigurableFileTree sources(Project project, String... patterns) {
        var tree = project.fileTree("src");
        tree.include(patterns).exclude("**/node_modules/**", "**/.venv/**",
                "**/generated/**", "**/.dev/**", "**/build/**");
        return tree;
    }

    private static TaskProvider<ElideFormatTask> stage(Project project, ElideRuntimeResolution runtime,
            String name, String tool, String language, ConfigurableFileTree sources) {
        return project.getTasks().register(name, ElideFormatTask.class, task -> {
            task.setGroup("formatting");
            task.setDescription("Formats " + language + " source copies with Elide " + tool + ".");
            task.getTool().set(tool);
            task.getSources().from(sources);
            if (tool.equals("format")) {
                task.getConfigurationFiles().from(project.fileTree(".", files -> files.include(
                        ".editorconfig", ".oxfmtrc*", "pyproject.toml", "ruff.toml", ".ruff.toml",
                        "src/**/.editorconfig", "src/**/.oxfmtrc*", "src/**/pyproject.toml", "src/**/ruff.toml",
                        "src/**/.ruff.toml").exclude("**/.venv/**", "**/node_modules/**")));
                // Optional pytools and ambient formatter configuration can change outside the executable.
                task.getOutputs().doNotCacheIf("The formatter can discover optional components", ignored -> true);
                task.getOutputs().upToDateWhen(ignored -> false);
            }
            task.getSourceRoot().set(project.getLayout().getProjectDirectory());
            task.getDestinationDirectory().set(project.getLayout().getBuildDirectory()
                    .dir("elide/formatted/" + language));
            task.getElideExecutable().set(runtime.executable());
            ElideTaskInputs.runtime(task, runtime);
            task.dependsOn(runtime.preparationTask());
        });
    }
}
