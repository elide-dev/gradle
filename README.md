# Elide Gradle Plugin

Use [Elide](https://elide.dev) with Gradle's Java compilation, dependency resolution, build cache and verification
tasks. Select the runtime once in settings and apply the project plugin only where needed.

**Using the published plugin?** Start with [installation](#installation) for 1.2.0 and the
[Java application](example-project/). Plugin and runtime versions are independent.

**Trying the new tasks?** The [polyglot example](example-polyglot/build.gradle.kts) uses the plugins from this
checkout. It bundles TypeScript, renders a static site, checks the code and runs TAP tests without an `elide.pkl`.
Run this twice from the repository root to see configuration cache reuse.

```sh
./gradlew -p example-polyglot build --configuration-cache --configuration-cache-problems=fail --build-cache --warning-mode=fail
```

Open `example-polyglot/build/elide/site/index.html` and `example-polyglot/build/reports/elide/check/index.html`.
See [build prerequisites](docs/testing.md) and [the roadmap](TODO.md) for remaining release work.

**Already have an Elide project?** Run `./gradlew elideProjectTasks` to list addresses, then run a
target directly with `./gradlew elideBuild.compile`. The [project guide](docs/projects.md) covers
workspaces, typed task providers and project exports. Try the [sample](example-interop/build.gradle.kts)
from this checkout.

```sh
./gradlew -p example-interop elideProjectTasksTools --target=greet
./gradlew -p example-interop stageGreeting --configuration-cache
```

## Installation

The published 1.2.0 plugins and version catalog are available from Elide Maven. Use
[pkg.st](https://pkg.st/docs/quickstart.md) for Plugin Portal artifacts and public Maven dependencies.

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
7.6 Kotlin settings scripts should replace the settings `elide { ... }` block with
`configure<dev.elide.gradle.ElideSettingsExtension> { runtime { ... } }`.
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

To use a runtime version from your own catalog, declare an `elide` entry under `[versions]` and replace the
runtime version assignment with `versionFrom("libs", "elide")`. Gradle evaluates settings plugins before version
catalogs are available, so keep the plugin version literal.

Gradle prepares the runtime only for tasks that need it. The plugin leaves `JAVA_HOME` alone. Java compilation
launches `elide javac -- ...` through a small Java entry point.

## Features in this checkout

The new plugin IDs, blocks and tasks below are unreleased. To try them locally use
`pluginManagement { includeBuild("/path/to/gradle") }` and omit plugin versions as in the
[example settings](example-polyglot/settings.gradle.kts). The plugins share one implementation artifact.

| Goal | Start here |
| --- | --- |
| Mirror plugin and dependency repositories | [Settings policy and standalone `dev.elide.pkgst`](docs/pkg-st.md) |
| Address native Elide builds and tasks | [Project imports, prerequisite graphs, task options and reports](docs/projects.md) |
| Build targets, JS bundles or sites | [Kotlin and Groovy configuration, artifacts and generated Pkl](docs/builds.md) |
| Run Python with pinned requirements | [Python, uv and offline setup](docs/python.md) |
| Choose dependencies | [Installation, frozen locks and updates](docs/install.md) · [Compare Maven graphs and export an SBOM](docs/dependency-insights.md) |
| Check or format code | [Findings, baselines, Problems, SARIF, HTML and safe fixes](docs/checks.md) |
| Run tests once and share results | [TAP, JUnit XML, Gradle test events and coverage](docs/testing-elide.md) |
| Select Elide's native reports per task | [Embedded reports and offline index](docs/embedded-reports.md) · Requires a runtime with the new report flags |
| Collect reports from several projects | [`dev.elide.reporting` and verification variants](docs/aggregation.md) |
| Publish Java API documentation | [Elide Doclet, `elideJavadoc` and `javadocJar`](docs/javadoc.md) |
| Inspect Gradle targets without launching Elide | [Named builds and lazy task providers](docs/builds.md#register-multiple-targets) |
| Trace Gradle tasks and cache outcomes | [Opt-in OTLP settings plugin](docs/tracing.md) |
| Cache, publish and trace with Elide Cloud | [Keris, scoped leases, Gradle cache, artifacts, hosted Maven and OTLP](docs/cloud.md) |
| Add metadata to an existing build scan | [Develocity and Gradle Enterprise](docs/build-scans.md) |

Use `./gradlew tasks --all` to see tasks for the applied plugins. Choose which tasks belong to `check` and
`assemble` in your build. Source edits, package operations and running external test suites stay explicit.
The [compatibility guide](docs/compatibility.md) explains the portable reporting fallback on older Gradle
versions. Design notes in [superpowers](docs/superpowers/) are historical.

## Runtime selection

The default `AUTO` mode checks three sources in order.

1. An explicit `runtime.executable`, when it is a usable file.
2. A compatible Elide executable on `PATH`, meaning one that reports at least the configured
   `runtime.version`.
3. The managed runtime in Gradle User Home, using the configured `runtime.version`.

Compatibility of a `PATH` candidate is established by running it with `--version` and comparing the semantic version,
ignoring build metadata. Under `AUTO`, a candidate older than the configured version is not usable, so selection
continues to the managed runtime. Under `PATH` the build fails and names both versions. An explicitly configured `runtime.executable` is taken as given and is never probed.

The probe runs when a task first needs the runtime, which for a compiling build is while the task graph is being
computed. Applying the plugin still executes nothing, and configuration-only invocations such as `help` never probe.

Use `PATH` to forbid managed runtime archive/checksum downloads and require an installed runtime. Other opt-in tasks such
as `elide install` may still resolve project dependencies. Use `MANAGED` to require the exact configured version and never
silently use an installed runtime. The pinned default managed version is `1.7.0-rc.1`. Set `runtime.version` to another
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

Set `runtime.executable` to select a local installation.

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

## Gradle and Elide dependencies

Select `GRADLE` to give Gradle ownership of JVM dependencies.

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
The inventory describes Gradle's resolution and leaves the Elide manifest and locks unchanged.

For an Elide-owned project, set `install = true` and select the manifest. With Maven integration enabled,
the plugin adds the generated `.dev/dependencies/m2` repository for Gradle dependency resolution.

```kotlin
elide {
    install = true
    maven = true
    manifest.set(layout.projectDirectory.file("elide.pkl"))
}
```

**Run `./gradlew elideInstall` separately before `./gradlew build run`** when dependencies exist only in the
generated repository. Gradle may resolve dependencies before task execution while constructing the task graph
or storing the configuration cache. Repeat the preparation after manifest changes. Plugin 1.2.0 expects a
project-root `elide.pkl`. In this checkout, a nested `elide.pkl` selects its own parent directory and repository.
See [installation options](docs/install.md).

## Compilation cache and persistent workers

Track end-to-end Java CLI build time with the [CodSpeed build benchmarks](benchmarks/README.md),
which compare stock javac and Elide using identical sources, tests, and packaging.

`compileJava` and `compileTestJava` retain Gradle's standard task types, classpath analysis, outputs, and lifecycle wiring.
With `--build-cache`, compiled output can be restored after `clean` or from another checkout. Compiler executable content,
the launcher, runtime version, platform, managed-distribution checksum, and JVM/classpath environment overrides are inputs.
Gradle still controls incremental recompilation and stale class removal. Local and remote caches use the same task keys.
Configure your remote cache using normal Gradle settings.

The cache key includes the Gradle daemon's full `java.runtime.version`, such as `17.0.16+8`. Pin the daemon JDK
across a fleet to share results between machines.

Set `persistentCompiler.set(true)` to use Elide's existing Bazel worker protocol. A build service keeps up to four native
compiler processes warm, reusing compatible executable/working-directory pairs. Main and test compilation can share a
process, while independent requests can use separate workers. Requests include content digests for classpath JARs so
Elide can use its opt-in warm classpath cache when annotation processing and compiler flags permit it.

Workers close at the end of the build. Each request has a five-minute
timeout. Native worker mode does not support `forkOptions.jvmArgs`; leave persistence disabled for those configurations.
The one-shot compiler remains the default. Explicit/PATH installations must keep accompanying toolchain resources stable.
Declare any additional compiler-affecting files or environment variables as task inputs when using a custom installation.

### Gradle property overrides

Two Gradle properties override the extension for the whole project. Each one *replaces* the configured value in both
directions.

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

The same settings-selected Elide runtime powers `javaformat` and `ktfmt`.

```shell
./gradlew elideCheckFormat --build-cache
./gradlew elideFormat
```

`elideJavaFormat` and `elideKtfmt` create cacheable formatted copies under `build/elide/formatted/`. `elideCheckFormat`
compares these copies with source files without changing them. `elideFormat` explicitly applies the changes. By default,
these tasks cover `.java`, `.kt`, and `.kts` files under `src/`. They are opt-in tasks and do not run during compilation.
The formatters currently use one-shot Elide invocations. The compiler worker protocol is not exposed by the formatter CLI.

```kotlin
tasks.named<dev.elide.gradle.ElideFormatTask>("elideKtfmt") {
    arguments.set(listOf("--kotlinlang-style"))
}
tasks.named("check") { dependsOn("elideCheckFormat") }
```

Formatter arguments accept style/import options. Check, stdin, output, and arbitrary file arguments are rejected so a
successful cache entry always represents formatted copies of the declared sources.

This checkout adds web and Python formatting, unified `--diff` previews and separate fix tasks.
See [checks and formatting](docs/checks.md) before applying edits.

## Run the Java example

With a JDK 17 or newer installed, run the following commands.

```bash
cd example-project
./gradlew clean build run
```

The example uses the plugin from this checkout, compiles with Elide, and prints `Hello, World!`. Gradle resolves Guava
and its transitive dependencies through pkg.st and targets Java 17 bytecode. Configuration caching is enabled. No
manual `elide install` is needed. If Elide is absent from PATH, the plugin prepares the pinned managed runtime. After the first successful build,
`./gradlew clean build run --offline` can reuse the downloaded dependencies and runtime.

The greeting uses Guava's `SettableFuture`, so building and running it checks both direct and transitive dependencies.
`./gradlew :elide-gradle-plugin:realRuntimeSmoke` from the repository root also tests a fresh copy of this example with
a managed runtime, configuration-cache reuse, and an offline rebuild.

To test the published plugin from `maven.elide.dev`, run `./gradlew elideInstall` then `./gradlew build run`
from `example-project-remote`.

Run `scripts/verify-published.sh` for a fresh published consumer, including the version catalog and offline
configuration cache reuse. See [integration testing](docs/testing.md) for the CI matrix and native coverage.

## Releasing

Review [the release gates](TODO.md), run [the documentation checks](docs/javadoc.md#verify-this-repository) and verify the examples.
Set `version` in `gradle.properties`, move the `CHANGELOG.md` **Unreleased** entries under that version, merge, and
push a tag named after the version (`1.2.0`). The release workflow requires a successful GitHub release and signed
local Maven publications. Configure `GPG_SIGNING_KEY` (base64) and `GPG_SIGNING_PASSPHRASE` for signing.

The Gradle Plugin Portal job validates and publishes all declared plugin IDs with `GRADLE_PUBLISH_KEY` and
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
