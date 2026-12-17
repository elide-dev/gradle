## Elide Gradle Plugin

The Elide Gradle Plugin lets Gradle use Elide for Java compilation and optional Maven dependency installation. Runtime
selection is explicit, reproducible, and safe to use with the configuration cache.

### Installation

Use Elide's Maven repository for the plugin and version catalog. Add [pkg.st](https://pkg.st/docs/quickstart.md)
for Gradle Plugin Portal artifacts and public Maven dependencies. The plugin and runtime versions are independent.

**`settings.gradle.kts`**

```kotlin
import dev.elide.gradle.ElideRuntimeMode

pluginManagement {
    repositories {
        maven("https://maven.elide.dev") {
            content {
                includeGroup("dev.elide")
                includeGroup("dev.elide.settings")
                includeGroup("dev.elide.gradle")
            }
        }
        maven("https://gradle.pkg.st")
        maven("https://maven.pkg.st")
    }
}

plugins {
    id("dev.elide.settings") version "1.2.0"
}

elide {
    runtime {
        mode = ElideRuntimeMode.MANAGED
        version = "1.7.0-rc.1"
    }
}
```

**`build.gradle.kts`**

```kotlin
plugins {
    id("dev.elide")
    java
}

repositories {
    maven("https://maven.pkg.st")
}

elide {
    compiler = true
}
```

Apply `dev.elide` only to projects that use Elide. Non-participating and aggregation projects remain untouched. Gradle
7.6 Kotlin settings scripts can configure the extension explicitly with
`configure<ElideSettingsExtension> { runtime { ... } }`; newer Gradle versions provide the `elide` accessor shown above.
The settings and project plugins ship in the same implementation artifact, so the versioned settings plugin makes the
unversioned `dev.elide` project plugin available to participating projects.

To import the catalog, add this block to `settings.gradle.kts`. Plugin repositories and dependency repositories are
configured separately.

```kotlin
dependencyResolutionManagement {
    repositories {
        maven("https://maven.elide.dev") { content { includeGroup("dev.elide.gradle") } }
        maven("https://maven.pkg.st")
    }
    versionCatalogs {
        create("elideLibs") { from("dev.elide.gradle:elide-gradle-catalog:1.2.0") }
    }
}
```

To keep the runtime version in a consumer catalog, declare an `elide` entry under `[versions]` and replace the direct
version with `versionFrom("libs", "elide")`. The settings plugin's own version stays written literally in
`settings.gradle.kts`: Gradle does not expose catalog accessors inside a settings `plugins {}` block. The published
`elide-gradle-catalog` carries `elide` and `elideSettings` plugin aliases for use from ordinary build scripts and
convention plugins. They cannot apply the settings plugin itself: a catalog is not available while a settings script's
`pluginManagement` and `plugins` blocks are evaluated, which is why that version stays literal.

Applying the plugin only registers Gradle configuration and task wiring. It does not download or execute Elide, and it
does not create or modify any file in `JAVA_HOME`. Managed preparation runs only when `prepareElideRuntime` is invoked
directly or when a consuming task depends on it. Java compilation launches the selected executable as
`elide javac -- ...` through a small Java entry point; no `elide-javac` shim is required.

### Runtime selection

The default `AUTO` mode checks these sources in order:

1. An explicit `runtime.executable`, when it is a usable file.
2. A compatible Elide executable on `PATH`, meaning one that reports at least the configured
   `runtime.version`.
3. The managed runtime in Gradle User Home, using the configured `runtimeVersion`.

Compatibility of a `PATH` candidate is established by running it with `--version` and comparing the semantic version,
ignoring build metadata. Under `AUTO`, a candidate older than the configured version is not usable, so selection
continues to the managed runtime rather than compiling with an unexpected toolchain; under `PATH` the build fails and
names both versions. An explicitly configured `runtime.executable` is taken as given and is never probed.

The probe runs when a task first needs the runtime, which for a compiling build is while the task graph is being
computed. Applying the plugin still executes nothing, and configuration-only invocations such as `help` never probe.

Use `PATH` to forbid managed runtime archive/checksum downloads and require an installed runtime. Other opt-in tasks such
as `elide install` may still resolve project dependencies. Use `MANAGED` to require the exact configured version and never
silently use an installed runtime. The pinned default managed version is `1.7.0-rc.1`; set `runtimeVersion` to another
release when that release publishes a matching asset.

```kotlin
import dev.elide.gradle.ElideRuntimeMode

elide {
    runtime {
        mode = ElideRuntimeMode.MANAGED
        version = "1.7.0-rc.1"
    }
}
```

For a local or non-standard executable, configure `runtime.executable` explicitly:

```kotlin
import dev.elide.gradle.ElideRuntimeMode

elide {
    runtime {
        mode = ElideRuntimeMode.PATH
        executable = layout.projectDirectory.file("tools/elide")
    }
}
```

See [runtime management](docs/runtime-management.md) for cache paths, checksums, offline builds, supported assets, and
troubleshooting. See [compatibility and migration](docs/compatibility.md) for consumer versions and migration from the
old manual `elide-javac` setup.

### Dependency installation

For Gradle-owned JVM dependencies, select the explicit Gradle mode:

```kotlin
import dev.elide.gradle.ElideDependencyMode

elide {
    dependencyMode.set(ElideDependencyMode.GRADLE)
    persistentCompiler.set(true)
}

dependencies {
    implementation(libs.guava)
}

dependencyLocking { lockAllConfigurations() }
```

This mode rejects `install = true` and the legacy Maven installer override. Gradle resolves and verifies the compiler's
classpath using its normal repositories, version catalogs, conflict resolution, lockfiles, and offline policy.
`elideExportDependencies` is registered in every dependency mode, not only this one. It writes a sorted inventory for
every Java source set under `build/elide/dependencies/`, with
selected runtime-classpath coordinates, artifact filenames, and SHA-256 checksums. The reports are cacheable and contain no machine paths.
They describe Gradle's selected artifacts; they do not import `elide.pkl`, read or rewrite `elide.lock.bin`, or create a
second dependency lock. Existing Elide-manifest-driven installation remains available in the legacy mode below.

Set `install = true` to run `elide install` before Java compilation. When Maven integration is enabled, the plugin
adds the generated `.dev/dependencies/m2` repository for dependency resolution. The manifest defaults to `elide.pkl` and
can be changed with `manifest`:

```kotlin
elide {
    install = true
    maven = true
    manifest.set(layout.projectDirectory.file("elide.pkl"))
}
```

Installation is opt-in and runs as a Gradle task, not while the plugin is being applied. The Elide command runs from the
project directory; failures identify the executable, working directory, exit code, and bounded diagnostic output.

### Compilation cache and persistent workers

Track end-to-end Java CLI build time with the [CodSpeed build benchmarks](benchmarks/README.md),
which compare stock javac and Elide using identical sources, tests, and packaging.

`compileJava` and `compileTestJava` retain Gradle's standard task types, classpath analysis, outputs, and lifecycle wiring.
With `--build-cache`, compiled output can be restored after `clean` or from another checkout. Compiler executable content,
the launcher, runtime version, platform, managed-distribution checksum, and JVM/classpath environment overrides are inputs.
Gradle still controls incremental recompilation and stale class removal. Local and remote caches use the same task keys;
configure your remote cache using normal Gradle settings.

The Gradle daemon's `java.runtime.version` is also used as a cache key, recorded at configuration time. This is a full 
build string such as `17.0.16+8`, not a feature version, so cache entries are keyed to an exact JDK build. Users on 
different JDK patch releases will miss each other's entries; pin the daemon JDK across a fleet to share compilation 
results.

Set `persistentCompiler.set(true)` to use Elide's existing Bazel worker protocol. A build service keeps up to four native
compiler processes warm, reusing compatible executable/working-directory pairs. Main and test compilation can share a
process, while independent requests can use separate workers. Requests include content digests for classpath JARs so
Elide can use its opt-in warm classpath cache when annotation processing and compiler flags permit it.

Workers close at the end of the build; this is not a daemon shared between Gradle invocations. Each request has a five-minute
timeout. Native worker mode does not support `forkOptions.jvmArgs`; leave persistence disabled for those configurations.
The one-shot compiler remains the default. Explicit/PATH installations must keep accompanying toolchain resources stable;
declare any additional compiler-affecting files or environment variables as task inputs when using a custom installation.

### Gradle property overrides

Two Gradle properties override the extension for the whole project. Each one *replaces* the configured value in both
directions, so it can enable a feature the build script left off as well as disable one it turned on:

| Property | Overrides | Effect |
| --- | --- | --- |
| `elide.builder.javac.enable` | `elide { compiler = ... }` | `false` removes Elide from the compile path entirely and reverts to stock `javac`. Compilation then also stops depending on `elideInstall` and `prepareElideRuntime`, so a build that relies on `install = true` to populate its dependencies changes behaviour too |
| `elide.builder.maven.install.enable` | the extension's `install && maven` decision | `true` forces the Maven installer on even when `install` is left at its default |

Set them on the command line (`-Pelide.builder.javac.enable=false`) or in `gradle.properties`. Any value other than
`true` parses as `false`. They are intended for bisecting a build or comparing against stock `javac`, not for permanent
configuration — prefer the extension, which is visible in the build script.

`dependencyMode = GRADLE` requires the Maven installer to stay off, so passing 
`-Pelide.builder.maven.install.enable=true` on such a project turns an otherwise-valid configuration into a hard
failure (`dependencyMode GRADLE requires install = false; ...`).

### Java and Kotlin formatting

The same settings-selected Elide runtime powers `javaformat` and `ktfmt`:

```shell
./gradlew elideCheckFormat --build-cache
./gradlew elideFormat
```

`elideJavaFormat` and `elideKtfmt` create cacheable formatted copies under `build/elide/formatted/`. `elideCheckFormat`
compares these copies with source files without changing them; `elideFormat` explicitly applies the changes. By default,
these tasks cover `.java`, `.kt`, and `.kts` files under `src/`. They are opt-in tasks and do not run during compilation.
The formatters currently use one-shot Elide invocations; the compiler worker protocol is not exposed by the formatter CLI.

```kotlin
tasks.named<dev.elide.gradle.ElideFormatTask>("elideKtfmt") {
    arguments.set(listOf("--kotlinlang-style"))
}
tasks.named("check") { dependsOn("elideCheckFormat") }
```

Formatter arguments accept style/import options; check, stdin, output, and arbitrary file arguments are rejected so a
successful cache entry always represents formatted copies of the declared sources.

### What this plugin does

[Elide](https://elide.dev) is a native toolchain that includes a `javac` replacement and Maven-compatible dependency
resolution. When enabled, this plugin configures Gradle's `JavaCompile` tasks to launch Elide and optionally
populates a local Maven repository through `elide install`. Gradle still owns task scheduling, inputs, outputs, and
dependency resolution semantics outside the opt-in Elide integration.

The repository publishes a Gradle plugin and a version catalog. The project build and published plugin classes are
covered by the compatibility matrix in [docs/compatibility.md](docs/compatibility.md).

### Run the local example

With a JDK 17 or newer installed, run:

```bash
cd example-project
./gradlew clean build run
```

The example uses the plugin from this checkout, compiles with Elide, and prints `Hello, World!`. Gradle resolves Guava
and its transitive dependencies through pkg.st and targets Java 17 bytecode. Configuration caching is enabled. No
manual `elide install` is needed; if Elide is absent from PATH, the plugin prepares the pinned managed runtime. After the first successful build,
`./gradlew clean build run --offline` can reuse the downloaded dependencies and runtime.

The greeting uses Guava's `SettableFuture`, so building and running it checks both direct and transitive dependencies.
`./gradlew :elide-gradle-plugin:realRuntimeSmoke` from the repository root also tests a fresh copy of this example with
a managed runtime, configuration-cache reuse, and an offline rebuild.

To test the published plugin from `maven.elide.dev`, run `./gradlew elideInstall` then `./gradlew build run`
from `example-project-remote`.

The optional Elide-owned dependency installation mode above requires separate preparation when dependencies exist only
in `.dev/dependencies/m2`: run `./gradlew elideInstall` before invoking `build` or `run`. Gradle can resolve those
dependencies while constructing the task graph or storing the configuration cache, before task execution begins
(see Gradle's [dependency substitution rules](https://docs.gradle.org/current/userguide/resolution_rules.html#sec:dependency_substitution_rules)).
Changes to the Elide manifest require another preparation invocation. The default example uses Gradle-owned dependency
resolution so a fresh checkout works in one command.

See [integration testing](docs/testing.md) for the required native CI suite, coverage boundaries, and benchmark follow-up.

### Releasing

Set `version` in `gradle.properties`, move the `CHANGELOG.md` **Unreleased** entries under that version, merge, and
push a tag named after the version (`1.2.0`). The release workflow requires a successful GitHub release and signed
local Maven publications. Configure `GPG_SIGNING_KEY` (base64) and `GPG_SIGNING_PASSPHRASE` for signing.

The Gradle Plugin Portal job validates and publishes both plugin IDs with `GRADLE_PUBLISH_KEY` and
`GRADLE_PUBLISH_SECRET`. To submit an existing immutable release, run the **Gradle Plugin Portal** workflow
with its tag. Manual runs validate only unless you clear that option.

The release run also stages a signed `elide-maven-<version>` artifact for the Elide Maven repository. With the
publisher's `r2:` remote configured, download it into an empty directory. Publish the newest release only, verify
the immutable files first, then update the Maven metadata.

```bash
set -e
version=1.2.0  # Replace with the new release tag.
stage=$(mktemp -d)
gh run download "$RUN_ID" -n "elide-maven-$version" -D "$stage"
cd "$stage"
find dev -type f -path "*/$version/*" > version.files
find dev -type f -name 'maven-metadata.xml*' > metadata.files
rclone copy . r2:elide-maven --files-from version.files --immutable --checksum
rclone check . r2:elide-maven --files-from version.files --one-way
rclone copy . r2:elide-maven --files-from metadata.files --checksum
rclone check . r2:elide-maven --files-from metadata.files --one-way
```

The workflow attempts Maven Central publication with `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD`.
Missing Central credentials or a failed upload produce a warning and a job summary. Check that summary before
announcing repository availability. pkg.st mirrors upstream artifacts and cannot serve an unpublished version.
