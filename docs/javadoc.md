# Generate Java API documentation

The companion [Elide Doclet](https://github.com/elide-dev/doclet/tree/v0.8.0) renders a searchable site with
Markdown pages, `api.json`, `contracts.ndjson` and `llms.txt`. Gradle can use it in its standard `javadoc` and
`javadocJar` tasks. The separate `elideJavadoc` task runs Elide's CLI on the same source set.

## Use the companion plugin

Add the plugin marker and its dependency to the plugin repositories in `settings.gradle.kts`. If the build already
has a filtered Elide Maven repository, extend its content filter with both entries.

```kotlin
pluginManagement {
    repositories {
        maven("https://maven.elide.dev") {
            content {
                includeGroup("dev.elide.doclet")
                includeModule("dev.elide", "elide-doclet")
            }
        }
        maven("https://gradle.pkg.st")
        maven("https://maven.pkg.st")
    }
}
```

In `build.gradle.kts`, select JDK 21 for Javadoc. Compilation can use Java 17. Install Node.js or Bun for rendering.
The companion plugin works independently of the Elide compiler.

```kotlin
plugins {
    java
    id("dev.elide.doclet") version "0.8.0"
}

java { withJavadocJar() }

val documentationTool = javaToolchains.javadocToolFor {
    languageVersion.set(JavaLanguageVersion.of(21))
}
tasks.named<Javadoc>("javadoc") {
    javadocTool.set(documentationTool)
}
```

With this checkout's catalog imported as `elideLibs`, use `alias(elideLibs.plugins.elideDoclet)` for the plugin.
The library alias `elideLibs.elideDoclet` is the standalone JAR. These aliases first appear after 1.2.0.
The companion plugin provides its own doclet path. Add these settings to `gradle.properties` for the Elide theme
and stable signatures regardless of local Elide installations.

```properties
elideDoclet.theme=elide
elideDoclet.signatureFormatter=none
```

Run `./gradlew javadocJar` and open `build/docs/javadoc/index.html`. The Java component supplies the Javadoc
artifact to Maven publications declared with `from(components["java"])`. The companion plugin configures all
Gradle Javadoc tasks. Check its [supported options](https://github.com/elide-dev/doclet/blob/v0.8.0/docs/reference.md#standard-doclet-options)
before retaining existing presentation flags. Correct unresolved references and unsupported tags in source comments.

## Use the Elide CLI

Apply both `java` and `dev.elide` from this checkout. Run `./gradlew elideJavadoc`. The task uses the selected
Elide runtime, the main Java sources, their compile classpath and the Java release configured on `compileJava`.
If unset, the release follows Gradle's source compatibility, including the Java toolchain convention.
The selected Elide binary must support that release. Elide runs its own Javadoc implementation.

The default output is `build/docs/elideJavadoc/`. Keep this directory exclusive to the task. Gradle's `javadoc`
remains the producer for `javadocJar`. Neither documentation task depends on the other. The CLI uses the standard
doclet unless `dev.elide.doclet` is applied, in which case it reuses the companion's implementation JAR and
`elideDoclet.theme` (default `elide`). Use absolute paths for custom theme files. The CLI disables signature
formatting to make the result independent of any formatter found on PATH.

```kotlin
tasks.named<dev.elide.gradle.ElideJavadocTask>("elideJavadoc") {
    release.set(17)
    // Enable only in builds with network access.
    links.add("https://docs.oracle.com/en/java/javase/17/docs/api/")
}
```

To use another doclet, omit the companion plugin and supply the class and implementation classpath together.
It must support the Javadoc destination option `-d`.

```kotlin
tasks.named<dev.elide.gradle.ElideJavadocTask>("elideJavadoc") {
    doclet.set("com.example.ReferenceDoclet")
    docletPath.from(layout.projectDirectory.file("tools/reference-doclet.jar"))
}
```

Standard documentation uses `-notimestamp`, stages a complete site and syncs it to the destination after success.
Unchanged inputs allow up-to-date checks and build-cache reuse. Add files used by external snippets to
`additionalInputs` when outside the main Java roots. Custom doclets and network links run every time because
they can consult external state. Clear `links` for offline builds. The CLI receives individual source paths, so
extremely large argument lists can hit the OS limit. Use Gradle's `javadoc` task for those source sets.

## Verify this repository

Install JDK 17, JDK 21 and Node.js. Set `APIDOCS_JS_RUNTIME` to an absolute executable path to select Bun or
another Node installation. The build fingerprints the renderer executable and treats Javadoc warnings as failures.
With Python 3.11+ run

```sh
./gradlew :elide-gradle-plugin:jar :elide-gradle-plugin:javadocJar :elide-gradle-catalog:generateCatalogAsToml --configuration-cache --warning-mode=fail
python3 scripts/check-docs.py
```
