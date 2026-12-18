package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.*;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.*;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;

/** Packages a self-contained JVM library using an isolated, generated Elide project. */
@DisableCachingByDefault(because = "Elide archives and indexes can include workspace-specific compiler metadata.")
public abstract class ElideJvmJar extends ElideCommand {
    /** Source root containing java and/or kotlin directories. */
    @InputDirectory @PathSensitive(PathSensitivity.RELATIVE) public abstract DirectoryProperty getSources();
    /** Library identifier and archive base name. */
    @Input public abstract Property<String> getArtifactId();
    /** Maven group used to namespace embedded Rote facts. */
    @Input @Optional public abstract Property<String> getGroupId();
    /** Project version, omitted by default. */
    @Input @Optional public abstract Property<String> getProjectVersion();
    /** Optional project description. */
    @Input @Optional public abstract Property<String> getSummary();
    /** Embed Java and Kotlin code-index facts in the archive. */
    @Input public abstract Property<Boolean> getRoteFacts();
    /** The verified archive for downstream tasks. */
    @OutputFile public abstract RegularFileProperty getArchiveFile();

    @Inject protected abstract FileSystemOperations getFiles();

    static String literal(String value) {
        var text = new StringBuilder("\"");
        value.codePoints().forEach(c -> {
            switch (c) {
                case '\\' -> text.append("\\\\");
                case '"' -> text.append("\\\"");
                case '\n' -> text.append("\\n");
                case '\r' -> text.append("\\r");
                case '\t' -> text.append("\\t");
                default -> {
                    if (Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE)
                        throw new GradleException("Invalid character in project metadata.");
                    text.appendCodePoint(c);
                }
            }
        });
        return text.append('"').toString();
    }

    private String manifest(String id, String group) {
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9_.-]*") ||
                (group != null && !group.matches("[A-Za-z0-9_]+([.][A-Za-z0-9_-]+)*")))
            throw new GradleException("Invalid JVM library artifactId or groupId.");
        if (getRoteFacts().get() && group == null)
            throw new GradleException("Set groupId to namespace embedded Rote facts.");
        var text = new StringBuilder("amends \"elide:project.pkl\"\nimport \"elide:Jvm.pkl\" as Jvm\n");
        text.append("name = ").append(literal(id)).append('\n');
        if (getProjectVersion().isPresent()) text.append("version = ").append(literal(getProjectVersion().get())).append('\n');
        if (getSummary().isPresent()) text.append("description = ").append(literal(getSummary().get())).append('\n');
        if (group != null) text.append("publishing { maven { groupId = ").append(literal(group)).append(" } }\n");
        return text.append("artifacts { [").append(literal(id)).append("] = new Jvm.Jar {} }\n").toString();
    }

    /** Build from a fresh workspace, then publish only a validated archive. */
    @TaskAction public void assemble() throws IOException {
        String id = getArtifactId().get();
        String group = getGroupId().getOrNull();
        String manifest = manifest(id, group);
        Path source = getSources().get().getAsFile().toPath().toRealPath();
        Path temp = getTemporaryDir().toPath().toRealPath();
        Path output = getArchiveFile().get().getAsFile().getCanonicalFile().toPath();
        if (temp.startsWith(source) || output.startsWith(source) || !output.toString().endsWith(".jar"))
            throw new GradleException("Use a separate JVM source tree and a .jar destination.");
        Path work = Files.createTempDirectory(temp, "jvm-");
        try {
            getFiles().copy(spec -> spec.from(source.toFile()).include("java/**/*.java", "kotlin/**/*.kt")
                    .into(work.resolve("src/main").toFile()));
            Files.writeString(work.resolve("elide.pkl"), manifest);
            var args = new ArrayList<>(List.of("--no-env", "--no-properties", "--no-color", "--no-otel",
                    "build", "--offline", "--no-cache", "--workers=1"));
            if (getRoteFacts().get()) args.add("--rote-facts");
            invokeIn(work, args, null, false);
            Path archive = work.resolve(".dev/artifacts/jar").resolve(id).resolve(id + ".jar");
            try (var jar = new JarFile(archive.toFile())) {
                if (jar.stream().noneMatch(entry -> entry.getName().endsWith(".class")))
                    throw new GradleException("No classes in JVM archive. Check the java and kotlin source directories.");
                if (getRoteFacts().get()) {
                    var index = jar.getEntry("META-INF/indexes/" + group + "/" + id + "/rote-facts.bin");
                    if (index == null || index.getSize() <= 0) throw new GradleException("Missing embedded Rote facts.");
                }
            }
            Files.createDirectories(output.getParent());
            Files.move(archive, output, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            getFiles().delete(spec -> spec.delete(work));
        }
    }
}
