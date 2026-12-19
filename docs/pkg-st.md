# Route Gradle repositories through pkg.st

Use the settings plugin once per build. It routes Gradle Plugin Portal resolution to
[gradle.pkg.st](https://gradle.pkg.st) and Maven Central resolution to
`https://maven.pkg.st`. Both are available for plugins because plugin implementations
often depend on libraries published only to Central. Project dependencies and version catalogs use the
Maven mirror. Publishing destinations stay separate.

## Bootstrap the settings plugins

These APIs are under development. Replace `<plugin-version>` with a release containing the feature.
For local testing, add `includeBuild("/path/to/gradle")` inside `pluginManagement` and omit the plugin version.

Gradle resolves all settings plugins before applying them. Put the mirror URLs in the first block of
`settings.gradle.kts` to cover the settings plugins themselves. Include the filtered Elide repository
when using releases from Elide Maven.

```kotlin
pluginManagement {
    repositories {
        maven("https://maven.elide.dev") {
            content {
                includeGroup("dev.elide")
                includeGroup("dev.elide.gradle")
                includeGroup("dev.elide.settings")
                includeGroup("dev.elide.pkgst")
                includeGroup("dev.elide.reporting")
                includeGroup("dev.elide.tracing")
            }
        }
        maven("https://gradle.pkg.st")
        maven("https://maven.pkg.st")
    }
}

plugins {
    id("dev.elide.settings") version "<plugin-version>"
}

elide {
    pkgSt()
}
```

On Gradle 7.x use `configure<dev.elide.gradle.ElideSettingsExtension> { pkgSt() }`.
The existing settings plugin still provides runtime selection and its filtered Elide Maven repository.
Routing is opt-in. Calling `pkgSt()` more than once installs one policy.

For a build that only needs repository routing, keep the bootstrap block and replace the rest with
the standalone settings plugin. This leaves runtime selection and the project's plugins untouched.

```kotlin
plugins {
    id("dev.elide.pkgst") version "<plugin-version>"
}
```

## Control project repositories

Keep dependency repositories in `dependencyResolutionManagement.repositories` in settings. The default
Gradle policy lets a project's own repositories override settings, even if that project only adds one
local repository. For enforcement, opt into strict mode.

```kotlin
elide {
    pkgSt { strict = true }
}
```

With the standalone plugin use `pkgSt { strict = true }`. On Gradle 7.x use
`configure<dev.elide.gradle.PkgStSettings> { strict = true }` with that marker.
Both select Gradle's `RepositoriesMode.FAIL_ON_PROJECT_REPOS`. Without strict mode the plugin leaves the
existing mode intact. Gradle emits warnings for project declarations under `PREFER_SETTINGS`.

The legacy Elide installer adds a project-local Maven repository. To use strict mode, declare JVM
dependencies in Gradle and leave `install` off, or set `elide { maven = false }` if the installer also
serves other ecosystems. Remove any `elide.builder.maven.install.enable=true` override. To consume
Elide's generated Maven repository from the project, allow project repositories instead.

## Scope and troubleshooting

- Routing runs at the end of settings evaluation. Explicit public Maven repository URLs for the
  Plugin Portal, Maven Central and `repo1.maven.org/maven2` retain their names, order and content filters.
  Missing mirrors are appended once. Keep only one declaration per public endpoint unless you need distinct
  filters. Existing entries with separate filters are preserved.
- Use ordinary HTTPS URLs. Remove credentials and authentication from public repositories.
  Credentialed public endpoints are rejected. Keep private repositories separate and use content filters to
  restrict private groups to their own repositories. The mirrors are read-only and have no upstream fallback.
- Apply the policy independently to included builds and `buildSrc`. Legacy `buildscript.repositories`,
  project repositories, extra artifact URLs and Elide's own package resolver have their own configuration.
  Declare mirror URLs there explicitly if needed. Strict mode applies to Gradle project dependency repositories.
- For a missing plugin check the marker, implementation and transitive dependencies. A mirror cannot supply
  an unpublished artifact. Keep Gradle's dependency verification and lockfiles enabled. Warm the cache through
  the mirrors before using `--offline` because repository identity includes the URL.

See [pkg.st's quickstart](https://pkg.st/docs/quickstart.md),
[Gradle's Plugin Portal mirroring guide](https://plugins.gradle.org/docs/mirroring),
[repository precedence](https://docs.gradle.org/current/userguide/centralizing_repositories.html) and
[included builds](https://docs.gradle.org/current/userguide/composite_builds.html).
