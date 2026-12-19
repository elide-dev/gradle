# Elide Cloud for Gradle

Choose the integrations independently. These plugins are available in the [development checkout](compatibility.md).
The default `dev.elide` plugin leaves Cloud disconnected. None of the Cloud plugins require an Elide runtime
or an `elide.pkl`. The examples use the repository wrapper and a local included build.

| Goal | Apply | Authentication |
| --- | --- | --- |
| Restore or store Gradle task outputs | `dev.elide.cloud.cache` in settings | Enrolled Keris device, existing build lease, or scoped project lease |
| Upload a file, archive or report and download it later | `dev.elide.cloud` in a project | Existing build lease or scoped project lease |
| Nominate a private Maven release | `dev.elide.cloud` in a project | Hosted Maven access token |
| Export OTLP task timings | `dev.elide.tracing` in settings | Cloud access token or your own collector |

## Authenticate

Use an `elide-cloud` CLI that provides `cache gradle-get`, `build lease`, `uploads create` and
`telemetry traces`. Check the installed commands with `elide-cloud schema`. The cache, artifact and
Cloud trace adapters start the CLI only when needed. Specify its executable by absolute path if your IDE
doesn't inherit the terminal's PATH. Use trusted executables and check the CLI's service endpoint overrides
before providing credentials.

For a private developer cache on a supported Mac, install the [Keris helper](https://github.com/elide-dev/keris)
and run the following once in your terminal. The current device enrollment flow requires macOS 26,
a Secure Enclave, the macOS 26 Swift toolchain, a linked GitHub account and a Keris-enabled organization.

```sh
elide-cloud auth enroll
```

The CLI can discover your GitHub login and SSH agent. To choose a specific agent-held key use
`elide-cloud auth enroll --github LOGIN --ssh-key ~/.ssh/id_ed25519.pub`. SSH authorizes device
enrollment. Each private cache request uses a fresh device signature. Gradle never prompts for enrollment
or reads private keys. Re-enroll after device expiry. The CLI's separate `auth ssh` profile alone
doesn't authorize cache operations.

For other platforms and CI, inject a short-lived `ELIDE_CLOUD_BUILD_LEASE` into the trusted build
environment. It takes precedence over a saved device. Alternatively set `project` on the cache or
artifact integration to acquire leases using `ELIDE_CLOUD_ACCESS_TOKEN`. The two integrations select
their project independently. Private user sharing is the default. Machine identities need
`organization = true` on the cache or `organization.set(true)` in `elideCloud`. Organization sharing
allows organization-wide reads. Request `build:read` for readers and add `build:write` only for trusted
producers. The server enforces membership and write grants.

Each cache service reuses its own lease. Publication tasks share clients within a Gradle project,
separated by read and write permissions. Automatically acquired leases renew near expiry and are
revoked on close where possible. Supply a fresh external lease yourself if it expires. Keep credentials
out of Gradle properties, arguments and build scripts. Only run trusted build logic with credentials.

## Configure the remote build cache

In `settings.gradle.kts`, apply the settings plugin and explicitly choose the remote. Applying the
plugin alone only registers the cache type. Keep your own local cache policy. Gradle supports one remote
cache, so select the one you want for each build.

```kotlin
pluginManagement {
    includeBuild("/absolute/path/to/gradle")
}
plugins {
    id("dev.elide.cloud.cache")
    id("dev.elide.tracing")
}

buildCache {
    remote<dev.elide.gradle.ElideCloudCache> {
        isPush = false
        // For automatic leases, set project = "my-project".
    }
}

elideTracing {
    enabled.set(providers.gradleProperty("cloudTrace").map { it == "true" }.orElse(false))
    cloudExecutable.set("elide-cloud")
    timeoutMillis.set(3000)
}
```

Run `./gradlew clean build --build-cache --configuration-cache --info`. Use `isPush = true` only
in a trusted producer build. Cache keys come directly from Gradle. A download must match the service's
SHA-256 ETag before Gradle reads it. Entries over 16 MiB skip upload. A missing key is a cache miss.
An unavailable CLI, denied request or digest failure disables this remote for the rest of the invocation.
Look for hit, miss and byte counts at `--info`. Gradle 7.4.2 loses custom cache registrations on
configuration cache replay, so it keeps local caching only. The earliest tested Cloud remote is 7.5.1.
Offline builds skip remote operations.

The optional tracing block uses the Cloud CLI's access token. Omit the tracing plugin and block if
you don't need it. Pass `-PcloudTrace=true` to export a trace. Select either `cloudExecutable` or
a direct collector `endpoint`. See [tracing](tracing.md) for data fields, limits and sampling.

## Publish a file or a report

The following `build.gradle.kts` also stages a Maven release for the next example. Omit `maven-publish`
and its configuration for file transfers alone.

```kotlin
plugins {
    id("dev.elide.cloud")
    `java-library`
    `maven-publish`
}

group = "org.example"
version = "1.0"
elideCloud {
    buildId.set(providers.gradleProperty("cloudBuildId"))
}
tasks.named<dev.elide.gradle.ElideCloudUpload>("elideCloudUpload") {
    source.set(tasks.jar.flatMap { it.archiveFile })
}
tasks.named<dev.elide.gradle.ElideCloudDownload>("elideCloudDownload") {
    filename.set("${project.name}-${project.version}.jar")
    destination.set(layout.buildDirectory.file("retrieved/library.jar"))
}
```

Use a fresh build ID for each immutable artifact set. Previewing computes the digest and runs the
producer. The preview itself makes no upload. Use `--offline` to suppress other Cloud integrations too.

```sh
./gradlew elideCloudUpload -PcloudBuildId=build-42 --preview --offline
./gradlew elideCloudUpload -PcloudBuildId=build-42
./gradlew elideCloudDownload -PcloudBuildId=build-42
```

Register more tasks of the same types for distinct files. Set `kind.set("report")` on both ends for
reports. To publish a directory, use a Gradle ZIP task as the file producer. For example, in a project
also applying `dev.elide`, archive the [offline report index](embedded-reports.md) with
`from(tasks.named<dev.elide.gradle.ElideReportIndex>("elideReportIndex").flatMap { it.destinationDirectory })`.
Review source excerpts, logs and test data before sharing. The plugin never requests public visibility.

The plugin verifies the remote digest after upload and before replacing any downloaded file. Set
`sha256` on the download task to pin an independent digest. Set `retainUntil` on uploads to a Unix
timestamp in milliseconds for a retention deadline, or leave service defaults in effect.
Files above 16 MiB use resumable sessions up to 256 MiB. Retry the same task without cleaning to
reuse verified parts. Sessions expire after 24 hours. If expired, clean the build directory and
choose a new build ID. Large downloads use range requests and verify the assembled file.

## Stage and nominate a Maven release

The hosted service accepts one immutable release version at a time. Use a clean version directory.
Gradle generates the POM, module metadata, archives and checksums. If signing is configured on the
publication, its detached signatures are uploaded with the other files.

```kotlin
java {
    withSourcesJar()
    withJavadocJar()
}
publishing {
    publications {
        create<MavenPublication>("library") { from(components["java"]) }
    }
    repositories {
        maven {
            name = "CloudStage"
            url = uri(layout.buildDirectory.dir("cloud/stage"))
        }
    }
}
tasks.named<dev.elide.gradle.ElideCloudMaven>("elideCloudMaven") {
    dependsOn("publishLibraryPublicationToCloudStageRepository")
    repository.set("my-releases")
    groupId.set("org.example")
    artifactId.set(project.name)
    releaseVersion.set("1.0")
    assets.set(layout.buildDirectory.dir("cloud/stage/org/example/${project.name}/1.0"))
}
```

Run `./gradlew elideCloudMaven --preview --offline` to inspect the exact asset manifest. For a real
nomination provide a scoped `ELIDE_MAVEN_ACCESS_TOKEN` through your CI environment and run
`./gradlew elideCloudMaven`. The task logs the nomination ID. Add `--promote` only when the same
identity may also promote this candidate. Alternatively keep promotion in a separate approved job.
A conflict stops publication. The service accepts up to 64 assets with a 64 KiB manifest. Snapshots,
public releases and Maven Central synchronization are outside this hosted release workflow.
