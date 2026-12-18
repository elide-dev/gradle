# Compare Maven dependencies selected by Gradle and Elide

Run `./gradlew elideCompareDependencies` in a project with both `java` and `dev.elide`.
Open `build/reports/elide/project/dependencies.json` to see differences between Gradle's main
runtime classpath and Elide's recorded Maven dependencies. This task is informational. It does
not install packages, update lockfiles, edit dependency declarations or run as part of `check`.

Gradle resolves the runtime classpath through its ordinary repositories, dependency locks and
verification rules. Elide reads the last installation for the project containing `elide.manifest`.
For a fresh Elide lock, run [installation](install.md) separately before comparing. A missing
graph can give an empty Elide inventory even if the manifest declares dependencies.

## Inputs and reports

| Task | Output under `build/` | Contents |
| --- | --- | --- |
| `elideExportMainDependencies` | `elide/dependencies/main.tsv` | Gradle coordinates, artifact names and SHA-256 hashes |
| `elideProjectLock` | `reports/elide/project/lock.json` | Maven graph and pins recorded by Elide |
| `elideCompareDependencies` | `reports/elide/project/dependencies.json` | Per-module comparison of the two inventories |
| `elideProjectSbom` | `reports/elide/project/sbom.json` | Elide's CycloneDX software bill of materials |
| `elideProjectExport` | `reports/elide/project/export.json` | Project model exported by Elide |

The comparison requests the first two tasks through their output providers. To collect all three
Elide documents and the comparison, run the following command.

```sh
./gradlew elideCompareDependencies elideProjectSbom elideProjectExport
```

Elide exports run each time and capture raw JSON from standard output. Keep diagnostics on standard error.
The comparison itself is cacheable. You can also use a prepared JSON lock export to compare in a Gradle
build with no Elide runtime. In `build.gradle.kts`, override the input to replace the command dependency.

```kotlin
tasks.named<dev.elide.gradle.ElideCompareDependencies>("elideCompareDependencies") {
    elideLock.set(layout.projectDirectory.file("ci/maven-lock.json"))
}
```

The [project guide](projects.md#consume-project-reports) covers manifest information, advice,
POM and IntelliJ exports, and reports from included Elide projects.

## Read the comparison

The report uses schema version 1. The `graphs` object contains a sorted list of module rows per graph.
An Elide version 1 lock uses the key `default`. Version 2 lock exports keep each graph separate under
its original key. Each graph is compared with the same Gradle inventory.

| Status | Meaning |
| --- | --- |
| `match` | Both resolvers selected the same version and the same primary JAR hash. |
| `version-mismatch` | Both selected the module with different versions. |
| `checksum-mismatch` | The same version has different primary JAR hashes. Investigate repository provenance and verification metadata. |
| `unverified` | The versions agree but one or both primary JAR hashes are unavailable. |
| `gradle-only` | Only Gradle selected the module for this comparison. |
| `elide-only` | Only Elide selected the module for this comparison. |

Modules use `group:artifact` as their key. Elide entries must include a `main:compile` or
`main:runtime` usage. Test-only and tool-only dependencies are excluded. Classifier attachments
such as sources and Javadoc do not supply the primary JAR hash. A renamed Gradle artifact,
a bundled Elide dependency or a missing pin can therefore produce `unverified`. The
`ignoredLocalArtifacts` count includes Gradle project and file artifacts without comparable Maven
coordinates. Differences may reflect the resolvers' different scope and conflict rules. Use
`./gradlew dependencyInsight --configuration runtimeClasspath --dependency <module>` and the
edges in `lock.json` to investigate.
