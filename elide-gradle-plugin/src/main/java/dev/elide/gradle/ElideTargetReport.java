package dev.elide.gradle;

import com.google.gson.Gson;
import org.gradle.api.DefaultTask;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import java.util.TreeMap;

/** Lists available DSL targets without realizing their tasks, resolving a runtime or evaluating Pkl. */
@DisableCachingByDefault(because = "Always display the requested inventory.")
public abstract class ElideTargetReport extends DefaultTask {
    /** Gradle task names and their project model. No argument, environment or path values are included. */
    @Input public abstract MapProperty<String, String> getTargets();

    /** Print machine-readable JSON for tooling. */
    @Input @Option(option = "json", description = "Print a JSON object keyed by task name.")
    public abstract Property<Boolean> getJson();

    /** Writes a stable list to the console. */
    @TaskAction public void display() {
        var targets = new TreeMap<>(getTargets().get());
        if (getJson().get()) {
            getLogger().quiet("{}", new Gson().toJson(targets));
        } else {
            targets.forEach((name, model) -> getLogger().quiet("{}  {}", name, model));
        }
    }
}
