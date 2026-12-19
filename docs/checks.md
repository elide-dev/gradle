# Checks and formatting

With `dev.elide` applied, run `./gradlew elideCheck --configuration-cache` and open
`build/reports/elide/check/index.html`. The plugin writes reports before it enforces the
failure threshold. Unified checks require Elide 1.7 and have been tested with `1.7.0-rc.1`.
Elide 1.6 lacks the required check interface.

| Task | Result under `build/reports/elide/` |
| --- | --- |
| `elideAnalyze` | Runs `elide check --format=json` and writes `elideAnalyze/findings.json` (version 1). |
| `elideCheckReport` | Runs analysis and renders `check/index.html`, `check/check.md` and `check/check.sarif` (SARIF 2.1.0). |
| `elideCheck` | Generates those reports, logs new findings and applies the verification policy. |

Use `elideCheckReport` to collect findings without enforcing a threshold. SARIF keeps one
run per tool, including clean runs, and preserves native rule IDs and suggested fixes.
Columns count Unicode code points starting at one. Fixes use zero-based UTF-8 byte
offsets and lengths. Paths are project-relative and omit the native report's absolute
checkout URI. [Multi-project reports](aggregation.md) use build-root-relative paths.
For native HTML, Markdown or SARIF from the same analysis, configure [embedded reports](embedded-reports.md)
on `elideAnalyze`. The verification policy still runs in `elideCheck`.

## Choose what to check

By default, analysis checks `src/` with Elide's default languages and passes. This Kotlin DSL
example restricts analysis to web linting and adds both linting and formatting to Gradle's
`check` lifecycle task in a project with the `java` or `base` plugin.

```kotlin
elide {
    checks {
        sources.setFrom(layout.projectDirectory.dir("src/web"))
        languages.set(listOf("javascript", "typescript"))
        checks.set(listOf("lint"))
    }
    verification {
        failOn.set("warning")
    }
}

tasks.named("check") { dependsOn("elideCheck", "elideCheckFormat") }
```

Use `sources.from(...)` to add to the defaults. Keep sources under the project directory.
Missing paths are skipped, so an empty selection produces an empty report. The `checks`
and `languages` lists map to `--only` and `--lang`. Passes include `fmt`, `lint` and `types`.
Languages are `javascript`, `typescript`, `python`, `java` and `kotlin`. Availability depends
on the language and installed tools. Review the log for skipped tools.

## Decide what fails the build

`failOn` defaults to `"error"`. Choose `"warning"` to fail on warnings and errors, or
`"never"` to report findings without failing on them. Invalid reports and tool failures
still fail the build. Analysis accepts exit code 1 only with valid findings.

To accept existing findings, review the JSON from `elideAnalyze`, copy it to
`config/elide-baseline.json`, then configure the baseline.

```kotlin
elide {
    verification {
        baseline.set(layout.projectDirectory.file("config/elide-baseline.json"))
    }
}
```

Verification skips findings matching the baseline by path, line, column, severity, tool,
rule and message. Moving a line can make a finding new again. All findings remain in the
reports. Gradle 8.13 and newer also receive new findings through the Problems API with
rule IDs, locations and any available help. Earlier versions use the task log.

## Check Java against Gradle dependencies

The Java plugin adds `elideAnalyze<SourceSet>Jvm` and `elideCheck<SourceSet>Jvm` for each
source set. Run `./gradlew elideCheckMainJvm elideCheckTestJvm` to use `jvmcheck -- --no-project`
with Gradle's Java sources, compile classpath and configured Java release, if present.
Each analysis writes its own JSON, for example
`build/reports/elide/elideAnalyzeMainJvm/findings.json`. These tasks run independently
of the default analysis and report renderer. Configure their policies separately.

```kotlin
tasks.named<dev.elide.gradle.ElideCheck>("elideCheckMainJvm") {
    failOn.set("warning")
}
```

## Format and fix sources

`./gradlew elideCheckFormat --diff` prints a unified diff and fails if formatting is
required. It leaves the source files unchanged. `./gradlew elideFormat --diff` prints
the changes and applies them. Omit `--diff` to keep source text out of the preview log.

Previews include three lines of context. They shorten long lines, limit output to about
8,000 characters per file and 32,000 per task, and skip files over 256 KiB or 8,192 lines.
Comparison and formatting always use the complete files.

The stages scan `src/` independently of the analysis filters. They exclude `generated`,
`build`, `node_modules`, `.dev` and `.venv` directories. Formatted copies go under
`build/elide/formatted/`.

| Stage | Sources | Build cache |
| --- | --- | --- |
| `elideJavaFormat` | Java | Eligible |
| `elideKtfmt` | Kotlin and Kotlin scripts | Eligible |
| `elideWebFormat` | JavaScript and TypeScript, including JSX and TSX | Disabled |
| `elidePythonFormat` | Python and stub files | Disabled |

Web and Python stages use Elide's unified formatter and rerun because optional tools
and configuration can change outside Gradle. They stage configuration such as
`.oxfmtrc.json`, `.editorconfig`, `pyproject.toml` and `ruff.toml` alongside the sources.
Python formatting requires an Elide installation with Python tooling. Java and Kotlin
accept selected style flags.

```kotlin
tasks.named<dev.elide.gradle.ElideFormatTask>("elideKtfmt") {
    arguments.set(listOf("--kotlinlang-style"))
}
```

`elideFix` runs `elide check --fix src` in place. `elideFixUnsafe` also enables
`--fix-unsafe`, which can change behavior. Both target `src` independently of the
analysis filters and baseline. Review the changes and rerun `elideCheck`.

## Cache and privacy

Report rendering is cacheable. Verification replays the current policy even when Gradle
restores findings. Analysis reruns by default because Elide can discover extra inputs.
Enable `closedInputs.set(true)` in `checks` only when Gradle tracks every input, including
imports, tool configuration and dependencies. Add missing files with
`configurationFiles.from(...)`. This opts into up-to-date checks and build caching,
independently of Gradle's configuration cache. Analysis rejects JSON containing the
checkout path when this option is enabled.

Reports, baselines and logs can contain private diagnostics or suggested source edits.
The formatter cache contains source copies, and `--diff` prints source text. Restrict
access to shared caches, logs and uploaded reports accordingly.
