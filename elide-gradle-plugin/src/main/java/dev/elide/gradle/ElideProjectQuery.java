package dev.elide.gradle;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.MalformedJsonException;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFile;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Writes a report from the selected Elide project's evaluated manifest without running its build. */
@DisableCachingByDefault(because = "Queries evaluate imported Pkl and can report absolute project and dependency paths.")
public abstract class ElideProjectQuery extends ElideCommand implements ElideOfflineMode {
    private static final Map<String, List<String>> FORMATS = Map.of(
            "info", List.of("json", "text"),
            "advice", List.of("markdown"),
            "export", List.of("json", "pom", "intellij"));

    /** Defaults to the native machine-readable format where available. */
    public ElideProjectQuery() {
        getFormat().convention(getOperation().map(op -> "advice".equals(op) ? "markdown" : "json"));
        getOutputs().upToDateWhen(task -> false);
    }

    /** The project subcommand, one of info, advice or export. */
    @Input public abstract Property<String> getOperation();

    /** JSON or text for info, Markdown for advice, and JSON, POM or IntelliJ JSON for export. */
    @Input public abstract Property<String> getFormat();

    /** Non-secret values exposed to the manifest as build flags. */
    @Input public abstract MapProperty<String, String> getFlags();

    /** Manifest in the selected project root. */
    @InputFile @PathSensitive(PathSensitivity.RELATIVE)
    public Provider<RegularFile> getManifest() { return getWorkingDirectory().file("elide.pkl"); }

    /** Complete native report, suitable for use by downstream Gradle tasks. */
    @OutputFile public abstract RegularFileProperty getOutputFile();

    @Override boolean offlineTools() { return isOfflineMode(); }

    /** Runs a noninteractive query and publishes only a successful, well-formed report. */
    @TaskAction public void queryProject() throws IOException {
        String operation = getOperation().get();
        String format = getFormat().get();
        var allowed = FORMATS.get(operation);
        if (allowed == null) throw new GradleException("Expected an Elide project operation of info, advice or export.");
        if (!allowed.contains(format)) {
            throw new GradleException("Expected " + String.join(" or ", allowed) + " for elide project " + operation + ".");
        }
        var args = new ArrayList<>(List.of("--no-color", "--no-otel", "--no-env", "--no-properties",
                "--project", getWorkingDirectory().get().getAsFile().getAbsolutePath()));
        new TreeMap<>(getFlags().get()).forEach((key, value) -> {
            if (key.isBlank() || key.contains("=")) {
                throw new GradleException("Elide project flag names must be nonempty and cannot contain '='.");
            }
            args.add("--flag=" + key + "=" + value);
        });
        args.add("project");
        args.add(operation);
        if (!operation.equals("advice")) args.add("--format=" + format);
        if (operation.equals("info")) args.add("--surface=off");

        Path target = getOutputFile().get().getAsFile().toPath();
        if (Files.exists(target) && (Files.isSameFile(target, getManifest().get().getAsFile().toPath())
                || Files.isSameFile(target, getElideExecutable().get().getAsFile().toPath()))) {
            throw new GradleException("Select a project report outputFile separate from the manifest and runtime.");
        }
        Files.createDirectories(target.getParent());
        Path staged = Files.createTempFile(target.getParent(), ".elide-project-", ".tmp");
        try {
            invoke(args, staged, false);
            validate(staged, format);
            try {
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void validate(Path staged, String format) throws IOException {
        if (Files.size(staged) == 0) throw new GradleException("Elide returned an empty project report.");
        if (format.equals("json") || format.equals("intellij")) {
            try (var json = new JsonReader(Files.newBufferedReader(staged))) {
                if (json.peek() == JsonToken.BEGIN_OBJECT) {
                    json.skipValue();
                    if (json.peek() == JsonToken.END_DOCUMENT) return;
                }
            } catch (MalformedJsonException | EOFException ignored) {
                // Keep report data out of diagnostics.
            }
            throw new GradleException("Expected a JSON object from the Elide project query.");
        }
        if (format.equals("pom")) {
            var factory = XMLInputFactory.newFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            try (var stream = Files.newInputStream(staged)) {
                var xml = factory.createXMLStreamReader(stream);
                try {
                    if (xml.nextTag() == XMLStreamConstants.START_ELEMENT && xml.getLocalName().equals("project")) {
                        while (xml.hasNext()) xml.next();
                        return;
                    }
                } finally {
                    xml.close();
                }
            } catch (XMLStreamException ignored) {
                // Keep report data out of diagnostics.
            }
            throw new GradleException("Expected a Maven POM from the Elide project query.");
        }
    }
}
