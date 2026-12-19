package dev.elide.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import static dev.elide.gradle.ElideCheckReport.escape;

/** Produces a module index, merged SARIF and separate JUnit XML files for CI. */
@DisableCachingByDefault(because = "Test output and diagnostics can contain machine-specific or private data.")
public abstract class ElideAggregateReports extends DefaultTask {
    /** A file and its owning module, captured without retaining a Gradle project or resolved configuration. */
    public static final class Report {
        private final String module;
        private final String prefix;
        private final boolean test;
        private final File file;

        Report(String module, String prefix, boolean test, File file) {
            this.module = module;
            this.prefix = prefix;
            this.test = test;
            this.file = file;
        }

        /** Gradle project path. */
        public String getModule() { return module; }
        /** Relative module directory for repository-relative source locations. */
        public String getPrefix() { return prefix; }
        /** True for JUnit XML. */
        public boolean isTest() { return test; }
        /** Selected verification artifact. */
        public File getFile() { return file; }
    }

    /** Explicitly selected modules and reports. */
    @Internal public abstract ListProperty<Report> getReports();

    /** Retains the verification variants' build dependencies, even for Gradle 7.4. */
    @InputFiles @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract ConfigurableFileCollection getReportFiles();

    /** Associates each input with its stable project identity and source location. */
    @Input public java.util.List<String> getReportIdentities() {
        return getReports().get().stream()
                .map(report -> report.getModule() + "|" + report.getPrefix() + "|" + report.isTest() + "|" + report.getFile())
                .toList();
    }

    /** Directory for the portable index and merged reports. */
    @OutputDirectory public abstract DirectoryProperty getDestinationDirectory();

    @Inject protected abstract FileSystemOperations getFileSystemOperations();

    /** Renders findings and collects the XML reports without re-running tests. */
    @TaskAction public void aggregate() throws IOException {
        Path root = getDestinationDirectory().get().getAsFile().toPath();
        Path junit = root.resolve("junit");
        getFileSystemOperations().delete(spec -> spec.delete(junit));
        Files.createDirectories(junit);
        var sarif = new ElideSarif();
        var html = new StringBuilder("""
                <!doctype html><html lang="en"><meta charset="utf-8"><title>Elide reports</title>
                <style>body{font:16px system-ui;color:#182636;max-width:68rem;margin:4% auto;padding:1rem}
                section{border-top:1px solid #ddd;padding:1rem 0}code{overflow-wrap:anywhere}</style>
                <h1>Elide reports</h1><a href="check.sarif">Combined SARIF</a>
                """);
        int suite = 0;
        for (var report : getReports().get()) {
            String module = escape(report.getModule());
            Path source = report.getFile().toPath();
            html.append("<section><h2>").append(module);
            if (report.isTest()) {
                String name = "TEST-" + (++suite) + ".xml";
                html.append(" tests</h2><p>").append(summary(source)).append("</p>")
                        .append("<a href=\"junit/").append(name).append("\">JUnit XML</a>");
                Files.copy(source, junit.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            } else {
                var analysis = ElideFinding.readReport(source);
                var findings = analysis.findings();
                String prefix = report.getPrefix().isEmpty() ? "" : report.getPrefix() + "/";
                sarif.add(analysis, prefix);
                html.append(" checks</h2><p>").append(findings.size()).append(" findings</p>");
                for (var finding : findings) {
                    html.append("<p><code>").append(escape(prefix + finding.identity())).append("</code></p>");
                }
            }
            html.append("</section>\n");
        }
        Files.writeString(root.resolve("check.sarif"), sarif.render() + "\n");
        Files.writeString(root.resolve("index.html"), html.append("</html>\n"));
    }

    private static String summary(Path source) throws IOException {
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (var stream = Files.newInputStream(source)) {
            var xml = factory.createXMLStreamReader(stream);
            try {
                xml.nextTag();
                if (!xml.getLocalName().equals("testsuite")) throw new GradleException("Expected testsuite in " + source);
                int tests = Integer.parseInt(xml.getAttributeValue(null, "tests"));
                int failed = Integer.parseInt(xml.getAttributeValue(null, "failures"));
                int skipped = Integer.parseInt(xml.getAttributeValue(null, "skipped"));
                return tests + " tests, " + failed + " failed, " + skipped + " skipped";
            } finally {
                xml.close();
            }
        } catch (XMLStreamException | NumberFormatException invalid) {
            throw new GradleException("Invalid Elide JUnit report " + source, invalid);
        }
    }
}
