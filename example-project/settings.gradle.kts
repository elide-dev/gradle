pluginManagement {
    includeBuild("..")
}

plugins {
    id("dev.elide.settings")
}

elide {
    runtime {
        mode = dev.elide.gradle.ElideRuntimeMode.MANAGED
        version = "1.7.0-rc.1"
    }
}
