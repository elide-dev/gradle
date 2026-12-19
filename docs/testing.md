# Integration testing

Run commands from the repository root with the checked-in Gradle 9.9.3 wrapper. The plugin compiles
with JDK 17. The full build also needs JDK 21 for Javadoc, Node.js or Bun for rendering and Python
3.11+ for the documentation checks. See the [consumer matrix](compatibility.md#supported-consumer-matrix)
for older Gradle versions.

## Build and verify the checkout

```sh
./gradlew --max-workers=2 --warning-mode=fail --configuration-cache --configuration-cache-problems=fail build javadocJar generateCatalogAsToml
python3 scripts/generate-dsl.py --check
python3 scripts/check-docs.py
python3 scripts/verify-snippets.py
```

`build` includes plugin validation, unit tests, `functionalTest` and `compatibilityTest`. The first
run may download Gradle distributions, build plugins and dependencies. The default consumer tests use
controlled runtimes and local fixture repositories. Inspect HTML and XML results under
`elide-gradle-plugin/build/reports/tests/` and `elide-gradle-plugin/build/test-results/`.

The DSL check compares the checked-in lazy task accessors with the generator. After editing the block
list, run `python3 scripts/generate-dsl.py` to regenerate them. The documentation check compares version
pins, checks local guide links and inspects the catalog and [Javadoc archive](javadoc.md).
The snippet script configures disposable builds from the Kotlin and Groovy guide examples twice offline.
It verifies task registration and configuration cache reuse. It leaves runtime execution and published
coordinates to separate tests. External links and the deployed site require separate verification.

For a focused configuration cache check, run the same command twice and look for reuse on the second run.

```sh
./gradlew --max-workers=2 --warning-mode=fail --configuration-cache --configuration-cache-problems=fail check
```

The Linux integration job also runs the web example with Gradle’s incubating Isolated Projects feature.
Run the following twice from the repository root to exercise the included build, target inventory and ZIP.

```sh
./gradlew -p example-polyglot -Dorg.gradle.unsafe.isolated-projects=true --configuration-cache --configuration-cache-problems=fail --build-cache --warning-mode=fail build elideTargets elideSiteZip
```

TestKit runs consumer builds independently. Check their assertions for individual task outcomes.
A reused configuration cache means Gradle restored the task graph. `UP-TO-DATE` and `FROM-CACHE` refer
to task outputs. The latter can restore deleted output or move it between checkouts.

For the additional CI consumer pairs, install the corresponding JDK and run the matching command.
These tasks are separate from `check`.

```sh
./gradlew currentToolchainConsumerTest -Pelide.currentToolchain.java=24 -Pelide.currentToolchain.gradle=8.14.5
./gradlew currentToolchainConsumerTest -Pelide.currentToolchain.java=26 -Pelide.currentToolchain.gradle=9.7.1
```

## Select additional consumer versions

```sh
./gradlew consumerMatrixTest -Pelide.consumerGradle=7.5.1,8.13,9.0.0 --configuration-cache --configuration-cache-problems=fail --warning-mode=fail
```

The [weekly workflow](../.github/workflows/on.compatibility.yml) checks 13 versions on JDK 17. Each
version runs nine scenarios covering the compiler, cache invalidation, repository routing, lazy target discovery,
project task addresses, TAP, aggregation, Cloud caching and embedded report relocation with fixtures. Linux and macOS
exercise the shell-based fixtures. Use `realNativeIntegrationTest` with
the same version property for real Elide compilation and HTTP cache tests in both compiler modes.
The weekly workflow benchmarks one representative per group. The complete OS, JDK and performance matrix
remains on the [roadmap](../TODO.md#compatibility-and-benchmark-matrix).

## Cloud integration

Linux CI runs the Cloud plugins against local HTTP endpoints using a Python CLI fixture.
Run the same suite locally with the fixture or point it at a real Cloud CLI binary.

```sh
python3 scripts/verify-cloud.py --fixture-cli
ELIDE_CLOUD_CLI=/path/to/elide-cloud python3 scripts/verify-cloud.py
```

The suite uses disposable credentials. It checks lease denial, expiry and revocation, credential
redaction, cache relocation, local fallback during outages, offline replay, trace export and Maven
staging. Interrupted uploads must resume without resending accepted parts. Invalid session metadata,
changed ETags, incorrect ranges and digest failures must leave the previous download intact.
The Gradle test suite also runs a loopback Maven service to verify nomination, upload and promotion.
It checks that redirects, malformed responses and mismatched receipts stop publication.
Keep live [Cloud](cloud.md) qualification separate from these checks.

## Embedded report smoke test

After the main build has populated Gradle's dependency cache, run this with a candidate that supports
the [embedded report flags](embedded-reports.md) on tests, checks and builds.

```sh
ELIDE_INTEGRATION_EXECUTABLE=/path/to/elide python3 scripts/verify-embedded-reports.py
```

The smoke test uses a disposable project and checks the machine streams, single test execution, selected
reports, relocated index, configuration cache reuse and explicit suppression. It checks native JUnit XML,
LCOV and SARIF against a known passing test, measured module and clean analysis. Use `--baseline` on RC1 and RC2 to
exercise the same workloads without sending report flags. The Linux integration job runs this baseline.
Qualifying embedded reports requires running the candidate without `--baseline`.

## Native and managed runtime tests

```sh
ELIDE_INTEGRATION_EXECUTABLE=/path/to/elide ./gradlew --max-workers=2 realNativeIntegrationTest
./gradlew --max-workers=2 realRuntimeSmoke -Pelide.runtime.mode=MANAGED
```

On PowerShell, set `$env:ELIDE_INTEGRATION_EXECUTABLE = (Get-Command elide).Source` before running
`./gradlew.bat realNativeIntegrationTest`. The task requires a real executable and always reruns.
Its nested builds exercise both local and HTTP caches. The [CI workflow](../.github/workflows/job.build.yml)
selects Elide `1.7.0-rc.2` on Linux, macOS and Windows. This tests the candidate without raising the
default minimum for PATH selection. The managed smoke continues to test the pinned RC1 runtime.
The Linux `1.6.0-rc.2` job skips features that
need 1.7, including live TAP metadata, unified checks, build events, entry-file bundling and static sites.

The [project example](projects.md) exercises graph discovery and a Gradle artifact consumer under
Isolated Projects in Linux CI. A separate local Gradle 7.4.2 run with JDK 17 and Elide 1.7.0-rc.1
verified the compiled plugin against an extension with 510 planned tasks. It read two graph pages,
retained all 509 prerequisite edges and imported every target on configuration cache replay.

`realRuntimeSmoke` independently provisions the pinned runtime with isolated Gradle User Homes and PATH.
It verifies the Java example, configuration cache reuse and a clean offline rebuild. A second project
checks installation, compilation and execution. The `elide.runtime.mode` flag guards this repository's
test task. Consumer builds configure `runtime.mode` in the DSL.

Allow **at least 5 GB plus downloads and Gradle caches** for two unpacked runtime copies. The tests
retain their temporary directories for diagnosis. Point `TMPDIR` at a disk with sufficient headroom
before starting Gradle if the system temporary filesystem is small.

## Release and component checks

```sh
bash scripts/verify-published.sh 1.2.0
ELIDE_INTEGRATION_EXECUTABLE=/path/to/python-enabled/elide python3 scripts/verify-python.py
```

The publication script creates an empty Gradle User Home, uses the published settings plugin and catalog,
and runs the example online followed by two offline builds. It checks the greeting and configuration cache
reuse. To exercise an installed Gradle distribution set `GRADLE_BIN` to its launcher. The settings plugin
provides the project plugin on its classpath, so this script does not independently resolve every marker.
The [scheduled workflow](../.github/workflows/on.schedule.yml) runs this check on Linux. A passing 1.2.0
smoke test covers the released features only.

The Python smoke uses an already prepared [Python and uv](python.md) installation. Build the plugin
and warm the Python formatter first. The script generates a local wheel, verifies hashed requirements,
offline sync, environment checks, freeze, script execution, staged formatting, explicit application and
configuration cache reuse. On macOS arm64 the RC2 Python component needs the base runtime libraries.
Warm Ruff before going offline by running `elide format` on a disposable Python file with the same
installation. RC2 selected Ruff 0.17.6 in the qualification run. An empty offline cache cannot resolve it.

## What the tests cover

| Area | Evidence |
| --- | --- |
| Settings and runtime | Catalog and project overrides, checksums, parallel preparation, offline reuse, archive traversal and link rejection |
| [Repository routing](pkg-st.md) | Recorded requests for plugin markers, implementations, transitives, catalogs and libraries, strict mode and credential handling |
| Java and workers | Changed and deleted classes, classpath replacement, main/test reuse, compilation-error recovery and parallel project isolation |
| Named Java modules | Application and library on the module path, separate annotation processor project, generated source invalidation in both compiler modes |
| Dependency management | Conflict resolution, locks, checksum verification, dependency inventories and comparisons, manifest selection and installer options |
| Checks and formatting | Staged copies, explicit mutation, restored findings, severity changes, portable SARIF, HTML and Markdown, unresolved JVM types |
| [TAP and coverage](testing-elide.md) | Parser and suite fixtures, process failures, XML, optional native events and coverage validation |
| [Embedded reports](embedded-reports.md) | Opt-in selection, concurrent suites, disabled producers, manifest validation, edited-file protection and offline index relocation with fixtures |
| [Aggregation](aggregation.md) | Explicit module selection, portable and native reports, failed tests with `--continue` |
| [Native project integration](projects.md) | Workspace target paths, task rules, graph plans, inspection refresh, option forwarding, nested exports and artifact providers |
| [Builds and web output](builds.md) | Build events, project export, manifest-free bundling, source maps, declarations and relocated site output |
| Documentation | Relocated CLI output and separate Gradle Javadoc artifacts in a local Maven publication |
| [Tracing](tracing.md) | Local OTLP collector, sampling, timeouts, redaction, cache restores and offline suppression |
| [Build scans](build-scans.md) | Recording extensions check opt-in metadata and configuration cache reuse without uploading scans |

The native Java HTTP cache test uses a loopback server with the local cache disabled. It exercises
Gradle 7.4.2, 7.6.4, 8.14.5, 9.7.1 and 9.9.3 by default in both compiler modes. Other native tests use the wrapper.
The test covers upload and restore across checkouts. Authenticated remote services, TLS and cross-machine
portability need separate qualification. Some shell fixtures skip Windows. Incomplete runtime coverage
data fails verification, even if the tests pass. The compilation cache fixture requests fresh filesystem snapshots when editing files between rapid
TestKit invocations. It verifies cache restoration and recompilation after replacing the executable.
The native suite also verifies source edits, output removal, and a loopback site preview that stops on a
Gradle task timeout. Native worker cancellation and very large classpaths need separate qualification.

## Benchmarks

The [benchmark guide](../benchmarks/README.md) describes the existing CodSpeed clean-build series and
the separate local incremental harness. For a quick correctness check with a Java 17 `JAVA_HOME`, run

```sh
./gradlew --max-workers=2 :elide-gradle-plugin:benchmarkClasspath
GRADLE_BIN=/path/to/gradle ELIDE_BIN=/path/to/elide python3 benchmarks/incremental.py --modules 1 --warmups 0 --rounds 1
```

The harness compares stock javac, one-shot Elide and persistent workers. It checks configuration,
warm no-op builds, method-body edits, inlined constant changes, local cache restoration and removal
of stale class files. Smoke runs covered one module on Gradle 7.4.2, 8.13 and 9.9.3, and larger builds with
ten and fifty modules on JDK 17. These small samples verify behavior. For performance comparisons, repeat with the same module counts, installed tools
and hardware, include warmups and compare the raw JSON samples under `benchmarks/build/`.

## Check the deployed Gradle guide

Run `python3 scripts/check-live-guide.py` with curl installed to compare the published English
and translated Markdown against the [remote example](../example-project-remote/settings.gradle.kts).
It checks HTTPS reachability of linked pages, both release markers, the sitemap and the LLM index.
It exits nonzero for drift. Keep this separate from offline documentation validation.
In the [live docs](https://elide.help/docs/build-tools-gradle), search for Gradle and open the
plugin result. Then run `bash scripts/verify-published.sh` with Java 17 to verify a fresh
consumer, two offline builds and configuration cache reuse.
