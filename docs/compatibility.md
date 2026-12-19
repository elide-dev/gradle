# Compatibility and migration

**This checkout targets Java 17 bytecode. Its earliest verified consumer is Gradle 7.4.2 on JDK 17.**
The repository uses Gradle 9.9.3 to build the plugin. Keep your own wrapper when consuming the plugin.
Building the repository's API reference also requires JDK 21 and a JavaScript renderer. See
[Javadoc](javadoc.md) for the separate toolchains.

## Published plugin and development checkout

The [1.2.0 release](https://github.com/elide-dev/gradle/tree/1.2.0) documented Gradle 7.6.4 as its floor.
It includes runtime selection, Java compilation and workers, optional Maven installation, dependency
exports, and Java/Kotlin formatting. Use the [installation guide](../README.md#installation) for that release.

The [pkg.st settings policy](pkg-st.md), [Elide test suites](testing-elide.md),
[report aggregation](aggregation.md), [CLI documentation task](javadoc.md), expanded checks, and
[build and web tasks](builds.md) are development features. To try this checkout, run the
[polyglot sample](../example-polyglot/build.gradle.kts) with the repository wrapper.

```sh
./gradlew -p example-polyglot build --configuration-cache
```

For a different project, put `includeBuild("/absolute/path/to/gradle")` inside `pluginManagement`
and omit versions on plugins supplied by this checkout. An included build also builds the plugin from
source. Use the repository wrapper version for this workflow. The consumer compatibility tests inject
compiled plugin classes so older wrappers can consume them independently.

## Supported consumer matrix

The Java 17 TestKit suite exercises settings, project application, Java compiler invocation and
mirror routing on each version below. Additional tests have narrower coverage. See
[integration testing](testing.md) for commands and exact boundaries.

| Consumer Gradle | JDKs | Coverage |
| --- | --- | --- |
| 7.4.2 | 17 | Earliest verified version, portable reports |
| 7.6.4 | 17 | Also exercises the Kotlin settings DSL |
| 8.14.5 | 17, 24 | Gradle Problems and test events |
| 9.7.1 | 17, 26 | Separate consumer version in the Gradle 9 series |
| 9.9.3 | 17 | Repository wrapper and consumer, predefined problem groups |

Java 24 and 26 are separate CI consumer checks. The default `compatibilityTest` uses JDK 17 for
all five versions. The [extended workflow](../.github/workflows/on.compatibility.yml) adds Gradle
7.5.1, 8.0.2, 8.5, 8.9, 8.12.1, 8.13, 9.0.0 and 9.2.1 on JDK 17. It checks JVM compilation,
mirror routing, cache restoration, target registration, dynamic task addresses, TAP, report aggregation
and relocation of [embedded reports](embedded-reports.md) using a runtime fixture. The pinned RC1
supports the existing portable reports. Leave the new report selection unset on that runtime.

The native [project inventory and build graph](projects.md) require Elide's local MCP build tools, verified
with 1.7.0-rc.1. A direct target invocation uses the build CLI independently of discovery.

[Cloud remote caching](cloud.md) starts at Gradle 7.5.1 in the tested matrix. Gradle 7.4.2 loses custom
cache registrations on configuration cache reuse, so the plugin leaves only local caching active there.
Optional Cloud trace export follows the existing tracing floor of 7.6.

Gradle 7.3.3 failed configuration cache checks and lacks the public artifact
provider and `VerificationType` APIs used here. Upgrade to at least 7.4.2 for this checkout.

On Gradle 8.13 and newer, Elide adds findings to Gradle's Problems API and emits native test events,
binary results and HTML. Earlier versions retain readable diagnostics, portable HTML and SARIF check
reports, TAP and JUnit XML. The Gradle binary test aggregate requires 8.13 or newer.

The [optional tracing plugin](tracing.md) exports on Gradle 7.6+. Gradle 7.4 and 7.5 can reuse a configuration
cache entry when switching between online and offline invocations. The task implementations check the current
invocation at execution time. The tracing listener has no equivalent task context and stays disabled on those versions.

## Runtime and platform choices

The plugin and Elide versions move independently. Both 1.2.0 and this checkout default to
`1.7.0-rc.1` for managed Elide and the PATH version check. CI also exercises a subset on
`1.6.0-rc.2`. Use a 1.7 runtime for unified checking, live test metadata, build events, entry-file
bundling and static sites. [Python and uv](python.md) require a distribution with additional components.

Managed assets for `1.7.0-rc.1` cover Linux amd64 and arm64, macOS arm64 and Windows amd64. On
Intel macOS, supply a compatible installation via `PATH` or `runtime.executable`. See
[runtime management](runtime-management.md) for asset formats, cache layout and offline behavior.

## Migrating from a manual `elide-javac`

1. Retire any manually created `elide-javac` shim. The plugin launches `elide javac --` through a
   Java entry point and leaves the JDK installation untouched.
2. Configure plugin repositories as shown in the [installation guide](../README.md#installation).
   For the published release, the following settings work on Gradle 7.6.4 and newer. The explicit
   extension type avoids relying on a generated settings accessor on Gradle 7.x.

   ```kotlin
   import dev.elide.gradle.ElideRuntimeMode
   import dev.elide.gradle.ElideSettingsExtension

   plugins {
       id("dev.elide.settings") version "1.2.0"
   }

   configure<ElideSettingsExtension> {
       runtime {
           mode = ElideRuntimeMode.MANAGED
           version = "1.7.0-rc.1"
       }
   }
   ```

3. Apply `dev.elide` and `java` in each participating project. With Gradle 8 and newer the settings
   block can use `elide { runtime { ... } }`. Use `versionFrom("libs", "elide")` in place of a
   literal runtime version to read a catalog. The settings plugin version stays literal.
4. For a local binary, use `runtime.executable` on the project with `PATH` or `AUTO`. Migrate legacy
   `elideBin`, `runtimeMode` and `runtimeVersion` assignments to `runtime.executable`, `runtime.mode`
   and `runtime.version`. The old `resolveElideFromPath` switch maps true to `PATH` and false to
   `MANAGED`. PATH selection can run a version probe when Gradle calculates the task graph.

For managed builds, `./gradlew prepareElideRuntime` prepares only the runtime. Run the intended build
online once to populate dependency caches before trying `./gradlew --offline build`. If a project needs
artifacts from Elide's generated Maven repository, run `./gradlew elideInstall` in a separate invocation
first. Gradle can resolve the classpath while computing the task graph. See the
[installer guide](install.md) for this checkout's nested manifest support and offline rules.
