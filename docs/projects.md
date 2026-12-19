# Use an Elide project from Gradle

Apply `dev.elide` from this checkout to a project with an `elide.pkl`. The plugin uses the
[configured runtime](runtime-management.md). The examples below use Elide 1.7.0-rc.1.
The [runnable sample](../example-interop/build.gradle.kts) includes an Elide project from a subdirectory.

Try this from the repository root.

```sh
./gradlew -p example-interop elideProjectTasksTools --target=greet
./gradlew -p example-interop elideBuildTools.greet
./gradlew -p example-interop stageGreeting --configuration-cache
```

The plan shows `greet -> prepare`. The second command runs both Elide tasks. The third command also
requests `greet` through an artifact provider and copies its output to
`example-interop/build/greeting/message.txt`. The file contains `Hello from Elide!`.

## Address a build or a single task

```sh
./gradlew elideBuild
./gradlew elideBuild.compile
./gradlew elideBuild --target=deps --target=compile --workers=2
./gradlew elideProjectTasks --target=compile
```

`elideBuild` runs the default build or your configured selection. The second command addresses the
Elide `compile` group directly. The third requests two roots in **one** Elide invocation. The last command
prints the available addresses and plans `compile` without executing its tasks.

Gradle creates `elideBuild.<target>` on demand. You can use the address on the command line or call
`elide.target("compile")` in a build script. No discovery step is required. Elide validates names when
the target runs. Use a full Gradle path such as `:app:elideBuild.compile` to select just one Gradle module.

| Elide selection | Gradle address |
| --- | --- |
| A standalone task named `compile-java-main` | `elideBuild.compile-java-main` |
| Task `greet` of workspace member `web` | `elideBuild.web+greet` |
| Default build of included Elide project `tools` | `elideBuildTools` |
| Its task `greet` | `elideBuildTools.greet` |
| A workspace task inside that included project | `elideBuildTools.web+greet` |

Gradle uses colons for its own project paths. A plus in a task address represents Elide's workspace
colon. The listing percent-encodes special characters such as literal plus signs and spaces. Use the
original Elide name in the DSL and in `--target=web:greet`.

## Connect tasks and artifacts

The Kotlin DSL returns a `TaskProvider<ElideBuild>`. Multiple references to one target share the same
Gradle task. Call `target` while configuring the project and use its provider in downstream tasks.

```kotlin
val compileBackend = elide.target("backend:compile")
tasks.named("assemble") { dependsOn(compileBackend) }

val tools = elide.includeProject("tools") {
    directory.set(layout.projectDirectory.dir("tools"))
    workers.set(2)
    flags.put("profile", "production")
    importTargets()
}
val greeting = tools.target("greet") {
    artifacts.from(layout.projectDirectory.file("tools/build/message.txt"))
}
tasks.register<Sync>("stageGreeting") {
    from(greeting.map { it.artifacts })
    into(layout.buildDirectory.dir("greeting"))
}
```

In Groovy, use the same project and target names.

```groovy
def utilities = elide.includeProject('tools') {
    workers.set(2)
    flags.put('profile', 'production')
}
def greeting = utilities.target('greet') {
    artifacts.from(layout.projectDirectory.file('tools/build/message.txt'))
}
tasks.register('stageGreeting', Sync) {
    from(greeting.map { it.artifacts })
    into(layout.buildDirectory.dir('greeting'))
}
```

`includeProject("tools")` defaults to the `tools/` directory. Give each included project a unique lower
camel case name. The project and a [named build selection](builds.md#register-multiple-targets) share
the `elideBuildTools` name, so choose different names for them. `includeProject` registers tasks in the
current Gradle project. No settings changes are needed.

For the main Elide project, use `elide.manifest` to select the manifest and `mainProject` for settings
shared by the build, target tasks and reports. Configure just `elideBuild` with `build { ... }`.
A target address fixes its target. Use the general build task to change the selection.

```kotlin
elide {
    mainProject {
        flags.put("profile", "development")
        workers.set(2)
        useCache.set(true)
    }
    build {
        targets.addAll("deps", "compile")
    }
}
```

Elide owns the prerequisite graph. Each Gradle target launches one native build, which schedules
its own prerequisites. To share prerequisites across several roots, request them in a single build.
Separate Gradle target tasks can each run shared prerequisites. The plugin serializes operations for
one registered Elide project. Register each working directory once. Gradle can schedule distinct
projects concurrently. Gradle's `--offline` forwards `--offline` to builds. The plugin performs no implicit
installation. Run [installation](install.md) separately if required by the main project.

## Discover targets and plan work

| Command | What it does |
| --- | --- |
| `elideTargets --json` | Lists configured Gradle targets without invoking Elide |
| `elideInspect` | Runs the native human-readable `elide build --inspect` |
| `elideProjectTasks` | Lists native tasks with their Gradle paths and records supported option names in JSON |
| `elideProjectTasks --graph` | Adds the default plan with prerequisite edges, groups and driver operations |
| `elideProjectTasks --target=web:greet --json` | Prints the inventory and a targeted plan. Repeat `--target` for multiple roots |

To expose all discovered names in `tasks --all` and IDE task lists, opt in with `importTargets()` inside
`mainProject` or `includeProject`. Run `elideProjectTasks` (or `elideProjectTasksTools` in the example),
then refresh the Gradle project. Repeat after changing Elide tasks. The importer reads only the names
from the last local report. Changes invalidate Gradle's configuration cache. Missing reports are allowed
on clean checkouts. Direct addresses and explicit target providers always work without an inventory.
For a custom report location pass a `Provider<RegularFile>` to `importTargets`.

Discovery uses local `elide mcp --mode=stdio` with `build/inspect` and, when requested, `build/graph`.
It opens no HTTP listener. It checks page boundaries, edges and cycles before replacing the report.
The inventory omits internal Maven resolution phases. The plan retains them to preserve edges.
Gradle's `--dry-run` shows Gradle tasks only. Use `--graph` or `--target` on the inventory to see inside Elide.

**Use trusted projects.** Discovery evaluates the manifest and its build extensions. An extension can
write files or use the network during configuration, including during offline discovery. Elide's graph
query has no offline switch. Gradle sync, task registration and `importTargets()` never launch discovery.
The new queries disable automatic dotenv and Java properties file loading. Use explicit, non-secret flags
for reproducible plans. A native build can also observe its ambient environment.

### Read the JSON report

Use `./gradlew -q elideProjectTasks --json` for console output or read the task's `outputFile` in a
downstream task. Schema version 1 has the following fields.

| Field | Meaning |
| --- | --- |
| `schemaVersion` | Integer report version |
| `buildTask` | Fully qualified Gradle path of the default build task |
| `tasks` | Object keyed by native task name. Each entry has a Gradle `path` and sorted `options` without leading dashes. |
| `graph` | Present with `--graph` or `--target`. Includes the Elide project name, requested `targets`, driver operations in `prelude` and the planned `nodes`. |
| `graph.nodes` | Each node has a native `name`, `prerequisites` and `groups`. The list is sorted by name. Follow the edges to determine execution dependencies. |

## Pass build options

```sh
./gradlew elideBuild.deps --option=frozen
./gradlew elideBuild.test --option=select=class:example.UnitTest
./gradlew elideBuild.run --arg=--verbose --arg="two words"
./gradlew help --task elideBuild
```

`--option` accepts a switch or `name=value` after an explicit target. `--arg` passes one token after
Elide's `--` separator. Repeat either option in order. On `elideBuild`, repeated `--target` values
replace the configured roots. The task properties are `options`, `arguments` and `targets`.
Use `--workers=2` to limit nested concurrency, `--no-elide-cache` to disable Elide's cache,
`--release` for applicable Android builds and `--rote-facts` for JVM code indexing.
Target-specific switches depend on the selected Elide tasks.

## Consume project reports

The main project writes to `build/reports/elide/project/`. Project `tools` appends `Tools` to the task
names and writes to `build/reports/elide/project/tools/`. Each report task has an `outputFile` provider.

| Gradle task | File | Provider on `tools` |
| --- | --- | --- |
| `elideProjectTasks` | `tasks.json` | `tools.projectTasks` |
| `elideProjectInfo` | `info.json` | `tools.info` |
| `elideProjectAdvice` | `advice.md` | `tools.advice` |
| `elideProjectExport` | `export.json` | `tools.export` |
| `elideProjectPom` | `pom.xml` | `tools.pom` |
| `elideProjectIdea` | `intellij.json` | `tools.idea` |
| `elideProjectLock` | `lock.json` | `tools.lock` |
| `elideProjectSbom` | `sbom.json` | `tools.sbom` |

```kotlin
tasks.register<Copy>("stageElidePom") {
    from(tools.pom.flatMap { it.outputFile })
    into(layout.buildDirectory.dir("staged-metadata"))
}
```

Elide's POM and IDE exports are generated files. Neither publication nor IDE configuration changes
happen automatically. See [dependency insights](dependency-insights.md) for lock and SBOM semantics.
Keep reports private because they can include absolute paths, dependency metadata and project names.
Native builds and project queries run whenever requested. Gradle can still skip unchanged downstream
work. Each build's redacted progress stream goes to `build/reports/elide/<Gradle task name>/events.jsonl`.
