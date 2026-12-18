package dev.elide.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/** Project inputs and compatibility accessors for Elide convention plugins. */
public interface ElideExtensionConfig {
    /** Legacy installation switch. Prefer the install property. */
    @Deprecated
    Property<Boolean> getEnableInstall();
    /** Reserved compatibility setting for embedded builds. */
    Property<Boolean> getEnableEmbeddedBuild();
    /** Legacy generated Maven repository switch. Prefer the maven property. */
    @Deprecated
    Property<Boolean> getEnableMavenIntegration();
    /** Legacy compiler switch. Prefer the compiler property. */
    @Deprecated
    Property<Boolean> getEnableJavaCompiler();
    /** Reserved compatibility setting for project integration. */
    Property<Boolean> getEnableProjectIntegration();
    /** Elide project manifest. Defaults to elide.pkl in the project directory. */
    RegularFileProperty getManifest();
    /** Explicit runtime binary. Prefer runtime.executable. */
    @Deprecated
    RegularFileProperty getElideBin();
    /** Selection policy. Prefer runtime.mode. */
    @Deprecated
    Property<ElideRuntimeMode> getRuntimeMode();
    /** Managed version or PATH minimum. Prefer runtime.version. */
    @Deprecated
    Property<String> getRuntimeVersion();
    /** Legacy PATH selector. Prefer runtime.mode. */
    @Deprecated
    Property<Boolean> getResolveElideFromPath();
    /** Reserved compatibility setting for diagnostic logging. */
    Property<Boolean> getDebug();
    /** Reserved compatibility setting for verbose logging. */
    Property<Boolean> getVerbose();
    /** Elide's local data directory. Defaults to .dev beside the selected manifest. */
    DirectoryProperty getDevRoot();
}
