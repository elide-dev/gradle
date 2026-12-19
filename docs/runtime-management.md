# Runtime management

Apply `dev.elide.settings` once to share runtime conventions. Apply `dev.elide` to each participating
project. The project plugin also works on its own with the defaults below.

Applying the plugin registers tasks and providers. A command such as `./gradlew help` needs no runtime
probe or download. Tasks that use Elide request `prepareElideRuntime` automatically. You can also run
`./gradlew prepareElideRuntime` explicitly to prepare a managed installation. The plugin leaves
`JAVA_HOME` untouched.

## Modes and precedence

| Mode | Selection order | Managed preparation |
| --- | --- | --- |
| `AUTO` (default) | Explicit executable, compatible executable on `PATH`, managed runtime | Downloads on a managed cache miss unless offline |
| `PATH` | Explicit executable, compatible executable on `PATH` | Skipped. Fails if neither source is usable. |
| `MANAGED` | Configured version for this platform | Downloads on a cache miss unless offline |

### Set a build-wide default

Follow the [published installation guide](../README.md#installation) or use the
[development checkout](compatibility.md#published-plugin-and-development-checkout). In
`settings.gradle.kts`, configure the runtime after applying `dev.elide.settings`. The runtime version
is independent of the Gradle plugin version. The current default is `1.7.0-rc.1`.

```kotlin
elide {
    runtime {
        mode = dev.elide.gradle.ElideRuntimeMode.MANAGED
        version = "1.7.0-rc.1"
    }
}
```

For Gradle 7.x Kotlin settings scripts, replace the outer `elide {` with
`configure<dev.elide.gradle.ElideSettingsExtension> {`. In this checkout the settings plugin's
[`pkgSt()` option](pkg-st.md) routes Gradle plugin and library repositories. Managed runtime downloads
use GitHub Releases independently.

To read the runtime version from the `[versions]` section of `gradle/libs.versions.toml`, replace the
`version` assignment with `versionFrom("libs", "elide")`. Choose either a direct version or a catalog
entry. Managed provisioning requires a concrete version. Ranges, `latest.release` and wildcards such
as `1.7.+` cannot identify a release archive.

### Override a single project

In a project's `build.gradle.kts`, set the runtime properties that differ from the settings convention.
For a local installation, configure both the mode and executable. A project inheriting `MANAGED`
ignores explicit executables and `PATH`.

```kotlin
elide {
    runtime {
        mode = dev.elide.gradle.ElideRuntimeMode.PATH
        executable = layout.projectDirectory.file("tools/elide")
    }
}
```

On Windows use the corresponding path to `elide.exe`. The deprecated `resolveElideFromPath` switch
overrides `runtime.mode` when explicitly set. Remove it when migrating. Its `true` value selects
`PATH` and `false` selects `MANAGED`.

### How local selection works

An explicit `runtime.executable` must be a regular file with execute permission on Unix, or a regular
file on Windows. A usable explicit executable bypasses version probing. For an unusable path the
plugin warns and continues with the next source allowed by the mode.

The plugin searches `PATH` in directory order for `elide` on Unix or `elide.exe` on Windows.
With a concrete semantic `runtime.version`, it probes candidates with `--version` until one meets
that minimum. An unreadable or older candidate is skipped. If all candidates fail, `AUTO` falls
back to managed preparation and `PATH` fails with a diagnostic.

Probes run when Gradle first needs the executable, which can happen while calculating the task graph.
Gradle tracks probe results as configuration cache inputs and can recheck them on reuse. The comparison
ignores build metadata, so `1.7.0-rc.1+6468be89` meets `1.7.0-rc.1`. A final release sorts after its
numbered release candidates. Choose `MANAGED` to pin the exact distribution.

If a configured version cannot be parsed as a semantic version, the plugin warns and skips the
`PATH` version check. In `PATH` mode only, an unavailable catalog or alias also skips this check.
Use `--info` for the reason.

## Managed release assets

The plugin downloads from GitHub Releases using this URL pattern.

```text
https://github.com/elide-dev/elide/releases/download/<tag>/<asset>
```

Release and release candidate tags have a leading `v`, so `1.7.0-rc.1` uses `v1.7.0-rc.1`.
The plugin keeps an existing `v` prefix and uses nightly tags such as `1.5.1+20260903` as written.

The pinned [1.7.0-rc.1 release](https://github.com/elide-dev/elide/releases/tag/v1.7.0-rc.1)
publishes these managed assets.

| Platform | Archive | Executable in archive |
| --- | --- | --- |
| Linux amd64 | `elide.linux-amd64.tgz` | `bin/elide` |
| Linux arm64 | `elide.linux-arm64.tgz` | `bin/elide` |
| macOS arm64 | `elide.macos-arm64.tgz` | `bin/elide` |
| Windows amd64 | `elide.windows-amd64.zip` | `bin/elide.exe` |

The plugin recognizes Intel macOS, but this release has no macOS amd64 archive. Use `PATH` with
a compatible installation or set `runtime.executable` in `PATH` or `AUTO` mode. Platform detection
precedes runtime selection. Unsupported hosts, including Windows arm64, fail before local lookup.

The downloader fetches the adjacent `.sha256` file, checks the archive against its digest and
inspects the archive before extraction. It rejects absolute paths, drive-qualified paths,
`..` segments and hard links. Unix distributions include a small set of recognized LLVM and SVM
symbolic links. The installer copies their known targets as ordinary files or directories and
rejects other symbolic links.

Preparation extracts into a unique staging directory beside the final cache entry, checks the
executable, sets Unix permissions, writes `.complete` and promotes the prepared directory under
a platform lock. A failed download or extraction cannot publish a completed entry.

## Cache layout and reuse

Managed installations are shared in Gradle User Home. They are separate from Gradle's build cache
and the [project dependency repository](install.md) in `.dev/dependencies/m2`.

```text
<GRADLE_USER_HOME>/caches/dev.elide/runtimes/<version>/<platform>/
<GRADLE_USER_HOME>/caches/dev.elide/runtimes/<version>/<platform>.lock
```

For example, the pinned Linux amd64 executable lives at the following path.

```text
<GRADLE_USER_HOME>/caches/dev.elide/runtimes/1.7.0-rc.1/linux-amd64/bin/elide
```

The `.complete` marker contains the verified archive digest. Reuse checks for a parseable marker and
the expected regular executable. On Unix the task can repair a lost execute bit under the platform
lock, including offline. Reuse does not rehash the extracted distribution.

Allow space for both the downloaded archive and the expanded runtime during preparation.
The extracted 1.7.0-rc.1 macOS arm64 installation takes approximately 1.5 GiB. Sizes vary by platform
and release. Each version, platform and Gradle User Home has its own copy. The repository's managed
smoke tests use isolated Gradle homes in temporary directories, so check the space available there too.

To force a fresh download, stop builds using the cache and remove only the exact version/platform
directory. Leave the sibling lock file in place. Deleting a project's `.dev` directory has no effect
on the managed runtime.

## Offline builds and network guarantees

The checkout reads Gradle's offline flag again during task execution. On Gradle 7.4 and 7.5 this matters
when an online build and an offline build share a configuration cache entry. A task's `offline` property
can request stricter behavior. Setting it to false cannot override `--offline`. This covers the plugin's
own resolution and supported CLI flags. Programs and tests you run can still issue network requests.

Before going offline, use `MANAGED` and run `./gradlew prepareElideRuntime` in a connected build.
Then run `./gradlew prepareElideRuntime --offline` with the same version, platform and Gradle User Home
to verify reuse. A cache miss reports the requested version and directory.

```text
Elide runtime version <version> is not cached at <GRADLE_USER_HOME>/caches/dev.elide/runtimes/<version>/<platform>
```

With a local installation, choose `PATH` to prevent managed archive and checksum downloads. If
`AUTO` selects a local executable during preparation, it skips the managed download. A later
environment without that executable may therefore need a managed runtime.

Preparing the runtime alone does not populate Gradle's dependency cache or Elide's project
dependencies. [`elideInstall`](install.md#incremental-and-offline-behavior) can reuse an up-to-date
installation offline. It refuses to launch a required install offline, even with `--frozen`.
Other commands, scripts and tests may have their own network requirements.

## Error remedies

| Diagnostic | Remedy |
| --- | --- |
| `Unsupported Elide platform: ...` | Use a supported host and architecture. |
| `Elide PATH runtime was requested but no executable was found` | Install a compatible executable on `PATH`, set `runtime.executable`, or select `MANAGED` in a connected build. |
| `Elide PATH runtime ... reports version ..., but ... or newer is required` | Upgrade the local runtime or choose a supported version in `MANAGED` mode. |
| `Unable to download <URI>: HTTP <status>` | Check the release tag, matching platform asset and GitHub connectivity. |
| `Expected one SHA-256 checksum` | Check that the release checksum contains one 64-character hexadecimal digest. |
| `SHA-256 mismatch for Elide archive <URI>` | Verify the release and checksum source. Report a changed or corrupt asset. |
| `Elide archive does not contain <filename>` | Check that the archive contains `bin/elide` or `bin/elide.exe`. |
| `Unable to set executable permissions for <path>` | Use a filesystem supporting executable permissions or select a usable local executable. |
| `Refusing Elide archive entry ...`, `Refusing symbolic link ...` or `Unable to validate extracted Elide runtime` | Check the source archive and release layout before retrying. |
| `Unable to read Elide archive <path>` | Check for a truncated download or a proxy returning a response in the wrong format. |
| `Timed out waiting for Elide runtime lock` | Check whether another build is preparing the same version and platform. The task waits up to 30 minutes. |
| `Elide command failed: executable ..., working directory ..., exit code ...` | Check the installer executable, selected manifest directory and captured diagnostics. |

Installer failures include bounded diagnostics. The plugin redacts inherited environment values
identified by sensitive names or recognizable credential patterns. A variable named `MY_PASSWORD`
or `API_KEY` qualifies. Ordinary paths in `HOME` and `PWD` remain readable. Values shorter than
three UTF-8 bytes are ignored, and mode values such as `off` under ambiguous names like `AUTH_MODE`
stay visible. If the redaction limits are exceeded, the plugin withholds captured output.
Treat exported reports and command output files as project data. They can contain raw tool output.

## Inspect effective policy

Run `./gradlew elideDoctor --offline` to see the resolved runtime source, compiler policy,
dependency owner, offline flag and default report directory before Elide prints its runtime info.
The directory follows Gradle's build directory. Individual tasks may override their report paths.
The diagnostic does not schedule report producers. An offline run needs an available runtime.

Set compiler and repository policy in the project DSL. A single end-of-evaluation callback reads
the final settings, attaches optional scan metadata, registers the legacy repository only when
requested and configures Java compile tasks lazily. This also covers tasks another plugin already
realized. The compiler launcher sets the fork executable at execution time so Gradle can fingerprint
the declared compiler inputs and retain Java compilation caching.
