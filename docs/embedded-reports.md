# Embedded Elide reports

Use one invocation for Gradle's machine-readable results and Elide's own HTML or interchange files.
This development feature requires Elide support for `--reports` and `--reports-dir` on the selected command.
Neither the pinned Elide `1.7.0-rc.1` nor `1.7.0-rc.2+f309c39e` supports the flags.
Leave the selection unset on both releases, including when you want no embedded reports. The plugin tests use a
fixture until a compatible runtime is available for [qualification](testing.md#embedded-report-smoke-test).

## Try one task

With a compatible executable configured in [runtime management](runtime-management.md), run any one of these.

```sh
./gradlew elideTest --reports=html,junit
./gradlew elideAnalyze --reports=html,markdown,sarif --reports-dir=build/reports/native-check
./gradlew elideBuild --reports=all
```

The default directory is `build/reports/elide/embedded/<task-name>/`. Relative overrides resolve from the
Gradle project, even for a task that runs in another working directory. Setting a directory alone leaves
report generation unconfigured. Choose a separate, empty directory for each task.

| Task | Formats | Existing data from the same invocation |
| --- | --- | --- |
| `elideTest` and named test suites | `html`, `markdown`, `junit`, `lcov` | TAP, Gradle test results and optional coverage JSON |
| `elideAnalyze` | `html`, `markdown`, `sarif` | Findings JSON used by `elideCheckReport` and `elideCheck` |
| `elideBuild` and named targets | `all` or a selection for the target | JSON progress events |

Run `./gradlew help --task elideTest` to see the available task options without invoking Elide.
Use `--reports=none` to explicitly suppress native reports on a compatible runtime. Gradle's own results
remain available. Leaving the selection unset passes neither flag. The runtime controls its own defaults.
An unsupported flag fails the task without a retry, so the plugin never repeats the workload to get a report.

## Configure a bundle

In a project applying `dev.elide`, select each format and each producer separately.

```kotlin
val analysis = tasks.named<dev.elide.gradle.ElideAnalysis>("elideAnalyze")
val suite = tasks.named<dev.elide.gradle.ElideTest>("elideTest")

elide {
    checks {
        reports {
            html.required.set(true)
            sarif.required.set(true)
        }
    }
    test {
        coverage.set(true)
        reports {
            html.required.set(true)
            markdown.required.set(true)
            junitXml.required.set(true)
            lcov.required.set(true)
        }
    }
    build { reports { all() } }
    reportIndex {
        from(analysis)
        from(suite)
    }
}
```

Run `./gradlew elideReportIndex` to schedule the analysis and suite. The configured build stays idle.
Open `build/reports/elide/index/index.html`. Copy the entire `index/` directory to keep the linked reports
and their assets together. Each source directory needs a distinct final name. The index includes only
explicitly selected sources. The index skips producers with no selected formats. For another
consumer, use `suite.flatMap { it.embeddedReportDirectory }`
as a task input to carry the producer dependency. This provider is absent when reports are disabled.

For a single check report in Groovy, use a comma-separated selection.

```groovy
def nativeAnalysis = tasks.named('elideAnalyze')
elide {
    checks {
        reports {
            formats.set('html,sarif')
            outputDirectory.set(layout.buildDirectory.dir('reports/native-check'))
        }
    }
    reportIndex { from(nativeAnalysis) }
}
```

`formats.set(...)`, `all()` and `none()` replace the individual switches. The task option `--reports`
overrides the configured selection. Requesting reports does not enable instrumentation. Enable
[coverage](testing-elide.md) before requesting LCOV. Use `checks` to configure the analysis that feeds
[verification](checks.md). JVM-only checks and build graph inspection do not accept report selections.

## Failures, sharing and reuse

- A runtime can supply a version 1 `reports.json` with relative paths. The plugin validates listed files,
  completeness and requested formats. Without a manifest it checks for a nonempty report tree and the
  index lists the files. Keep the original task outcome when interpreting partial results.
- A failed workload can leave useful reports. Archive its own directory directly. A failed producer can
  prevent the index task from running, leaving an older bundle on disk. Check task outcomes before uploading.
- Keep the report tree separate from sources and other outputs. Before refreshing it, the plugin checks
  file digests against `build/elide/report-state/` and rejects edits, unrelated files and symlinks.
  Save local edits elsewhere before cleaning. If you change the destination, remove old outputs separately.
- Reports can contain source text, paths and logs. Test and build tasks run each time, and the index stays
  out of the build cache. For analysis, declare all inputs and set `closedInputs.set(true)` to enable local
  reuse. Also set `cacheEmbeddedReports.set(true)` only after checking that the tree is relocatable and
  appropriate for everyone with access to the cache. Gradle still evaluates the current verification policy.
- For cross-project SARIF and JUnit results, use [report aggregation](aggregation.md). It works on RC1.
