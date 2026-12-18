package dev.elide.gradle;

import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;

import javax.inject.Inject;
import java.util.function.Supplier;

/** Root DSL exposed by the Elide settings plugin. */
public class ElideSettingsExtension {
    private final ElideRuntimeSettings runtime;
    private Supplier<PkgStSettings> pkgSt;

    @Inject
    public ElideSettingsExtension(ObjectFactory objects) {
        runtime = objects.newInstance(ElideRuntimeSettings.class);
    }

    public ElideRuntimeSettings getRuntime() {
        return runtime;
    }

    public void runtime(Action<? super ElideRuntimeSettings> action) {
        action.execute(runtime);
    }

    void bindPkgSt(Supplier<PkgStSettings> installer) {
        pkgSt = installer;
    }

    /** Enables the pkg.st mirrors for this build's settings repositories. */
    public void pkgSt() {
        pkgSt.get();
    }

    /** Enables the mirrors and configures the same policy as the standalone settings plugin. */
    public void pkgSt(Action<? super PkgStSettings> action) {
        action.execute(pkgSt.get());
    }
}
