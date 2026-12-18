pluginManagement {
    repositories {
        maven("https://maven.elide.dev") {
            content {
                includeGroup("dev.elide.doclet")
                includeModule("dev.elide", "elide-doclet")
            }
        }
        gradlePluginPortal()
    }
}

rootProject.name = "elide-gradle"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

include("elide-gradle-plugin")
include("elide-gradle-catalog")
