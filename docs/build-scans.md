# Add Elide metadata to existing build scans

If your build uses Develocity or the legacy Gradle Enterprise plugin, enable Elide metadata in a participating
project's `build.gradle.kts`.

```kotlin
elide {
    buildScan.set(true)
}
```

Alternatively, use `-Pelide.buildScan=true` to enable the convention across participating projects. An explicit
project value wins. The default is off. With no supported scan plugin present, enabling this option does nothing.
Elide uses the scan plugin's existing public project extension. It never applies a scan plugin, chooses a server,
accepts terms, or requests publication. Your scan plugin's existing configuration governs collection and publication.

The `Elide` tag and four values describe the configured policy. A configuration cache hit does not require
re-running a version probe or parsing task logs for this metadata.

| Key | Values |
| --- | --- |
| Elide runtime policy | `AUTO`, `PATH`, `MANAGED` |
| Elide compiler policy | `gradle`, `one-shot`, `worker` |
| Elide dependency policy | `LEGACY`, `GRADLE` |
| Elide verification reports | `gradle-and-portable` on Gradle 8.13+ or `portable` on older versions |

These values describe available behavior. For instance, a worker policy can appear even when compilation was
restored from cache. In a multi-project build, multiple policies can appear under the same key. Elide omits project
names, executable paths, version strings, task arguments, environment variables, source code and diagnostics.
Review your scan plugin's [data collection and obfuscation options](https://docs.gradle.com/develocity/legacy/gradle-plugin/current/)
separately.

A separately configured [OTLP trace link](tracing.md#operation-spans-and-scan-links) can accompany
these values when a trusted upstream supplies a sampled trace parent. Leave `scanLinkBase` unset
to keep trace IDs and viewer URLs out of scans.
