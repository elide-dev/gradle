import com.vanniktech.maven.publish.GradlePublishPlugin

plugins {
    `java-gradle-plugin`
    alias(libs.plugins.elideDoclet)
    alias(libs.plugins.plugin.publish)
    alias(libs.plugins.maven.publish)
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(17))
}

// The doclet requires JDK 21. Keep the plugin and the consumer matrix on Java 17.
val docsTool = javaToolchains.javadocToolFor { languageVersion.set(JavaLanguageVersion.of(21)) }
val docsRenderer = providers.environmentVariable("APIDOCS_JS_RUNTIME").orElse(
    providers.exec { commandLine("node", "-p", "process.execPath") }.standardOutput.asText.map { it.trim() }
)
tasks.named<Javadoc>("javadoc") {
    javadocTool.set(docsTool)
    val renderer = file(docsRenderer.get())
    inputs.file(renderer).withPropertyName("renderer").withPathSensitivity(PathSensitivity.NONE)
    (options as StandardJavadocDocletOptions).apply {
        addStringOption("-js-runtime", renderer.absolutePath)
        addBooleanOption("Werror", true)
    }
}

tasks.validatePlugins {
    enableStricterValidation.set(true)
    failOnWarning.set(true)
}

tasks.named<JavaCompile>("compileJava") {
    options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Werror"))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

val elideVersion = findProperty("elide.version")?.toString() ?: error(
    "Please provide the 'elide.version' property in the gradle.properties file or as a command line argument."
)

group = "dev.elide.gradle"
version = findProperty("version")?.toString() ?: error(
    "Please provide the 'version' property in the gradle.properties file."
)

publishing {
    repositories {
        maven {
            url = uri(layout.settingsDirectory.dir("build/elide-maven"))
        }
    }
}

// Published to Maven Central, plugin markers included; the Plugin Publish plugin stays applied for its sources and
// javadoc jars and the configuration-cache compatibility declaration.
mavenPublishing {
    configure(GradlePublishPlugin())
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    pom {
        name = "Elide Gradle Plugin"
        description = "Use the Elide runtime and build tools from Gradle"
        url = "https://elide.dev"
        inceptionYear = "2023"
        licenses {
            license {
                name = "MIT License"
                url = "https://opensource.org/license/mit"
            }
        }
        developers {
            developer {
                name = "Elide Technologies, Inc."
                url = "https://elide.dev"
            }
        }
        scm {
            url = "https://github.com/elide-dev/gradle"
            connection = "scm:git:https://github.com/elide-dev/gradle.git"
            developerConnection = "scm:git:ssh://git@github.com/elide-dev/gradle.git"
        }
    }
}

dependencies {
    // Archive entry inspection before extraction. Every supported Gradle bundles commons-compress in
    // its own distribution (1.21 on the 7.4.2 consumer floor), and that copy may win the classloader
    // at runtime, so keep usage within the 1.21 API surface.
    implementation(libs.commons.compress)
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation(gradleTestKit())
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

// ElideWorkerProcessTest asserts the persistent worker suppresses the ambient CLASSPATH env var in
// Gradle dependency mode and inherits it otherwise. Seed a known ambient value on the forked test
// JVM so both branches are observable. The test JVM is launched with an explicit -cp, so the
// CLASSPATH env var never affects its own classpath; it is only visible via System.getenv.
tasks.named<Test>("test") {
    environment("CLASSPATH", "/elide-worker-test-ambient-classpath")
}

dependencyLocking {
    lockAllConfigurations()
}

// The Plugin Publish plugin auto-applies the Gradle plugin-compatibility plugin, which attaches a
// `compatibility` extension to each PluginDeclaration. Kotlin DSL generates no accessor for it, so
// it is configured by type.
fun org.gradle.plugin.devel.PluginDeclaration.declareConfigurationCacheSupport() {
    (this as ExtensionAware).extensions
        .configure<org.gradle.plugin.compatibility.CompatibilityExtension> {
            features.configurationCache.set(true)
        }
}

gradlePlugin {
    website = "https://elide.dev"
    vcsUrl = "https://github.com/elide-dev/gradle"

    plugins.create("elide") {
        id = "dev.elide"
        displayName = "Elide Gradle Plugin"
        implementationClass = "dev.elide.gradle.ElideGradlePlugin"
        description = "Use the Elide runtime and build tools from Gradle"
        tags.set(listOf("elide", "graalvm", "java", "javac", "maven", "dependencies", "resolver"))
        // Published descriptors otherwise report UNDECLARED, despite configuration-cache reuse
        // being asserted by the functional suites. No Kotlin DSL accessor is generated for this
        // nested extension, so configure it by type.
        declareConfigurationCacheSupport()
    }

    plugins.create("elideCloudCache") {
        id = "dev.elide.cloud.cache"
        displayName = "Elide Cloud Cache"
        implementationClass = "dev.elide.gradle.ElideCloudCachePlugin"
        description = "Use the private Elide Cloud build cache"
        tags.set(listOf("elide", "cloud", "cache"))
        declareConfigurationCacheSupport()
    }

    plugins.create("elideCloud") {
        id = "dev.elide.cloud"
        displayName = "Elide Cloud Publishing"
        implementationClass = "dev.elide.gradle.ElideCloudPlugin"
        description = "Publish selected artifacts and Maven releases through Elide Cloud"
        tags.set(listOf("elide", "cloud", "publishing"))
        declareConfigurationCacheSupport()
    }

    plugins.create("elideTracing") {
        id = "dev.elide.tracing"
        displayName = "Elide Build Tracing"
        implementationClass = "dev.elide.gradle.ElideTracingPlugin"
        description = "Export build and task spans to an explicitly configured OTLP collector"
        tags.set(listOf("elide", "tracing", "opentelemetry", "otlp"))
        declareConfigurationCacheSupport()
    }

    plugins.create("elideReporting") {
        id = "dev.elide.reporting"
        displayName = "Elide Report Aggregation"
        implementationClass = "dev.elide.gradle.ElideReportingPlugin"
        description = "Aggregate Elide verification reports across participating Gradle projects"
        tags.set(listOf("elide", "reporting", "verification", "sarif"))
        declareConfigurationCacheSupport()
    }

    plugins.create("elidePkgSt") {
        id = "dev.elide.pkgst"
        displayName = "Elide pkg.st Settings Plugin"
        implementationClass = "dev.elide.gradle.PkgStPlugin"
        description = "Route Gradle Plugin Portal and Maven Central resolution through pkg.st"
        tags.set(listOf("elide", "settings", "repositories", "mirror", "maven"))
        declareConfigurationCacheSupport()
    }

    plugins.create("elideSettings") {
        id = "dev.elide.settings"
        displayName = "Elide Gradle Settings Plugin"
        implementationClass = "dev.elide.gradle.ElideSettingsPlugin"
        description = "Configure the Elide runtime once for a Gradle build"
        tags.set(listOf("elide", "settings", "toolchain", "dependencies"))
        declareConfigurationCacheSupport()
    }
}

// The benchmark fixtures load the plugin from a flat classpath rather than resolving it, so they
// need its runtime dependencies staged alongside the jar. Derived from the real runtime classpath
// so it cannot drift from the declared dependencies.
tasks.register<Sync>("benchmarkClasspath") {
    group = "build"
    description = "Stages the plugin jar and its runtime dependencies for the benchmark fixtures."
    from(tasks.named("jar"))
    from(configurations.named("runtimeClasspath"))
    into(layout.buildDirectory.dir("benchmark-classpath"))
}

// Add a source set and a task for a functional test suite
val functionalTest = sourceSets.create("functionalTest")

configurations[functionalTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[functionalTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

val compatibilityTest = sourceSets.create("compatibilityTest")
val currentToolchainTest = sourceSets.create("currentToolchainTest")
val realRuntimeSmokeSourceSet = sourceSets.create("realRuntimeSmoke")
gradlePlugin.testSourceSets(functionalTest, compatibilityTest, currentToolchainTest, realRuntimeSmokeSourceSet)

configurations[compatibilityTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[compatibilityTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
compatibilityTest.compileClasspath += functionalTest.output
compatibilityTest.runtimeClasspath += functionalTest.output

configurations[currentToolchainTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[currentToolchainTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
currentToolchainTest.compileClasspath += functionalTest.output
currentToolchainTest.runtimeClasspath += functionalTest.output

configurations[realRuntimeSmokeSourceSet.implementationConfigurationName]
    .extendsFrom(configurations.testImplementation.get())
configurations[realRuntimeSmokeSourceSet.runtimeOnlyConfigurationName]
    .extendsFrom(configurations.testRuntimeOnly.get())

dependencies {
    add(functionalTest.implementationConfigurationName, gradleTestKit())
    // The mixed-suite TestKit fixture compiles Java against our local JUnit jars, including compile-only annotations.
    add(functionalTest.runtimeOnlyConfigurationName, "org.apiguardian:apiguardian-api:1.1.2")
    add(compatibilityTest.implementationConfigurationName, gradleTestKit())
    add(currentToolchainTest.implementationConfigurationName, gradleTestKit())
    add(realRuntimeSmokeSourceSet.implementationConfigurationName, gradleTestKit())
}

val functionalTestTask = tasks.register<Test>("functionalTest") {
    testClassesDirs = functionalTest.output.classesDirs
    classpath = functionalTest.runtimeClasspath
    exclude("**/RealNativeIntegrationFunctionalTest*")
}

val consumerGradle = providers.gradleProperty("elide.consumerGradle")
tasks.register<Test>("consumerMatrixTest") {
    group = "verification"
    description = "Tests the Gradle versions selected with -Pelide.consumerGradle=7.4.2,8.13,..."
    testClassesDirs = compatibilityTest.output.classesDirs + functionalTest.output.classesDirs
    classpath = compatibilityTest.runtimeClasspath
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) })
    consumerGradle.orNull?.let { systemProperty("elide.consumerGradle", it) }
    filter {
        includeTestsMatching("*ConsumerCompatibilityTest.appliesThePluginAndCompilesJavaWithEachSupportedGradleVersion*")
        includeTestsMatching("*PkgStConsumerTest")
        includeTestsMatching("*CompilationCacheFunctionalTest")
        includeTestsMatching("*ElideTapFunctionalTest.singleExecutionAndNativeReports*")
        includeTestsMatching("*ElideReportingFunctionalTest.selectsOnlyRequestedVerificationVariants*")
        includeTestsMatching("*NamedTargetFunctionalTest.listsTargetsWithoutRealizingThem*")
        includeTestsMatching("*ElideProjectFunctionalTest.addressesDynamicAndExplicitProjectTargets*")
        includeTestsMatching("*ElideEmbeddedReportFunctionalTest.providerSelectsOneProducerAndCachesOnlyOptedInPortableReports*")
        includeTestsMatching("*ElideCloudFunctionalTest.restoresChecksummedCacheAndRespectsOfflineAndReadOnly*")
    }
}

val nativeExecutable = providers.environmentVariable("ELIDE_INTEGRATION_EXECUTABLE")
tasks.register<Test>("realNativeIntegrationTest") {
    group = "verification"
    description = "Requires real Elide and verifies compilation, workers, caches, and formatters."
    testClassesDirs = functionalTest.output.classesDirs
    classpath = functionalTest.runtimeClasspath
    include("**/RealNativeIntegrationFunctionalTest*")
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(17))
    })
    // Always execute external-runtime checks; an earlier skip/cache hit must not mask missing Elide.
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Verifies the installed native runtime") { true }
    consumerGradle.orNull?.let { systemProperty("elide.consumerGradle", it) }
    val executable = nativeExecutable.orNull
    doFirst {
        check(!executable.isNullOrBlank() && File(executable).isFile) {
            "realNativeIntegrationTest requires ELIDE_INTEGRATION_EXECUTABLE pointing to an Elide binary"
        }
        environment("ELIDE_INTEGRATION_EXECUTABLE", executable)
    }
}

val compatibilityTestTask = tasks.register<Test>("compatibilityTest") {
    group = "verification"
    description = "Runs consumer builds against every supported Gradle version."
    testClassesDirs = compatibilityTest.output.classesDirs
    classpath = compatibilityTest.runtimeClasspath
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(17))
    })
}

val requestedCurrentToolchainJava = providers.gradleProperty("elide.currentToolchain.java")
val requestedCurrentToolchainGradle = providers.gradleProperty("elide.currentToolchain.gradle")
val currentToolchainJava = requestedCurrentToolchainJava.orNull.orEmpty()
val currentToolchainGradle = requestedCurrentToolchainGradle.orNull.orEmpty()
val currentToolchainPairs = mapOf("24" to "8.14.5", "26" to "9.7.1")
val currentToolchainLauncher = javaToolchains.launcherFor {
    languageVersion.set(requestedCurrentToolchainJava.map { JavaLanguageVersion.of(it.toInt()) }
        .orElse(JavaLanguageVersion.of(17)))
}

val currentToolchainConsumerTest = tasks.register<Test>("currentToolchainConsumerTest") {
    group = "verification"
    description = "Runs the requested Gradle/JDK consumer pair outside the Java 17 compatibility baseline."
    testClassesDirs = currentToolchainTest.output.classesDirs
    classpath = currentToolchainTest.runtimeClasspath
    javaLauncher.set(currentToolchainLauncher)
    inputs.property("elide.currentToolchain.java", currentToolchainJava)
    inputs.property("elide.currentToolchain.gradle", currentToolchainGradle)
    systemProperty("elide.currentToolchain.java", currentToolchainJava)
    systemProperty("elide.currentToolchain.gradle", currentToolchainGradle)
    val supportedPair = currentToolchainPairs[currentToolchainJava] == currentToolchainGradle
    doFirst {
        check(supportedPair) {
            "currentToolchainConsumerTest requires one of " +
                    "-Pelide.currentToolchain.java=24 -Pelide.currentToolchain.gradle=8.14.5 or " +
                    "-Pelide.currentToolchain.java=26 -Pelide.currentToolchain.gradle=9.7.1"
        }
    }
}

val requestedSmokeRuntimeMode = providers.gradleProperty("elide.runtime.mode").orElse("MANAGED")
val managedSmokeRuntimeVersion = "1.7.0-rc.1"

val realRuntimeSmoke = tasks.register<Test>("realRuntimeSmoke") {
    group = "verification"
    description = "Verifies real managed Elide provisioning, dependency installation, compilation, and execution."
    testClassesDirs = realRuntimeSmokeSourceSet.output.classesDirs
    classpath = realRuntimeSmokeSourceSet.runtimeClasspath
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(17))
    })
    inputs.property("elide.runtime.mode", requestedSmokeRuntimeMode)
    systemProperty("elide.runtime.mode", requestedSmokeRuntimeMode.get())
    systemProperty("elide.runtime.version", elideVersion)
    val exampleDirectory = layout.settingsDirectory.dir("example-project")
    inputs.files(exampleDirectory.file("build.gradle.kts"), exampleDirectory.file("gradle.properties"))
    inputs.dir(exampleDirectory.dir("src"))
    systemProperty("elide.example.directory", exampleDirectory.asFile.absolutePath)
    val managedMode = requestedSmokeRuntimeMode.get() == "MANAGED"
    val versionUnderTest = elideVersion
    val verifiedVersion = managedSmokeRuntimeVersion
    doFirst {
        check(managedMode) {
            "realRuntimeSmoke requires -Pelide.runtime.mode=MANAGED"
        }
        check(versionUnderTest == verifiedVersion) {
            "realRuntimeSmoke verifies the pinned managed runtime $verifiedVersion"
        }
    }
}

tasks.check {
    dependsOn(functionalTestTask)
    dependsOn(compatibilityTestTask)
}
