# Build benchmarks

## Cloud cache comparison

With the [Cloud CLI](../docs/cloud.md) installed and the repository build warmed, run the following
from the repository root.

```sh
ELIDE_CLOUD_CLI=/path/to/elide-cloud python3 scripts/verify-cloud.py --benchmark 5
```

After the loopback correctness checks, the script times `clean compileJava` on a one-class project.
Each mode gets a warmup followed by five measured runs with configuration cache reuse. The modes are
disabled cache, an isolated local cache and the Cloud CLI against a loopback service. The script checks
the restore outcomes, measures Cloud restore both with tracing disabled and with an OTLP export to loopback,
and prints JSON samples and medians in
milliseconds. The local server uses synthetic leases. Run on an idle machine when comparing overhead.
These numbers exclude hosted service latency, WAN transfer time and device signing.

## Clean builds

Two independent single-module Java 17 CLI projects share all application sources,
tests, and packaging configuration:

| CodSpeed series | Compiler |
| --- | --- |
| `java-cli/clean-build/javac` | Standard Gradle `JavaCompile` / JDK javac |
| `java-cli/clean-build/elide` | This checkout's Elide plugin, managed Elide `1.7.0-rc.1` |

The Elide variant uses the default one-shot compiler and Gradle-owned dependencies.
Its plugin JAR is built and copied before measurement. Neither measured project
includes the plugin build. The application has no external dependencies; its
small test harness also requires no libraries. Both builds compile main and test
sources, execute the same assertions, and produce a JAR plus application ZIP/TAR.
The standard framework-based `test` task is disabled; `check` runs `cliTest` instead.

## Measurement contract

Each sample measures `clean build` end to end, including the wrapper/client,
single-use Gradle daemon startup/shutdown, project configuration, cleaning,
compilation, CLI tests, and packaging. It is not an isolated compiler benchmark.
The shell script overhead is included equally in both variants.

- Gradle is pinned by the repository wrapper (currently 9.9.3).
- CI measures on Elide's dedicated `linux-amd64-bench` cluster using Temurin
  `17.0.16+8`, inside a digest-pinned Ubuntu 24.04 container. Both variants use the same
  container, which starts before timing. The measurement container permits
  CodSpeed's profiler to configure kernel perf sysctls on the benchmark runner.
  `CODSPEED_ISOLATION=false` uses the runner/container CPU allocation without
  requesting a second systemd scope inside the container.
  Local runs must set
  `JAVA_HOME` to a Java 17 JDK; measurements from other JDKs/machines are not CI baselines.
- Both variants use two Gradle workers and disable persistent daemons, the build
  cache, and the configuration cache. Compilation outputs are removed each round.
- Preparation provisions Elide, compiles the plugin, and warms script/dependency
  caches outside measurement. Measured builds run offline using a dedicated
  `benchmarks/build/gradle-home`, excluding user Gradle configuration/init scripts.
  OS filesystem caches remain warm. This is not a first-install benchmark.
- CodSpeed runs the variants sequentially with 20 seconds of warmup and ten
  measurement rounds. The CI job has a 30-minute timeout.
- Preparation verifies two consecutive offline builds of each variant: compilation,
  test execution, JAR and distribution tasks must execute each time, and both JARs
  must print `Hello, Ada Lovelace!`. Verification uses Gradle's `--info` log to check that both
  compile tasks launched Elide. Timed builds use the default log level.

Keep the series names stable to retain history. Change names when changing the
measurement contract (for example, adding a warm-daemon or incremental scenario).
This tiny fixture intentionally captures fixed build overhead. It does not establish
performance for large applications, annotation processors, incremental compilation,
cache restoration, or persistent compiler workers. Add separate series for those.

## Run locally

```sh
export JAVA_HOME=/path/to/jdk-17
bash benchmarks/prepare.sh
bash benchmarks/run.sh javac
bash benchmarks/run.sh elide
```

Preparation includes correctness verification; rerun it after plugin changes to
refresh the copied JAR. To repeat only correctness checks, use
`bash benchmarks/verify.sh`. Verification logs and environment metadata are in
`benchmarks/build/` (ignored by Git).

For tracked measurements on Linux, install the [CodSpeed CLI](https://codspeed.io/docs/cli),
authenticate/link the repository, prepare as above, and run from the repository root:

```sh
codspeed run --mode walltime
```

The pinned CodSpeed 5.2.1 command harness has no macOS ARM download. The shell-based
build verification above works on macOS; use Linux/CI for CodSpeed measurement.

## Continuous reporting

`.github/workflows/on.benchmark.yml` runs on pull requests, pushes to `main`, daily,
and manual dispatch. The CodSpeed action reads root `codspeed.yml` directly and
uploads wall-clock results. Its action SHA pins the bundled runner version.
CI artifacts retain preparation verification logs and toolchain metadata.
An independent GitHub-hosted Ubuntu AMD64 smoke job uses the same container image
and verifies both fixtures before measurement on `linux-amd64-bench`.
Environment artifacts include the OS, glibc version,
page size, and CPU features, and are captured before compilation so startup
failures retain diagnostics.

The repository must be activated in CodSpeed. Public uploads use GitHub OIDC
(`id-token: write`); no repository upload secret is needed. See
[CodSpeed authentication](https://codspeed.io/docs/integrations/ci/github-actions/configuration)
and [walltime guidance](https://codspeed.io/docs/instruments/walltime).

The benchmark job requires the `linux-amd64-bench` runner label to be available to
this repository. Keep machines serving that label consistent in CPU and operating
environment; establish new series/baselines when changing runner hardware.

Two Elide Linux ARM64 compatibility failures observed on CodSpeed Macro runners
are tracked separately: [glibc symbol requirements](https://github.com/elide-dev/WHIPLASH/issues/1739)
and [CPU feature requirements](https://github.com/elide-dev/WHIPLASH/issues/1738).
The benchmarks execute natively on the AMD64 cluster, without emulation or CPU-check overrides.

PR comparisons need a recorded baseline. The first merge to `main` seeds that
baseline; stacked branches may initially show results without a base comparison.
Start with reporting and inspect normal variation before making regression checks
required. No speedup or regression threshold is asserted by this initial suite.

## Local incremental builds

Use the separate Python 3 harness to compare installed Gradle distributions starting at 7.4.2.
Run the plugin build once with the repository wrapper. The generated consumers use that flat plugin classpath
and an installed Elide distribution. No CodSpeed series is modified.

```sh
export JAVA_HOME=/path/to/jdk-17
export GRADLE_BIN=/path/to/gradle-9.9.3/bin/gradle
export ELIDE_BIN=/path/to/elide/bin/elide
./gradlew --max-workers=2 :elide-gradle-plugin:benchmarkClasspath
python3 benchmarks/incremental.py --modules 1 10 50 --warmups 2 --rounds 10
```

Use `--modules 1 --warmups 0 --rounds 1` for a smoke test. Change `GRADLE_BIN` between runs.
The default run compares `javac`, `one-shot` and `worker` in a single module with one warmup and three rounds.
Select one or more compiler modes with `--modes`.

The harness creates a temporary Gradle User Home and daemon, uses offline mode with two workers, and primes
each generated build before measurement. Every module depends on a small Java API in the first module.
The API project also compiles a test probe that can reuse the persistent worker within one build.

| Scenario | Timed invocation | Expected result |
| --- | --- | --- |
| `configure` | `help` with both caches disabled | Project configuration on a warm daemon |
| `noop` | `testClasses` with unchanged inputs | All compilations up to date |
| `body` | Change the API method body, then run `testClasses` | Only the API recompiles |
| `abi` | Change an inlined API constant, then run `testClasses` | Clients and the test probe recompile |
| `restore` | Delete generated module outputs, then run `testClasses` | Every compilation restored from the local build cache |
| `delete` | Delete a test source with a nested class | Both stale class files disappear, main compilations stay up to date |

Only the Gradle command is timed. Each `testClasses` measurement checks configuration cache reuse and task
outcomes, then executes the probe outside the timer to check every module's bytecode. Failures stop the run.
Each JSON file in `benchmarks/build/incremental-*.json` records tool versions, platform, raw wall times in seconds,
medians and nearest-rank p95. Treat small samples as correctness checks. A fresh daemon and cold Gradle User Home
are created for each script invocation, so repeat with the same mode order and hardware when comparing releases.

### Scheduled compatibility measurements

The [extended consumer workflow](../.github/workflows/on.compatibility.yml) runs weekly and on manual dispatch.
It exercises TestKit and both compiler modes against a loopback HTTP cache first. On Gradle 7.4.2, 8.9, 8.13
and 9.9.3 it then measures one and ten modules with a single warmup and three timed rounds per scenario.
Download the `consumer-results-<version>` workflow artifacts for the raw JSON. Timings have no pass threshold.
Use a controlled machine and more samples before drawing performance conclusions.

## Parallel scaling

Use the same installed toolchains for each run. The incremental harness enables parallel project
execution and records the worker limit in each JSON file. Two workers remain the default.

```sh
for workers in 1 4; do
    python3 benchmarks/incremental.py --workers "$workers" --modules 10 --warmups 1 --rounds 3
done
```

Compare the ABI edit to exercise downstream parallelism. The body edit should compile only the
API module. The persistent compiler setting controls the Elide worker independently of Gradle's
worker limit. Use more samples for publication and keep machine load stable.

### Local qualification sample

On macOS arm64 with Zulu 17.0.7, Gradle 9.9.3 and Elide 1.7.0-rc.1, the 10-module
fixture verified every class and compiler outcome with one warmup and three measured
rounds per worker limit. These are wall-clock medians in milliseconds on a developer
machine with other activity. They demonstrate that the scenarios execute correctly.
The sample is too small to publish a speedup or choose compiler defaults.

| Compiler | ABI edit, 1 worker | ABI edit, 4 workers | Local restore, 1 worker | Local restore, 4 workers |
| --- | ---: | ---: | ---: | ---: |
| javac | 404 | 361 | 353 | 324 |
| Elide one-shot | 1167 | 645 | 347 | 336 |
| Elide persistent | 1217 | 639 | 363 | 306 |

A separate one-class loopback run used `python3 scripts/verify-cloud.py --fixture-cli --benchmark 5`.
After one warmup per mode, the medians were 324 ms with caching disabled, 309 ms for local
restore, 403 ms for loopback restore and 446 ms with loopback trace export enabled. The traced
case includes launching the Python CLI fixture and sending one additional HTTP request.
The difference does not isolate span collection cost. Hosted cache measurements remain separate.
