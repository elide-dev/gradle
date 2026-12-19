package dev.elide.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.*;
import org.gradle.api.tasks.*;

import java.io.IOException;
import java.nio.file.Files;

/** Renders portable SARIF, Markdown and a self-contained HTML summary from a single analysis. */
@CacheableTask
public abstract class ElideCheckReport extends DefaultTask {
    /** Structured findings from elideAnalyze. */
    @InputFile @PathSensitive(PathSensitivity.NONE) public abstract RegularFileProperty getFindings();
    /** Exclusive directory for rendered reports. */
    @OutputDirectory public abstract DirectoryProperty getDestinationDirectory();

    @TaskAction public void render() throws IOException {
        var directory = getDestinationDirectory().get().getAsFile().toPath();
        var report = ElideFinding.readReport(getFindings().get().getAsFile().toPath());
        var entries = report.findings();
        Files.createDirectories(directory);
        var sarif = new ElideSarif();
        sarif.add(report, "");
        var html = new StringBuilder("""
                <!doctype html><html lang="en"><meta charset="utf-8"><title>Elide checks</title>
                <style>body{font:16px system-ui;color:#182636;max-width:68rem;margin:4% auto;padding:1rem}
                article{border-top:1px solid #ddd;padding:1rem 0}code{overflow-wrap:anywhere}
                .error{color:#a22626}.warning{color:#8b5105}p{white-space:pre-wrap}</style>
                <h1>Elide checks</h1>
                """);
        html.append(entries.size()).append(" findings");
        var md = new StringBuilder("# Elide checks\n\n").append(entries.size()).append(" findings\n\n");
        for (var finding : entries) {
            html.append("<article><b class=\"").append(finding.severity()).append("\">")
                    .append(finding.severity()).append("</b> · <code>").append(escape(finding.tool() + "/" + finding.rule()))
                    .append("</code><p>").append(escape(finding.message())).append("</p><code>")
                    .append(escape(finding.path())).append(":").append(finding.line()).append(":")
                    .append(finding.column()).append("</code><p>").append(escape(finding.help())).append("</p></article>\n");
            md.append("    ").append((finding.identity() + "\n" + finding.help()).replace("\n", "\n    ").stripTrailing())
                    .append("\n\n");
        }
        Files.writeString(directory.resolve("index.html"), html.append("</html>\n"));
        Files.writeString(directory.resolve("check.md"), md);
        Files.writeString(directory.resolve("check.sarif"), sarif.render() + "\n");
    }

    static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
