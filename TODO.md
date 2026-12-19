# Elide Gradle roadmap

Use the [installation guide](README.md#installation) for released 1.2.0 instructions. A checked item below is
implemented or verified in this checkout. It does not imply publication. Open items describe remaining work,
including wider testing of features that already work. Keep private tracking links in the maintainers’ tracker.

| Priority | Next milestone | Evidence needed |
| --- | --- | --- |
| P0 | Qualify embedded reports before releasing | E1 and E2, configuration cache reuse, no warnings, full CI results |
| P1 | Finish verification and report interoperability | Mixed-engine coverage, cancellation and fail-fast tests, native report comparisons |
| P2 | Extend Gradle-owned builds and compatibility | Python packaging, Pkl interoperability, multi-platform tests and benchmarks |
| P3 | Optional Elide Cloud integrations | Keris, remote cache, Maven and artifact services, finer-grained tracing |

## P0 · Reproducible setup and documentation

- [x] **D1 · Published quickstart.** Verified the 1.2.0 markers, implementation and catalog on Elide Maven.
  Built and ran the Java app with a transitive dependency from a fresh Gradle User Home, then repeated offline
  with configuration cache reuse on 7.6.4 and 9.9.3. See [the smoke script](scripts/verify-published.sh).
- [x] **H1 · File installation corrections.** Filed in `elide-dev/runtime` with the `documentation` label.
- [x] **D2 · Refresh the repository docs.** Separate published and development features, wrapper and consumer
  versions, runtime selection, generated Maven repository preparation, tests and benchmarks.
- [x] **D3 · Add the [guide index](README.md#features-in-this-checkout).** Include Kotlin and Groovy examples,
  Gradle-owned and manifest-driven builds, reports, task behavior and troubleshooting.
- [x] **D4 · Adopt [Elide Doclet](docs/javadoc.md).** Pin 0.8.0, the theme and signature options, track the
  renderer, build the API reference with JDK 21, verify HTML, Markdown, JSON and the Javadoc JAR. Keep Java 17
  bytecode for consumers.
- [x] **D5 · Check guides, catalog, DSL generation and API documentation in CI.** Exercise the published example
  separately from this checkout.
- [x] **D6 · Compile guide examples.** Run [the Kotlin and Groovy snippet verifier](scripts/verify-snippets.py)
  in six disposable offline projects with configuration cache reuse.
- [x] **D7 · Audit the deployed guide.** The [live check](scripts/check-live-guide.py) reached the linked
  pages, sitemap, LLM index and seven locales. English search returned the plugin first. The published
  consumer passed online and twice offline using Elide Maven.
- [ ] **D7a · Recheck after deployment.** All seven locales still lack the verified
  Elide Maven installation and use a different example runtime. Central returned 404 for both 1.2.0 markers.
  Keep H1 open upstream until the installation instructions are corrected.
- [x] **G1 · Establish a local warning-free baseline.** Strict plugin validation, compiler and Javadoc checks,
  Gradle warning mode fail and configuration cache checks. Record CI platform results separately in M1.
- [x] **B0 · Fix manifest selection.** Test a nested `elide.pkl` with a conflicting root manifest and reject
  unsupported file names with a remedy. See [installation](docs/install.md).
- [x] **G1a · Respect online and offline transitions.** Test configuration cache replays, installed and
  missing runtime assets, uv, builds and invalidated installation on the consumer floor.
- [x] **G1b · Fix cross-project layout reads.** Build the web example with the plugin included,
  Isolated Projects enabled, ZIP packaging, offline reuse and strict configuration cache checks.
- [x] **G2 · Audit Gradle wiring.** A single late policy read preserves early JavaCompile realization,
  legacy repository opt-in and scan metadata. Keep the launcher override in the execution action for
  compiler caching. Test isolation, parallel configuration, worker reuse and configuration cache replay.

## P1 · Repository policy and verification

- [x] **R1–R3 · [Route through pkg.st](docs/pkg-st.md).** Provide the settings block and independent marker,
  bootstrap instructions and strict mode. Recording repository fixtures cover markers, transitives, catalogs,
  libraries, private repositories, credentials, offline reuse and the legacy installer conflict.
- [x] **G3 · Share execution infrastructure.** Select and prepare the runtime lazily, inject execution services,
  set working directories and task timeouts, and expose report providers.
- [x] **C1–C2 · [Collect and verify checks](docs/checks.md).** Validate JSON, preserve findings on failure,
  keep analysis caching opt-in and replay policy and Gradle Problems on restored findings.
- [x] **C3 · Export HTML, Markdown and portable SARIF.** Test actual relocation and verification failure.
- [x] **C3a · Compare RC1 SARIF.** Native output parity includes Unicode positions, tool runs, rule indexes
  and byte-offset fixes. Remove only checkout-specific URI base fields. Recheck in E2.
- [x] **C4 · Stage Java, Kotlin, JS, TS and Python formatting.** Offer bounded unified diffs, explicit application
  and separate safe and unsafe fix tasks.
- [x] **C4a · Test unified diffs, exclusions and per-language style settings.** Python uses the nightly fixture.
- [x] **C5 · Respect JVM classpaths.** Exercise source-set classpaths and Java release options with `jvmcheck`.
- [x] **T1–T2 · [Integrate TAP](docs/testing-elide.md).** One execution emits preserved TAP and JUnit XML, plus
  native Gradle test events, binary results and HTML on 8.13+. Cover malformed output and process failures.
- [x] **T3 · Exercise a real mixed JVM and JS suite.** Run alongside Gradle’s own JUnit suite. Preserve
  nested names, distinguish duplicate labels in XML and test both failure and successful replay.
- [x] **T3a · Test cancellation and fail-fast.** Exercise native JS and JUnit failure limits, process
  termination and successful replay. RC1 needs bare `--bail` for JUnit. Test run, serve, dev and suite
  timeouts with Unix fixtures. Native checks run in the platform workflow. Track platform results in M1.

## P2 · Build, install, document and aggregate

- [x] **B1 · [Run Elide build targets](docs/builds.md).** Support inspection, flags, workers, offline operation,
  cache controls, structured events and artifact providers. Arbitrary builds always run.
- [x] **B1a · [Address Elide projects and targets](docs/projects.md).** Support Gradle task rules, provider
  references, workspace addresses, named projects, build options, arguments and artifact consumers.
- [x] **B1b · Discover targets and plan graphs.** Use local MCP structured results from RC1, validate pages
  and edges, import names without evaluating Pkl during Gradle configuration and verify extension tasks.
- [x] **B1c · Export project reports.** Share project selection and flags across info, advice, manifest, POM,
  IntelliJ, lock and SBOM tasks. Verify isolated report locations and provider wiring.
- [ ] **B1d · Recheck the MCP contract on the next runtime.** Check build flags, graph page consistency and
  unsupported runtimes. Evaluate an explicit offline inspection mode once the runtime can enforce it.
- [x] **B2 · [Upgrade installation](docs/install.md).** Select ecosystems, workspace, classifiers, frozen and
  refresh behavior. Serialize shared installs. Refuse required installs offline.
- [x] **J1 · [Expose Javadoc](docs/javadoc.md).** Supply catalog aliases, a source-set aware CLI task, toolchain
  release selection, themes, links and custom doclets. Verify relocation and local Maven publication.
- [x] **A1 · [Aggregate reports](docs/aggregation.md).** Publish and consume verification variants, merge findings
  and test outputs and exercise failure handling with `--continue`.
- [x] **T4a · Enforce coverage completeness.** Check source digests, incomplete measurements, missing
  TAP engines and empty counters. Add branch thresholds and retain raw JSON, LCOV and HTML on failure.
- [x] **T3b · Recheck RC1 CLI regressions.** On RC2 both `--bail` and `--bail=1` cancelled the next
  JUnit method. Both placements of `--coverage` measured the same JavaScript sources.
- [x] **T4b · Qualify native coverage on RC2.** Mixed JVM and JS coverage returned a complete version 1
  document. Gradle produced LCOV for both engines and JUnit XML for both tests on cache replay.
  Comparing those results against embedded reports still depends on E2.
- [x] **H2 · File the feature documentation follow-up.** Filed in `elide-dev/runtime` with `documentation`.
- [ ] **H3 · Verify the published feature guides.** Supply the final version, example commands, expected
  reports and repository links. Check live pages after release.

## P3 · Optional tooling and measurement

- [x] **X1 · [Dependency insights](docs/dependency-insights.md).** Compare Maven graphs and export a CycloneDX
  SBOM and project model without editing locks.
- [x] **X2 · Package JVM libraries.** Generate a private manifest and verify class files and optional
  embedded Rote facts before exposing the [archive provider](docs/builds.md#package-a-jvm-library-with-a-code-index).
- [x] **X3 · Developer workflows.** Report effective runtime, compiler, dependencies, offline mode
  and the report root in `elideDoctor`. Verify cancellation with a live program and a recovered build.
- [x] **X4 · [Measure local scaling and loopback restores](benchmarks/README.md#local-qualification-sample).**
  Collect repeated one- and four-worker samples and verify trace delivery. M2 and CL3a track the wider
  matrix and hosted cache measurements.

## Acceptance criteria for each implementation PR

- [ ] Use public Gradle APIs. Isolate version-specific adapters and test the fallback on the consumer floor. Keep
  unrelated projects untouched and lifecycle wiring explicit.
- [ ] Pass G1, configuration cache reuse, parallel multi-project and supported Isolated Projects checks. Exercise
  failure paths and a pinned real runtime on Linux, macOS and Windows where supported.
- [ ] Classify each task’s up-to-date and [build
  cache](https://docs.gradle.org/current/userguide/build_cache_concepts.html) behavior separately. Fingerprint
  tools, platform, relevant environment, sources, configuration and dependencies. Give each task exclusive outputs.
  Keep machine-local state and secrets out of shared artifacts.
- [ ] For cacheable work prove `UP-TO-DATE`, local and HTTP `FROM-CACHE` after clean and relocation, invalidation on
  meaningful edits and cleanup after deletion. Keep mutations, network installs and unbounded external effects
  uncached. Run external test suites every time until isolation and complete inputs are proven. Reports and failure
  decisions must survive restoration.
- [ ] Update runnable examples, API docs, troubleshooting and changelog. Track the applicable `elide-dev/runtime`
  documentation issue and verify the published page before closing the docs work.

## Release gate · Elide 1.7.0 RC2 and embedded reports

- [x] **E1a · Exercise the RC2 macOS arm64 release.** Verified archive digests, managed and offline builds,
  isolated examples, project tasks, Python and uv, TAP, coverage, analysis and build progress. The Android
  fixture follows the active tree named by `latest.tree` on RC2 and the fixed manifest path on RC1.
  All 54 native checks passed on Java 17, including 26 HTTP cache cases across 13 Gradle versions.
- [ ] **E1 · Review platform results before upgrading the default.** Native CI selects RC2. Managed
  provisioning and PATH defaults still select RC1. Check the Linux and Windows lanes before changing them.
- [x] **E2a · Implement [embedded report selection](docs/embedded-reports.md).** Request formats per test,
  analysis and build with `--reports` and `--reports-dir`. Verify the
  single invocation, failure behavior, coverage and portable outputs using fixtures. Keep RC1 defaults.
- [x] **E2b · Package selected trees.** Publish provider-backed directories and an offline index with assets.
  Test the optional manifest, cleanup, privacy defaults, explicit cache opt-in and relocation with fixtures.
- [x] **E2c · Exercise the candidate smoke test.** Verify RC1 machine streams in baseline mode. With simulated
  native reports, check format contents, concurrent suites, offline links, and local and HTTP cache relocation.
- [ ] **E2 · Qualify embedded reports before release.** Run the [candidate smoke test](docs/testing.md#embedded-report-smoke-test).
  RC2 rejects `--reports`, `--reports-dir` and `--report`. Retry with the first supporting CLI.
  Open restored reports offline with networking disabled, check links and compare counts with TAP, XML, LCOV
  and SARIF. Verify partial and failed runs, cancellation and concurrent suites with the candidate binary.
- [ ] **E3 · Extend the integration as runtime commands land.** Check benchmark reporting and independent
  rendering from saved results once the corresponding CLI contracts are available.

## Compatibility and benchmark matrix

The [verified subset](docs/compatibility.md) reaches 7.4.2 on Java 17. The table below is the **target**
matrix. Each lane needs its own evidence before expanding support. Gradle [first runs on Java 17 in
7.3](https://docs.gradle.org/current/userguide/compatibility.html#java_runtime). Prefer a shared implementation and
small public API adapters. Record failures against real binaries. Do not claim support from an application smoke alone.

| Consumer Gradle | Runtime JDK | Functionality | Benchmark runs | Decision |
| --- | --- | --- | --- | --- |
| 4.10.3, 5.6.4, 6.9.4 | 8 or 11 as supported | Stock fixture and migration checks | Stock baseline only | Cannot load Java 17 plugin classes |
| 7.0.2, 7.2 | 11 | Last pre-JDK 17 migration checks | Stock baseline only | Avoid maintaining a second binary |
| 7.3, 7.3.3 | 17 | Probe only | Stock baseline | 7.3.3 lacks required public APIs and failed configuration cache checks |
| 7.4.2, 7.5.1 | 17 | Full suite with portable reports | All scenarios | Both tested with 17, tracing needs 7.6 |
| 7.6.4 | 17 | Full suite and Kotlin settings fallback | All scenarios | 1.2.0 minimum |
| 8.0.2, 8.5, 8.9, 8.12.1 | 17, plus 21 from 8.5 | Full suite and configuration cache transitions | All scenarios | Intermediate lanes |
| 8.13, 8.14.5 | 17, 21, plus 24 on 8.14.5 | Full suite and native problem/test adapters | All scenarios | Native reporting boundary |
| 9.0.0, 9.2.1, 9.7.1 | 17, 21, plus 26 on 9.7.1 | Full suite, isolation and deprecations | All scenarios | Major-version boundary |
| 9.9.3, latest stable and next RC | Supported LTS and newest JDK | Full suite, current APIs, release smoke | All scenarios | Wrapper, stable and early warning |

- [x] **M0 · Establish a [weekly compatibility job](.github/workflows/on.compatibility.yml).** Test 13
  Gradle versions from 7.4.2 through 9.9.3 using JDK 17. Check nine TestKit scenarios and real one-shot
  and worker HTTP cache relocation. Record benchmark JSON on four representative versions.
  The local macOS arm64 runs passed 117 consumer checks with fixtures and 26 HTTP cache restores with Elide 1.7.0-rc.1.
- [x] **M0a · Verify modular Java compilation and annotation processing.** Check a separate processor JAR,
  generated sources, processor changes, module dependencies and a runnable main module in both compiler modes
  on Elide 1.6.0-rc.2 and 1.7.0-rc.1.
- [x] **M0b · Add a source deletion benchmark.** Check removal of both the compiled class and a nested class.
- [ ] **M1 · Run functionality lanes.** Test Kotlin and Groovy DSL, settings bootstrap, mirrors, catalog, included
  builds, managed and local tools, installer, Java compilation and workers, JPMS, annotation processors, docs,
  formatting, checking, TAP, coverage, Python/uv, reports, scan metadata, cancellation and failed runs. Verify cold,
  warm, parallel, offline and relocated HTTP cache builds. Include macOS arm64, Linux amd64/arm64 and Windows amd64.
- [ ] **M2 · Run benchmarks on supported combinations.** Measure stock javac, one-shot Elide and persistent Elide
  on 1, 10 and 50 modules. Separate configuration, cold build, warm no-op, method/ABI edits, deleted sources, clean
  local/HTTP cache hits, checks, reports, formatting, tests and Python setup. Record warmups, median, p95, CPU,
  memory, download bytes, process counts and hit rates with machine and exact tool versions. Verify artifacts first.
- [ ] **M3 · Publish the practical floor.** Run minimum, last 8.x and wrapper per PR. Extend the weekly lanes
  to more architectures and qualify the full matrix before release. Keep performance comparisons non-gating
  until variance is measured. Document unsupported combinations and the smallest upgrade that restores support.
- [x] **S1 · [Integrate Develocity and Gradle Enterprise](docs/build-scans.md).** Add opt-in build scan tags and values for runtime,
  compiler, dependency and verification modes. Test with and without each plugin and with configuration cache reuse.
  No implicit publication, absolute paths, environment data, source snippets, credentials or command lines.
- [x] **P1a · [Integrate Python and uv](docs/python.md).** Exercise offline requirement hashes, sync, dependency
  checks, script execution, freeze and Ruff formatting using a Python-enabled installation and local wheel.
- [x] **P1b · Verify isolated Python environments.** Reject a tampered requirement hash, sync pinned
  versions of one package in two modules, run in parallel and test project Ruff preferences.
- [ ] **P1c · Qualify Python release components.** Verify missing components and environment drift on every
  release platform. Keep setup and mutations explicit.

## Gradle-owned builds without a checked-in elide.pkl

- [x] **DSL1 · Generate focused Kotlin and Groovy configuration blocks.** Keep one property model per task, with
  lazy actions for bundle, site, Python, checks, testing and Javadoc. Check generated sources in CI. Compile
  both DSL examples and test configuration cache reuse. Prefer direct CLI arguments where the runtime supports them.
- [x] **DSL2 · [Named targets](docs/builds.md#register-multiple-targets).** Register typed providers
  for project targets, JS bundles, sites, suites, Python and uv. Reject ambiguous names. Provide
  `elideTargets --json` for discovery without executing lazy actions or exposing paths and flags.
- [x] **DSL3 · Evaluate Pkl interoperability.** The Java generator rejected schema union types.
  [Compare resolved classpaths](docs/builds.md#why-the-plugin-renders-selected-pkl-fields) and exercise the
  generated DSL with native imports, escaped metadata, optional fields, defaults and private workspaces.
- [ ] **PY1 · Python packaging.** Qualify wheel and sdist production when the runtime supports packaging.
  Include Python version, ABI and platform in artifact identity. Environment tests are covered by P1b.
- [x] **JS1 · JS and TypeScript bundles.** Verify ESM, CJS, IIFE, libraries, declarations and maps. Cover
  named entries, obsolete chunks, failed imports, local input tracking, JVM resources and distributions.
- [x] **WEB1 · Static sites.** Generate a private Web.StaticSite manifest and publish only the rendered tree.
  Test parallel targets, offline builds, source deletion, cache relocation and reproducible archives.
- [x] **WEB2 · Serve local previews with correct URL prefixes.** Verify loopback binding and cancellation.
  Never deploy from assemble.

## Elide Cloud and observability

The [Cloud guide](docs/cloud.md) describes independent settings and project plugins. The
[loopback suite](scripts/verify-cloud.py) uses synthetic credentials with a CI fixture or the real Cloud CLI.
Production enrollment, tenant permissions and deployment behavior still need separate qualification.

- [x] **CL0a · Exercise Cloud failures in CI.** Check redaction, cache and telemetry outages, failed
  Maven receipts, interrupted uploads, invalid resume data and download integrity against local endpoints.
- [x] **CL0 · Confirm client protocols.** Use the Cloud CLI for Keris-backed cache access, leases,
  artifacts and telemetry. Follow the hosted pkg.st nomination and promotion contract for Maven.
- [x] **CL1 · Use Keris for the developer cache.** Delegate signing to the enrolled Cloud CLI.
  Keep SSH selection and enrollment outside Gradle. Support external build leases for other platforms.
- [ ] **CL1a · Qualify live enrollment.** Test an authorized Mac with an agent-held key, cancellation,
  account selection, revocation and renewal. Verify the supported CLI and helper release versions.
- [x] **CL2 · Scope leases.** Acquire on first use, coordinate renewal per client and revoke on close.
  Keep separate clients for cache, artifact readers and writers. Exercise offline replay and error redaction.
- [ ] **CL2a · Qualify CI identities.** Validate production machine permissions, parallel lease rotation,
  cross-tenant denial, least privilege and the log, scan, trace and configuration cache privacy audit.
- [x] **CL3 · Register an optional Gradle remote.** Default to reads, verify SHA-256 before extraction,
  report hits, misses and bytes. Cover corrupted entries, disabled pushes, relocation and offline replay.
  Leave Gradle 7.4.2 on its local cache.
- [x] **CL3b · Add a [loopback benchmark](benchmarks/README.md#cloud-cache-comparison).** Verify disabled,
  local and CLI-backed restore outcomes with a warmup and repeated timings.
- [ ] **CL3a · Benchmark deployed remote caching.** Compare disabled, local and real remote caches.
  Exercise proxies, timeout handling and large entries. Measure overhead before adding estimated time saved.
- [x] **CL4 · Publish hosted Maven releases.** Stage maven-publish assets, preview the nomination,
  upload by digest and explicitly promote. Test the protocol and conflict handling locally.
- [ ] **CL4a · Qualify a disposable hosted repository.** Check signed release retries, independent promotion
  and a fresh private consumer. Snapshots are outside the current hosted service contract.
- [x] **CL5 · Transfer private build artifacts.** Upload provider-backed files and ZIPs with digest metadata,
  preview, retention, resumable parts and range downloads. Verify bytes before replacing local files.
- [ ] **CL5a · Verify hosted artifact policy.** Check expiry, duplicate handling, build provenance,
  authorized links and service-side access controls with disposable Cloud resources.
- [x] **OT2a · Export through Cloud.** Route the existing redacted OTLP payload through the CLI.
  Keep direct collectors supported independently. Verify authenticated delivery with a loopback receiver.
- [x] **OT1 · [Trace selected tasks](docs/tracing.md).** Provide an optional settings plugin using Gradle
  build events and OTLP/HTTP JSON. Capture task outcomes, cache restores, publishing categories, timings,
  sampling and incoming trace context. Export stays off by default and on Gradle versions below 7.6.
- [x] **OT2 · Verify local export and privacy.** Exercise a loopback collector, bounded retention, fresh traces
  on configuration cache hits, offline behavior, redaction, timeouts, end-of-build flush and collector failure.
- [x] **OT3 · Extend trace detail.** Opt into bounded command, Cloud cache and Maven request spans.
  Link a sampled upstream trace to existing scans only with an explicit HTTPS viewer. Measure loopback export.
