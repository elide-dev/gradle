package dev.elide.gradle;

import org.gradle.api.Action;
import org.gradle.api.InvalidUserDataException;
import org.gradle.api.Task;
import org.gradle.api.file.ProjectLayout;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;

import java.util.List;

/** Keeps conventions for named and default tasks together. Registration never queries a task provider. */
final class ElideTargets {
    private final TaskContainer tasks;
    private final ProjectLayout layout;
    private final TaskProvider<ElideTargetReport> report;

    ElideTargets(TaskContainer tasks, ProjectLayout layout) {
        this.tasks = tasks;
        this.layout = layout;
        report = tasks.register("elideTargets", ElideTargetReport.class, task -> {
            task.setGroup("help");
            task.setDescription("Lists Elide DSL targets without running the CLI.");
            task.getJson().convention(false);
        });
    }

    void registerDefaults() {
        describe("elideTest", "suite");
        jvmJar("", task -> {});
        bundle("", task -> {});
        site("", task -> {});
        python("", task -> {});
        uvCheck("", task -> {});
        uvCompile("", task -> {});
        uvSync("", task -> {});
    }

    // Empty is reserved for the built-in defaults. Reject path separators and aliases such as Foo vs foo.
    static String checkedName(String name) {
        if (name == null || !name.matches("[a-z][a-zA-Z0-9]*")) {
            throw new InvalidUserDataException("Expected a lower camel case Elide target name, such as 'adminApp'.");
        }
        return name;
    }

    void describe(String taskName, String model) {
        report.configure(task -> task.getTargets().put(taskName, model));
    }

    private <T extends Task> TaskProvider<T> register(String prefix, String name, String model,
            Class<T> type, Action<? super T> defaults, Action<? super T> action) {
        String taskName = prefix + (name.isEmpty() ? "" : Character.toUpperCase(name.charAt(0)) + name.substring(1));
        if (tasks.getNames().contains(taskName)) {
            throw new InvalidUserDataException("Task " + taskName + " already exists. Choose another target name.");
        }
        var provider = tasks.register(taskName, type, defaults);
        provider.configure(action);
        describe(taskName, model);
        return provider;
    }

    TaskProvider<ElideBuild> build(String name, Action<? super ElideBuild> action) {
        return register("elideBuild", name, "project", ElideBuild.class, task ->
                task.setDescription("Builds the " + name + " Elide target selection."), action);
    }

    TaskProvider<ElideTest> test(String name, Action<? super ElideTest> action) {
        return register("elideTest", name, "suite", ElideTest.class, task -> {}, action);
    }

    TaskProvider<ElideJvmJar> jvmJar(String name, Action<? super ElideJvmJar> action) {
        return register("elideJvmJar", name, "jvm-library", ElideJvmJar.class, task -> {
            task.setGroup("build");
            task.setDescription("Packages standalone Java and Kotlin sources with Elide.");
            task.getSources().convention(layout.getProjectDirectory().dir("src/main"));
            task.getArtifactId().convention(name.isEmpty() ? "library" : name);
            task.getRoteFacts().convention(false);
            String taskName = task.getName();
            task.getArchiveFile().convention(layout.getBuildDirectory().file(
                    task.getArtifactId().map(id -> "elide/jvm/" + taskName + "/" + id + ".jar")));
        }, action);
    }

    TaskProvider<ElideBundle> bundle(String name, Action<? super ElideBundle> action) {
        return register("elideBundle", name, "entry-file", ElideBundle.class, task -> {
            task.setDescription("Bundles a JavaScript or TypeScript entry point.");
            task.getCommand().convention(List.of("bundle"));
            task.getBundleDirectory().convention(layout.getBuildDirectory().dir(
                    name.isEmpty() ? "elide/bundle" : "elide/bundles/" + name));
        }, action);
    }

    TaskProvider<ElideStaticSite> site(String name, Action<? super ElideStaticSite> action) {
        if (name.equals("zip") || name.endsWith("Zip") || name.equals("preview") || name.endsWith("Preview")) {
            throw new InvalidUserDataException("Zip and Preview are reserved for Elide site tasks.");
        }
        var site = register("elideSite", name, "generated-site", ElideStaticSite.class, task -> {
            task.setGroup("build");
            task.setDescription("Builds a static website from Gradle configuration.");
            String directory = name.isEmpty() ? "site" : "sites/" + name;
            task.getSources().convention(layout.getProjectDirectory().dir("src/" + directory));
            task.getDestinationDirectory().convention(layout.getBuildDirectory().dir("elide/" + directory));
            task.getPrefix().convention("/");
            task.getRewriteLinks().convention(true);
        }, action);
        ElideSiteTasks.register(layout, tasks, site);
        return site;
    }

    TaskProvider<ElideTool> python(String name, Action<? super ElideTool> action) {
        return register("elidePython", name, "script", ElideTool.class, task -> {
            task.setDescription("Runs an Elide Python script.");
            task.getCommand().convention(List.of("python"));
        }, action);
    }

    TaskProvider<ElideTool> uvCompile(String name, Action<? super ElideTool> action) {
        return register("elideUvCompile", name, "requirements", ElideTool.class, task -> {
            task.setDescription("Resolves hashed Python requirements.");
            task.getCommand().convention(List.of("uv", "compile"));
            task.getEntryFile().convention(task.getWorkingDirectory().file("requirements.in"));
            task.getArguments().convention(List.of("--generate-hashes"));
            String path = name.isEmpty() ? "" : name + "/";
            task.getOutputFile().convention(layout.getBuildDirectory().file("elide/python/" + path + "requirements.txt"));
        }, action);
    }

    TaskProvider<ElideTool> uvSync(String name, Action<? super ElideTool> action) {
        return register("elideUvSync", name, "environment", ElideTool.class, task -> {
            task.setDescription("Synchronizes an Elide Python environment.");
            task.getCommand().convention(List.of("uv", "sync"));
            task.getEntryFile().convention(task.getWorkingDirectory().file("requirements.txt"));
        }, action);
    }

    TaskProvider<ElideTool> uvCheck(String name, Action<? super ElideTool> action) {
        return register("elideUvCheck", name, "environment", ElideTool.class, task -> {
            task.setDescription("Verifies dependencies in an Elide Python environment.");
            task.getCommand().convention(List.of("uv", "check"));
        }, action);
    }
}
