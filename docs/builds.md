# Configure Elide builds from Gradle

Use the [sample](../example-polyglot/build.gradle.kts) for a project without an `elide.pkl`. These tasks and DSL
blocks are in this checkout. They are not part of plugin 1.2.0. Apply `dev.elide` to each participating project.

## Bundle JavaScript and TypeScript

```kotlin
elide {
    bundle {
        entryFile.set(layout.projectDirectory.file("src/main.ts"))
        platform.set("browser")
        format.set("esm")
        sourceMap.set("external")
        library.set(true)
        types.set(true)
        external.add("react")
        defines.put("__MODE__", "\"production\"")
    }
}

tasks.named("assemble") { dependsOn("elideBundle") } // Requires base or java.
```

`elideBundle` runs the [entry-file bundler](https://elide.help/docs/tooling-web-bundle) directly. It writes to
`build/elide/bundle/` by default. Set `minify` explicitly to override the CLI's default. Set `types` for libraries.
Use `arguments.add("--name=MyLibrary")` for an IIFE library. String defines are JavaScript expressions and need
their own quotes. Install imported packages separately. Keep this output directory exclusive to the bundle. The plugin removes obsolete chunks
after a successful build. By default the task runs every time to discover transitive imports.

To package the output as JVM resources, use the task's file provider. Gradle infers the producer dependency.

```kotlin
val web = tasks.named<dev.elide.gradle.ElideBundle>("elideBundle")
tasks.named<ProcessResources>("processResources") {
    from(web.flatMap { it.bundleDirectory }) { into("public") }
}
```

## Render a static site

```kotlin
elide {
    site {
        sources.set(layout.projectDirectory.dir("website"))
        domain.set("example.com")
        prefix.set("/guide/")
        scripts.add("app.js")
        stylesheets.add("theme.css")
        rewriteLinks.set(true)
    }
}
```

Run `./gradlew elideSite --build-cache` and open `build/elide/site/index.html`. The default input is `src/site/`.
List script and stylesheet paths relative to that directory. Include only files intended for publication.
The task rejects symbolic links, stages the sources and generates a private
[Web.StaticSite](https://elide.help/docs/tooling-web-static-site) manifest. The CLI builds offline.
Only the rendered tree goes to the output. A project manifest is never created or overwritten. Use self-contained
assets. This task does not install npm dependencies, start a server or deploy anything.

## Build an existing Elide project

Run a single target with `./gradlew elideBuild.compile`. Use [project integration](projects.md) to
import a second project, plan a workspace build or wire an Elide task's output into a Gradle task.
Configure the default build task for a selection that should run in one invocation.

```kotlin
elide {
    build {
        targets.add("compile")
        workers.set(2)
        flags.put("profile", "production")
        useCache.set(true)
        artifacts.from(layout.projectDirectory.file(".dev/artifacts/app.jar"))
    }
}
```

Run `./gradlew elideProjectTasks` to see Gradle addresses. Replace the example artifact path with the actual file
your target produces. Omit `targets` to run the default graph. `elideBuild` runs in the selected manifest’s parent directory
unless you set `workingDirectory`. Gradle offline mode supplies `--offline`. `useCache` controls Elide's own cache.
Arbitrary nested builds always run because targets can change files unknown to Gradle. Avoid requesting the same
compilation or test suite through both build systems. `artifacts` is a file collection built by this task. A missing
declared file fails the build.

Structured task events go to `build/reports/elide/elideBuild/events.jsonl`. Keep the file private if task names
carry sensitive information. Use `elideDoctor` for runtime information or `elideRun`, `elideServe` and `elideDev`
for explicit development commands. The latter two are long-lived. Configure `arguments` as separate tokens on
the corresponding `ElideTool` task. Never put credentials in arguments or build flags.

For native reports alongside progress events, see [embedded reports](embedded-reports.md).
Use `--reports` and `--reports-dir` on the Gradle build task itself. These options are reserved by the plugin.

## Register multiple targets

Give a second task its own name and configuration. Each named block returns a typed Gradle `TaskProvider`.
Using an output provider as a downstream input schedules only the required producer. Run
`./gradlew elideTargets` or `./gradlew -q elideTargets --json` to list registered task names and model types
without executing configuration actions, resolving Elide or printing paths and flags. Use `elideInspect` to
query the actual build graph of an existing Elide project.

```kotlin
elide {
    site("docs") { prefix.set("/docs/") }
    site("help") { prefix.set("/help/") }
    build("server") {
        workingDirectory.set(layout.projectDirectory.dir("backend"))
        targets.add("compile")
    }
    test("frontend") { paths.add("src/web") }
}

tasks.register<Sync>("stageDocs") {
    val site = tasks.named<dev.elide.gradle.ElideStaticSite>("elideSiteDocs")
    from(site)
    into(layout.buildDirectory.dir("staged/docs"))
}
```

Use a lower camel case name such as `adminApp`. The name becomes the task suffix `AdminApp`. Duplicate
task names fail during configuration. Site names reserve `Zip` and `Preview` for companion tasks. Named tasks coexist
with the default tasks and have no implicit lifecycle dependencies.

| Declaration | Task | Convention |
| --- | --- | --- |
| `site("docs")` | `elideSiteDocs` | Reads `src/sites/docs/` and renders to `build/elide/sites/docs/` with a generated private manifest |
| `bundle("admin")` | `elideBundleAdmin` | Bundles the configured entry directly into `build/elide/bundles/admin/` |
| `build("server")` | `elideBuildServer` | Uses the selected project directory and writes its own progress file |
| `test("frontend")` | `elideTestFrontend` | Writes `build/reports/elide/elideTestFrontend/` and separate binary results |
| `python("docs")`, `uvCompile("docs")`, `uvSync("docs")`, `uvCheck("docs")` | `elidePythonDocs`, `elideUvCompileDocs`, `elideUvSyncDocs`, `elideUvCheckDocs` | [Python commands](python.md) run in the configured working directory. Compiled requirements go to `build/elide/python/docs/requirements.txt` |

Use separate working directories for independent Python environments and for Elide projects that could
mutate the same output. Named tasks represent independent actions. Connect them explicitly with output
providers or `dependsOn`. A named test suite needs its own aggregation wiring if required.

## How the DSL works

The [block list](../scripts/generate-dsl.py) generates lazy, typed actions over the default tasks. Kotlin and
Groovy share the same task properties. Configuring a block never schedules work. The generator runs only during
plugin development. Run `python3 scripts/generate-dsl.py` after changing the list. CI checks that the generated
Java is current. The only generated Pkl is the site manifest created during task execution.

Groovy example for `build.gradle`

```groovy
plugins { id 'dev.elide' }
elide {
    bundle {
        entryFile.set(file('src/web/main.ts'))
        platform.set('browser')
    }
    site {
        sources.set(layout.projectDirectory.dir('website'))
        domain.set('example.com')
    }
}
```

## Track imports and package a bundle

Each bundle needs a dedicated directory under the Gradle build directory. Elide writes to a temporary directory.
When bundling succeeds the plugin replaces its own files and removes obsolete chunks. A failed import leaves the
last successful bundle intact. If the destination contains unrecognized or edited files, move them aside or
choose an empty `bundleDirectory`. The plugin keeps its list of generated files outside the published tree in
the task's temporary directory.

By default every request runs the bundler because it discovers imports at execution time. For a self-contained
application where every dependency is under `src/web`, enable Gradle's local up-to-date checks explicitly.
This example uses Gradle's `distribution` plugin to package the output in both `distZip` and `distTar`.

```kotlin
val frontend = elide.bundle("frontend") {
    entryFile.set(layout.projectDirectory.file("src/web/app.ts"))
    platform.set("browser")
    bundleInputs.from(fileTree("src/web"))
    closedInputs.set(true)
}

distributions {
    named("main") {
        contents {
            from(frontend.flatMap { it.bundleDirectory }) { into("public") }
        }
    }
}
```

Include every transitive import, asset, package dependency and configuration file in `bundleInputs`. Use the
default when environment variables or other undeclared inputs can change the result. Bundles stay out of the
shared build cache. Gradle can still track and cache eligible consumers of the bundle.

## Archive rendered sites

Run `./gradlew elideSiteZip` to build the site and package its rendered files in
`build/distributions/elide-site.zip`. Each named site gets a separate archive. For example, `site("docs")`
provides `elideSiteDocsZip` and `build/distributions/elide-site-Docs.zip`. These are Gradle `Zip` tasks with
reproducible entry order and fixed timestamps. Use their `archiveFile` providers as inputs to other tasks.
Building an archive never starts a server or deploys the site.

## Preview a site locally

Run `./gradlew elideSitePreview --port=8081`. The default port is 8080. For a named site use
`./gradlew elideSiteDocsPreview --port=8081`. This builds the site and serves a private copy of its
rendered files under the configured prefix, such as `http://127.0.0.1:8081/docs/`. Only the loopback
interface is used. Stop with Ctrl+C. Restart after editing sources to publish the new local snapshot.
The preview task is independent of `assemble`, `check` and the ZIP task.

## Package a JVM library with a code index

Use `elideJvmJar` for a standalone library, or register named libraries. The task stages
`java/**/*.java` and `kotlin/**/*.kt` under a private source root, renders a small Pkl manifest at
execution time and invokes `elide build --offline --no-cache`. It leaves the checkout's manifest
alone. For Kotlin, make the runtime's standard library dependencies available offline first.

```kotlin
val coreLibrary = elide.jvmJar("core") {
    sources.set(layout.projectDirectory.dir("src/main"))
    groupId.set("org.example")
    projectVersion.set("1.0.0")
    summary.set("Shared JVM library")
    roteFacts.set(true)
}
tasks.register<Copy>("stageCoreLibrary") {
    from(coreLibrary.flatMap { it.archiveFile })
    into(layout.buildDirectory.dir("stage/core"))
}
```

Run `./gradlew stageCoreLibrary`. The provider schedules `elideJvmJarCore`. Its archive defaults
to `build/elide/jvm/elideJvmJarCore/core.jar`. Set `artifactId` to change the base name.
Rote facts require a Maven group and appear in `META-INF/indexes/org.example/core/rote-facts.bin`.
The task checks for classes and the requested index before replacing the archive. Gradle can skip
unchanged builds. Build cache storage stays disabled until relocation of compiler metadata is proven.
For external dependencies, resources, custom source sets or packaging rules, use a full Elide project
or Gradle's Java plugin.

### Why the plugin renders selected Pkl fields

The 1.7.0 RC1 schema at runtime revision `6468be89` defines the project in
`protocol/manifest/project.pkl`. An isolated evaluation with `org.pkl-lang:pkl-codegen-java:0.31.0`
stopped on unsupported union types. The generator resolved 25,728,074 bytes of JARs.
Resolving `org.pkl-lang:pkl-config-java:0.31.0` separately required 19,393,613 bytes including
transitive dependencies. These sizes measure resolved archives, not Gradle startup time.

The generated Kotlin and Groovy blocks configure task properties directly. Only the runtime
evaluates Pkl. Each renderer owns the module imports and field names. The JVM task omits
absent optional fields, quotes metadata and escapes backslashes before Elide can interpret
interpolation. The site renderer accepts existing relative asset paths. The native tests
exercise the installed schema, including the resulting archive and generated site.
