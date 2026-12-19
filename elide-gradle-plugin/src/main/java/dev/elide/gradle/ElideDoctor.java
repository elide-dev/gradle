package dev.elide.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.util.List;

/** Shows the project policy before running the selected runtime's info command. */
@DisableCachingByDefault(because = "Diagnostics describe the current machine.")
public abstract class ElideDoctor extends ElideTool {
    /** Selected executable source. */
    @Input public abstract Property<ElideRuntimeSource> getRuntimeSource();
    /** Java compiler policy. */
    @Input public abstract Property<String> getCompilerPolicy();
    /** Dependency owner. */
    @Input public abstract Property<ElideDependencyMode> getDependencyPolicy();
    /** Default report location, displayed without reading or creating it. */
    @Internal public abstract DirectoryProperty getReportsRoot();

    @Override void executeCommand(List<String> args) throws IOException {
        getLogger().lifecycle("Elide runtime={} compiler={} dependencies={} offline={}",
                getRuntimeSource().get(), getCompilerPolicy().get(), getDependencyPolicy().get(), isOfflineMode());
        getLogger().lifecycle("Default Elide reports directory: {}", getReportsRoot().get().getAsFile());
        super.executeCommand(args);
    }
}
