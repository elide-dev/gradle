plugins {
    base
    id("dev.elide")
}

elide {
    bundle {
        entryFile.set(layout.projectDirectory.file("src/web/main.ts"))
        platform.set("browser")
        minify.set(true)
    }
    site {
        sources.set(layout.projectDirectory.dir("src/site"))
        domain.set("example.com")
    }
    checks {
        sources.setFrom(layout.projectDirectory.dir("src/web"))
        checks.set(listOf("fmt", "lint"))
        closedInputs.set(true)
    }
    test { paths.add("src/web") }
}

tasks.named("assemble") { dependsOn("elideBundle", "elideSite") }
tasks.named("check") { dependsOn("elideCheck", "elideTest") }
