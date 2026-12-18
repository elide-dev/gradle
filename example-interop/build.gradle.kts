plugins {
    base
    id("dev.elide")
}

elide {
    runtime { mode = dev.elide.gradle.ElideRuntimeMode.MANAGED }
}

val tools = elide.includeProject("tools") {
    workers.set(2)
    importTargets()
}

val greeting = tools.target("greet") {
    artifacts.from(layout.projectDirectory.file("tools/build/message.txt"))
}

val stageGreeting = tasks.register<Sync>("stageGreeting") {
    from(greeting.map { it.artifacts })
    into(layout.buildDirectory.dir("greeting"))
}
tasks.assemble { dependsOn(stageGreeting) }
