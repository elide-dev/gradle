pluginManagement {
    providers.gradleProperty("elidePluginSource").orNull?.let { includeBuild(it) }
    repositories {
        maven("https://gradle.pkg.st")
        maven("https://maven.pkg.st")
    }
}

plugins {
    id("dev.elide.settings") version "1.2.0"
}

elide {
    runtime {
        mode = dev.elide.gradle.ElideRuntimeMode.MANAGED
        version = "1.7.0-rc.1"
    }
}
