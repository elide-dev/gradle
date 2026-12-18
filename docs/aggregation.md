# Reports for a multi-project build

Use a dedicated reporting project to collect findings and test results. It needs only the
`dev.elide.reporting` plugin. Each contributing project applies `dev.elide`.
To package native Elide report trees with their assets, use the separate
[offline index](embedded-reports.md#configure-a-bundle) in a project applying `dev.elide`.
The plugins share the implementation artifact, so a build using the versioned `dev.elide.settings`
plugin can use both IDs without repeating the version.

```kotlin
// settings.gradle.kts, after the settings plugin setup
include(":app", ":lib", ":reports")
```

```kotlin
// reports/build.gradle.kts
plugins {
    id("dev.elide.reporting")
}

dependencies {
    add("elideCheckReports", project(":app"))
    add("elideCheckReports", project(":lib"))
    add("elideTestReports", project(":lib"))
}
```

```shell
./gradlew :reports:elideAggregateReports --parallel --configuration-cache --continue
```

This runs `elideAnalyze` in both modules and `elideTest` in `:lib` only. Dependencies are direct and
participation is explicit. The aggregate does not apply severity policies. Request the modules' `elideCheck`
tasks as well when CI should enforce their findings.

Open `reports/build/reports/elide/aggregate/index.html` for the module summary. The same directory holds
`check.sarif` and a `junit/` directory with one XML report for each selected default test suite. SARIF source
locations and fixes are relative to the build root, including when Gradle project names differ from directory
names. Keep the contributing projects under the same build root. Use the default project working directory for
analysis. Additional named test tasks and custom analysis tasks keep their own reports.

On Gradle 8.13 and newer, the built-in `TestReport` task can also combine the modules' binary test results.

```shell
./gradlew :reports:elideAggregateReports :reports:elideAggregateTestReport --continue
```

Open `reports/build/reports/elide/aggregate-tests/index.html` to drill into individual tests. Both tasks
consume the same test run. Use [Gradle's continue option](https://docs.gradle.org/current/userguide/test_report_aggregation_plugin.html)
to generate reports from failed tests. The build still fails. If a process cannot start or another failure
prevents production of a valid artifact, the corresponding aggregate may be unavailable. A previous build's
reports can remain on disk when an aggregate is skipped, so check task outcomes before uploading them.

The plugin selects artifacts through Gradle's verification category. The variants are
`elideFindingsElements`, `elideTestElements` and, where supported, `elideBinaryTestElements`.
They carry structured findings, portable XML and native Gradle test results respectively.
The portable aggregate supports local up-to-date checks. Its outputs may include private test data
and are excluded from the shared build cache.
