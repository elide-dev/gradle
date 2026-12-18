# Install dependencies from an Elide manifest

Use `elideInstall` when Elide owns dependency installation. For a Gradle-only JVM build, keep
the default `install = false`. The explicit `GRADLE` dependency mode rejects both `install = true`
and a forced Maven installation.

The `installer { ... }` block configures the typed `ElideInstall` task. Use `install = true` to
enable it. Configuring the block or passing a task option alone leaves installation disabled.

## Select a project

This guide covers the [development checkout](compatibility.md#published-plugin-and-development-checkout).
The [published 1.2.0 plugin](../README.md#installation) expects a project-root `elide.pkl` and lacks
the `installer` block. After applying the settings plugin from this checkout, select the Elide
project by its `elide.pkl` file in `build.gradle.kts`.

```kotlin
plugins {
    id("dev.elide")
    java
}

val lockInCi = providers.gradleProperty("lockInCi").map { it.toBoolean() }.orElse(false)

elide {
    install = true
    manifest.set(layout.projectDirectory.file("backend/elide.pkl"))
    installer {
        direct.set(true)
        classifiers.addAll("sources", "docs")
        frozen.set(lockInCi)
    }
}
```

The default manifest is `elide.pkl` in the Gradle project directory. The installer runs in its parent
directory, so the example above writes to `backend/.dev/dependencies/m2`. A root `elide.pkl` has
no effect on that nested project. Elide 1.7.0-rc.1 selects a project directory. If you configured
`custom.pkl`, create a directory with an `elide.pkl` that imports your configuration and point
`manifest` at that file. Remove any `devRoot` override pointing elsewhere. Set the manifest on
the project extension so the installer, generated repository and [dependency reports](dependency-insights.md)
agree on the directory.

Elide-backed Java compilation depends on `elideInstall`. Setting `compiler = false` or
`-Pelide.builder.javac.enable=false` removes that dependency. You can still request the task directly.
With installation enabled, the plugin registers the local Maven repository by default. Keep JVM
coordinates in Gradle's `dependencies` block so Gradle can compute the classpath.

If dependencies exist only in that repository, run installation separately on a fresh checkout
and after changing the manifest. Gradle may resolve the classpath before any task action runs.

```sh
./gradlew elideInstall
./gradlew build
```

To keep installation enabled with [strict settings repositories](pkg-st.md#control-project-repositories),
set `elide { maven = false }`. This disables project repository registration. It leaves Elide's choice
of ecosystems unchanged.

The Gradle property `elide.builder.maven.install.enable=true` forces both installation and repository
registration, even when the extension disables them. Setting the property to `false` suppresses the
repository while an explicit `install = true` still runs the installer.

## Choose installer options

The `installer` block and `tasks.named<dev.elide.gradle.ElideInstall>("elideInstall")` configure
the same Gradle properties. The boolean options below default to false. A command-line option
overrides its property for a single invocation.

| Property | Command-line option | Effect |
| --- | --- | --- |
| `frozen` | `--frozen` | Validate the Maven lock and prevent new pins. Missing artifacts may still require downloads. |
| `fresh` | `--fresh` | Resolve again and refresh cached artifacts. |
| `direct` | `--direct` | Copy artifacts into the project instead of linking them. |
| `classifiers` | DSL only | Fetch optional Maven artifacts. Use `sources`, `docs` or `indexes`. |
| `ecosystems` | DSL only | Choose `maven`, `npm` or `pypi`. The empty default lets Elide select Maven. |
| `workspace` | `--workspace` | Install available ecosystems declared by the project. Leave `ecosystems` empty. |
| `updateAndroidLock` | `--update-android-lock` | Re-resolve Android SDK components. This never accepts license terms for you. |

For example, to request JavaScript and Python dependencies only, use this project configuration
with a compatible Elide distribution.

```kotlin
elide {
    install = true
    maven = false
    installer {
        ecosystems.set(setOf("npm", "pypi"))
    }
}
```

Frozen mode covers Maven only. It cannot be combined with `--fresh` or `--update-android-lock`.
Run intentional lock changes separately from verification and review any changes before committing
them. With the first example, pass `-PlockInCi=true` to both the preparation and build invocations
in CI to enforce the Maven lock throughout.

```sh
./gradlew elideInstall --fresh
./gradlew elideInstall --frozen
```

## Incremental and offline behavior

Gradle tracks the selected manifest and directory, runtime executable, installer options, project Pkl
files, Pkl project metadata, common package manifests and lockfiles including `.dev/elide.lock.v2.bin`.
Add imported files outside the selected directory or in excluded generated directories explicitly.

```kotlin
elide {
    installer {
        devRootInputs.from(layout.projectDirectory.file("shared/dependencies.pkl"))
    }
}
```

Maven-only installs can be `UP-TO-DATE`. A lockfile change can trigger an extra run. Refresh, Android
updates, workspace and non-Maven installs run every time because they can affect additional local state.
Installers in one Gradle build run one at a time, even under `--parallel`, to protect shared project directories.
Installation never publishes outputs to the Gradle build cache. Files can be linked to local caches and
the process can mutate lockfiles.

Gradle's `--offline` permits reuse of an up-to-date result. If execution would be required, the task
fails before launching the installer. Prepare the [runtime](runtime-management.md#offline-builds-and-network-guarantees)
and dependencies online with the same options, or switch to Gradle-owned dependencies for offline builds.
