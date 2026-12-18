# Python and uv

Use an Elide installation with the Python component and pytools available. The standard managed 1.7.0-rc.1
archive on macOS does not include these components. Prepare a developer-owned installation with
`elide setup python` and point `runtime.executable` at its launcher. The plugin never runs setup or alters an
installed runtime for you. See [Python packages](https://elide.help/docs/python-packages).

## Run a script against pinned dependencies

Given a reviewed `requirements.txt` with pinned versions and hashes, configure the project in `build.gradle.kts`.

```kotlin
plugins { id("dev.elide") }

elide {
    runtime { executable = layout.projectDirectory.file("tools/elide/bin/elide") }
    uvSync {
        entryFile.set(layout.projectDirectory.file("requirements.txt"))
        arguments.add("--require-hashes")
    }
    uvCheck { dependsOn("elideUvSync") }
    python {
        dependsOn("elideUvCheck")
        entryFile.set(layout.projectDirectory.file("src/example.py"))
        arguments.add("input.json")
    }
}
```

Run `./gradlew elidePython`. **Sync removes packages missing from the requirements file.** Elide selects the
nearest Python project and uses its own environment under `.dev/dependencies/pypi/`. Keep separate project
roots when independent environments are required. With Gradle offline, the plugin passes `--offline` to install,
compile and sync. Prepopulate the wheel cache or use local wheels first. A user program can still access the network.

| Task | Action |
| --- | --- |
| `elideUvCompile` | Resolve `requirements.in` and generate hashes in `build/elide/python/requirements.txt` |
| `elideUvSync` | Sync from the project’s `requirements.txt` unless `entryFile` is overridden |
| `elideUvCheck` | Check installed versions and wheel compatibility |
| `elideUvList`, `elideUvShow` | Inspect packages. Supply a package name to show in `arguments` |
| `elideUvFreeze` | Write the installed inventory to `build/reports/elide/python/freeze.txt` |
| `elideUvInstall`, `elideUvTool` | Explicit install or tool operation with user-supplied arguments |
| `elidePythonFormat` | Stage formatted Python files from `src/` for `elideCheckFormat` and `elideFormat` |
| `elidePython` | Run a Python script with its arguments |

For a disposable environment that follows the current resolution, wire compile to sync explicitly.

```kotlin
val resolved = tasks.named<dev.elide.gradle.ElideTool>("elideUvCompile")
elide { uvSync { entryFile.set(resolved.flatMap { it.outputFile }) } }
```

With `elideInstall` enabled you can also set `installer { ecosystems.add("pypi") }` in the Elide block.
Choose one owner for the environment. The native uv surface supports requirements-based operations. It does
not expose the full upstream uv project CLI or build wheels. Keep raw requirement exports private when using
local files or private indexes. Python and uv operations run on each request and stay out of the Gradle build cache.

To exercise an entirely local wheel, first build the plugin and warm the Python formatter. Then run
`ELIDE_INTEGRATION_EXECUTABLE=/path/to/elide python3 scripts/verify-python.py`. This creates a temporary
multi-project build with two versions of the same package and runs both environments in parallel.
It checks rejection of an incorrect hash, generation and replay of pinned files, package inventories, script
results, Ruff style selection, preview, apply, recheck and configuration cache reuse. The test uses local
wheels as inputs. It does not build a wheel or source distribution.
