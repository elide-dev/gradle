pluginManagement {
    repositories {
        maven("https://maven.elide.dev") {
            content {
                includeGroup("dev.elide")
                includeGroup("dev.elide.settings")
                includeGroup("dev.elide.gradle")
            }
        }
        maven("https://gradle.pkg.st")
        maven("https://maven.pkg.st")
    }
}

plugins {
    id("dev.elide.settings") version "1.2.0"
}

configure<dev.elide.gradle.ElideSettingsExtension> {
    runtime {
        mode = dev.elide.gradle.ElideRuntimeMode.MANAGED
        version = "1.7.0-rc.1"
    }
}
