pluginManagement { includeBuild("..") }
plugins { id("dev.elide.settings") }

elide {
    pkgSt { strict = true }
    runtime { mode = dev.elide.gradle.ElideRuntimeMode.MANAGED }
}
rootProject.name = "elide-polyglot"
