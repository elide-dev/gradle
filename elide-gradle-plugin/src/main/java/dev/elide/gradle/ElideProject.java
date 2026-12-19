package dev.elide.gradle;

import com.google.gson.JsonParser;
import org.gradle.api.Action;
import org.gradle.api.InvalidUserDataException;
import org.gradle.api.Project;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.*;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;

import java.util.*;

/**
 * An Elide project or workspace, with a default build, addressable targets and project reports.
 * Registration does not evaluate a manifest or run the Elide executable.
 */
public class ElideProject {
    /** Coordinates native operations sharing one project's mutable build state. */
    public abstract static class Workspace implements BuildService<BuildServiceParameters.None> {}
    private final Provider<Workspace> workspace;
    private final TaskContainer tasks;
    private final ElideTargets inventory;
    private final ProviderFactory providers;
    private final DirectoryProperty directory;
    private final MapProperty<String, String> flags;
    private final Property<Integer> workers;
    private final Property<Boolean> useCache;
    private final Provider<Directory> reports;
    private final String suffix;
    private final Map<String, TaskProvider<ElideBuild>> targets = new LinkedHashMap<>();
    private final TaskProvider<ElideBuild> build;
    private final TaskProvider<ElideBuild> inspect;
    private final TaskProvider<ElideProjectTasks> projectTasks;
    private final TaskProvider<ElideProjectQuery> info, advice, pom, idea;
    private final TaskProvider<ElideTool> export, lock, sbom;

    /** Created by the plugin for the main project and each included project. */
    @javax.inject.Inject
    public ElideProject(Project project, String name, Provider<Directory> root) {
        this.inventory = project.getExtensions().getByType(ElideExtension.class).targets;
        this.workspace = project.getGradle().getSharedServices().registerIfAbsent(
                "dev.elide.workspace:" + project.getPath() + ":" + name, Workspace.class,
                service -> service.getMaxParallelUsages().set(1));
        this.tasks = project.getTasks();
        this.providers = project.getProviders();
        var objects = project.getObjects();
        this.directory = objects.directoryProperty().convention(root);
        this.flags = objects.mapProperty(String.class, String.class);
        this.workers = objects.property(Integer.class).convention(1);
        this.useCache = objects.property(Boolean.class).convention(true);
        suffix = name.isEmpty() ? "" : Character.toUpperCase(name.charAt(0)) + name.substring(1);
        reports = project.getLayout().getBuildDirectory().dir("reports/elide/project" +
                (name.isEmpty() ? "" : "/" + name));
        String buildName = "elideBuild" + suffix;
        String path = project.getPath().equals(":") ? ":" : project.getPath() + ":";
        if (tasks.getNames().contains(buildName))
            throw new InvalidUserDataException("Task " + buildName + " already exists. Choose another Elide project name.");
        build = registerBuild(buildName, null, false);
        inventory.describe(buildName, "project");
        inspect = registerBuild("elideInspect" + suffix, null, true);
        info = query("Info", "info", "json", "info.json");
        advice = query("Advice", "advice", "markdown", "advice.md");
        pom = query("Pom", "export", "pom", "pom.xml");
        idea = query("Idea", "export", "intellij", "intellij.json");
        export = document("Export", "export");
        lock = document("Lock", "lock");
        sbom = document("Sbom", "sbom");
        projectTasks = tasks.register("elideProjectTasks" + suffix, ElideProjectTasks.class, task -> {
            task.setGroup("Elide");
            task.setDescription("Lists addressable targets and plans the Elide graph for " + buildName + ".");
            task.usesService(workspace);
            task.getWorkingDirectory().convention(directory);
            task.getFlags().putAll(flags);
            task.getBuildPath().convention(path + buildName);
            task.getOutputFile().convention(reports.map(dir -> dir.file("tasks.json")));
            task.mustRunAfter("elideInstall");
        });
        String prefix = buildName + ".";
        tasks.addRule("Pattern: " + prefix + "<target> runs an Elide build target", requested -> {
            if (requested.startsWith(prefix)) {
                String key = ElideTargetName.decode(requested.substring(prefix.length()));
                if (key != null) registerTarget(key, false);
            }
        });
    }

    /** Directory containing elide.pkl. */
    public DirectoryProperty getDirectory() { return directory; }
    /** Manifest flags shared by discovery, reports and builds. */
    public MapProperty<String, String> getFlags() { return flags; }
    /** Default worker count for this project's builds. */
    public Property<Integer> getWorkers() { return workers; }
    /** Enable Elide's own build cache for this project's builds. */
    public Property<Boolean> getUseCache() { return useCache; }
    /** Default build or a selection of targets executed in one invocation. */
    public TaskProvider<ElideBuild> getBuild() { return build; }
    /** Native inspection with option descriptions. */
    public TaskProvider<ElideBuild> getInspect() { return inspect; }
    /** Task inventory, Gradle addresses and graph report. */
    public TaskProvider<ElideProjectTasks> getProjectTasks() { return projectTasks; }
    /** Native project information. */
    public TaskProvider<ElideProjectQuery> getInfo() { return info; }
    /** Project usage advice in Markdown. */
    public TaskProvider<ElideProjectQuery> getAdvice() { return advice; }
    /** Maven POM export. */
    public TaskProvider<ElideProjectQuery> getPom() { return pom; }
    /** IntelliJ workspace export. */
    public TaskProvider<ElideProjectQuery> getIdea() { return idea; }
    /** Resolved manifest as JSON. */
    public TaskProvider<ElideTool> getExport() { return export; }
    /** Resolved Maven dependency graph. */
    public TaskProvider<ElideTool> getLock() { return lock; }
    /** CycloneDX dependency report. */
    public TaskProvider<ElideTool> getSbom() { return sbom; }

    /** Reference a single Elide target, including a workspace-qualified name such as core:compile. */
    public TaskProvider<ElideBuild> target(String key) {
        return registerTarget(key, true);
    }

    /** Configure a target lazily. Repeated references share one provider and one execution. */
    public TaskProvider<ElideBuild> target(String key, Action<? super ElideBuild> action) {
        var provider = target(key);
        provider.configure(action);
        return provider;
    }

    /**
     * Expose the last inventory to Gradle tasks and IDEs. Run the project tasks report, then sync.
     * A missing report is allowed so the first run and clean checkouts always work.
     */
    public void importTargets() {
        importTargets(reports.map(dir -> dir.file("tasks.json")));
    }

    /** Import names from an existing Elide Gradle task report, ignoring any stored Gradle paths. */
    public void importTargets(Provider<RegularFile> report) {
        String json = providers.fileContents(report).getAsText().getOrNull();
        if (json == null) return;
        Set<String> keys;
        try {
            var model = JsonParser.parseString(json).getAsJsonObject();
            if (model.get("schemaVersion").getAsInt() != 1) throw new IllegalArgumentException();
            keys = model.getAsJsonObject("tasks").keySet();
        } catch (RuntimeException invalid) {
            throw new InvalidUserDataException("Invalid Elide target report. Regenerate it with " + projectTasks.getName() + ".");
        }
        for (String key : keys) target(key);
    }

    private TaskProvider<ElideBuild> registerTarget(String key, boolean describe) {
        String canonical = ElideTargetName.canonical(key);
        var existing = targets.get(canonical);
        if (existing != null) return existing;
        String taskName = build.getName() + "." + ElideTargetName.encode(canonical);
        var result = registerBuild(taskName, canonical, false);
        targets.put(canonical, result);
        if (describe) inventory.describe(taskName, "project-target");
        return result;
    }

    private TaskProvider<ElideBuild> registerBuild(String name, String target, boolean list) {
        return tasks.register(name, ElideBuild.class, task -> {
            task.setDescription(list ? "Lists the targets provided by the Elide project." :
                    target == null ? "Builds selected Elide manifest targets." : "Runs Elide target " + target + ".");
            task.usesService(workspace);
            task.getWorkingDirectory().convention(directory);
            task.getWorkers().convention(workers);
            task.getUseCache().convention(useCache);
            task.getFlags().putAll(flags);
            if (list) task.getInspect().set(true);
            if (target != null) {
                task.getTargets().set(List.of(target));
                task.getTargets().disallowChanges();
            }
        });
    }

    private TaskProvider<ElideProjectQuery> query(String label, String operation, String format, String file) {
        return tasks.register("elideProject" + label + suffix, ElideProjectQuery.class, task -> {
            task.setGroup("Elide");
            task.setDescription("Runs elide project " + operation + " (" + format + ").");
            task.usesService(workspace);
            task.getWorkingDirectory().convention(directory);
            task.getFlags().putAll(flags);
            task.getOperation().convention(operation);
            task.getFormat().convention(format);
            task.getOutputFile().convention(reports.map(dir -> dir.file(file)));
            task.mustRunAfter("elideInstall");
        });
    }

    private TaskProvider<ElideTool> document(String label, String operation) {
        return tasks.register("elideProject" + label + suffix, ElideTool.class, task -> {
            task.setDescription("Runs elide project " + operation + ".");
            task.usesService(workspace);
            task.getWorkingDirectory().convention(directory);
            task.getCommand().convention(flags.map(values -> {
                var args = new ArrayList<String>();
                new TreeMap<>(values).forEach((key, value) -> args.add("--flag=" + key + "=" + value));
                args.add("project");
                args.add(operation);
                return args;
            }));
            task.getOutputFile().convention(reports.map(dir -> dir.file(operation + ".json")));
            task.mustRunAfter("elideInstall");
        });
    }
}
