# Elide test suites

Apply `dev.elide` and run `./gradlew elideTest` to run a suite once. The task uses the project's selected runtime.
The native fixture exercises Elide 1.7.0-rc.2. JavaScript and TypeScript tests using `node:test` work without an
Elide manifest. Try this file in the project root.

```js
// math.test.js
const { test } = require("node:test");
const assert = require("node:assert");
test("adds two values", () => assert.equal(20 + 22, 42));
```

Elide also runs JVM tests defined in an `elide.pkl` project. Use a dedicated module or working directory if Gradle
already runs the same JUnit tests. The plugin leaves Gradle's existing `test` task alone. To run both suites during
`check`, select the tests each should own. This example keeps JVM tests in Gradle and runs web tests with Elide.

```kotlin
import dev.elide.gradle.ElideTest
import java.time.Duration

plugins {
    java
    id("dev.elide")
}

val webTests = tasks.named<ElideTest>("elideTest") {
    paths.add("src/web")
    concurrency.set(2)
    bail.set(1)
    testTimeoutMillis.set(5_000)
    timeout.set(Duration.ofMinutes(3))
}

tasks.named("check") { dependsOn(webTests) }
```

Each additional task of type `ElideTest` inherits runtime selection and independent report locations. This
example expects `integration/elide.pkl` to declare a JVM test source set and the selected JUnit tests.

```kotlin
tasks.register<ElideTest>("integrationTests") {
    workingDirectory.set(layout.projectDirectory.dir("integration"))
    selectors.add("class:example.ParserTest")
    includeTags.add("integration")
    excludeTags.add("network")
}
```

Run `./gradlew integrationTests` to request that suite. The [Elide test guide](https://elide.help/docs/tooling-jvm-testing)
explains discovery, engine-specific filters and the TAP protocol.

| Property | Default and behavior |
| --- | --- |
| `paths` | Empty for automatic discovery. Path filters select JS/TS files and skip JVM tests. |
| `namePattern` | Optional regular expression applied to test names. |
| `where` | Optional JS filter using a CEL expression. |
| `selectors`, `includeTags`, `excludeTags` | Empty by default. JVM selectors accept class, method and package prefixes. |
| `bail` | Optional positive failure count to stop after. |
| `testTimeoutMillis` | Optional positive per-test budget. Gradle's `timeout` limits the entire task. |
| `concurrency` | One file or class at a time. A JUnit configuration may override this. |
| `failOnNoTests` | True. Set false to permit `1..0` when the process itself succeeded. |
| `coverage` | False. Enable to request structured coverage and line reports. |
| `minimumLineCoverage` | Optional ratio from 0 to 1. Setting it enables coverage. |
| `minimumBranchCoverage` | Optional ratio from 0 to 1. Requires at least one measured branch, even at zero. |

## Reports and failures

Reports default to `build/reports/elide/<task-name>/`. Use `webTests.flatMap { it.reportDirectory }` for a
downstream task input. Each task owns its report directories. Keep them separate from source directories.
On a compatible runtime, request [embedded reports](embedded-reports.md) alongside these files in one run.

| File | Contents |
| --- | --- |
| `results.tap` | The entire TAP 13 stdout stream, including metadata when supported. |
| `suites/` | Per-suite files written by Elide. |
| `stderr.log` | Bounded, redacted diagnostic text kept separate from TAP. |
| `TEST-<task-name>.xml` | JUnit XML with skips, TODOs, durations, output and failure details. |
| `html/index.html` | Gradle's HTML test report on Gradle 8.13 and newer. |

JUnit XML keeps a separate test case for each result. If names repeat in one suite, subsequent cases receive
a suffix such as `[2]` so CI systems can distinguish them. Raw TAP preserves the original labels.
Gradle 8.13+ receives individual test events after the CLI finishes. The adapter uses start IDs to associate
concurrent output with results, including duplicate names. Without metadata, output with ambiguous ownership stays
at the suite level. Native binary results are under `build/test-results/<task-name>/binary/`. Older Gradle versions
still get TAP and JUnit XML. Keep raw artifacts private if tests print sensitive data.

A nonzero exit, bailout, invalid plan, incomplete run or failed test fails the task. The XML includes runner failures
even when all completed tests passed. Cancellation may leave only the captured streams. The task runs on every
invocation since tests can interact with external state. Configuration cache reuse still works.

## Coverage

```kotlin
tasks.named<ElideTest>("elideTest") {
    minimumLineCoverage.set(0.80)
}
```

The task runs `elide test --coverage` with a fresh `ELIDE_COVERAGE_REPORT` destination. Inspect `coverage/coverage.json`,
`coverage/index.html` and `coverage/lcov.info`. The HTML shows measured lines and available branch totals.
LCOV uses 1 for a covered line and 0 for an uncovered line. Elide supplies no per-branch identities in this JSON,
so the LCOV export omits branch records. Missing source digests and unmeasured branches appear as unknown.

Coverage fails on a mismatched source digest, a missing or invalid report, an incomplete measurement or
an empty line set. Every engine with an executed test in the TAP metadata must have measured lines.
On 1.7.0-rc.1, a mixed JVM and JS run can return measurements for both engines with `complete: false`.
RC2 reports complete coverage in the mixed fixture. Both placements of the coverage flag now
produce the same JavaScript measurements. The task still rejects incomplete data and keeps the
available measurements for diagnosis. Plain TAP without engine
metadata only supports the whole-report checks. These checks cannot detect every omitted source. Review
the measured file list before using a threshold. Ordinary test runs leave coverage disabled.

## Fail-fast and cancellation

Set `bail` to 1 and `concurrency` to 1 to request a stop on the first failure.
Gradle uses bare `--bail` for this case because Elide 1.7.0 RC1 ignores `--bail=1` on JUnit.
RC2 accepts both spellings. The native tests verify both JavaScript and JUnit stop after the first failure.
Gradle preserves every reported failure in TAP and XML, including failures received after the requested limit.

A Gradle task timeout interrupts the runtime process. An interrupted test run can leave
partial streams. The next run clears the previous XML, suite and coverage outputs before
launching Elide. An interrupted command can be retried with the same configuration cache.
