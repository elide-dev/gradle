package dev.elide.gradle;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class RealNativeIntegrationFunctionalTestSite {
    @Test
    void stagesAnOfflineSiteAndRestoresItInAnotherCheckout(@TempDir Path root) throws Exception {
        Path executable = Path.of(System.getenv("ELIDE_INTEGRATION_EXECUTABLE")).toAbsolutePath();
        var version = new ProcessBuilder(executable.toString(), "--version").start();
        String reported = new String(version.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, version.waitFor());
        org.junit.jupiter.api.Assumptions.assumeFalse(reported.strip().startsWith("1.6."),
                "The isolated static site integration requires Elide 1.7");
        var runner = GradleRunner.create().withPluginClasspath()
                .withArguments("elideSiteZip", "elideSiteDocsZip", "--parallel",
                        "--configuration-cache", "--configuration-cache-problems=fail",
                        "--max-workers=2", "--build-cache", "--offline", "--warning-mode=fail", "--stacktrace");
        byte[] original = null;
        for (String checkout : new String[] {"original", "relocated checkout"}) {
            Path project = root.resolve(checkout);
            Path sources = Files.createDirectories(project.resolve("website"));
            Files.writeString(project.resolve("settings.gradle"), """
                    rootProject.name = 'site-consumer'
                    buildCache { local { directory = file('../cache') } }
                    """);
            Files.writeString(project.resolve("build.gradle"), """
                    plugins { id 'dev.elide' }
                    elide {
                        runtime { executable = layout.projectDirectory.file('%s') }
                        site {
                            sources.set(layout.projectDirectory.dir('website'))
                            domain.set('example.com')
                            prefix.set('/docs/')
                            scripts.add('app.js')
                            stylesheets.add('theme.css')
                        }
                        site('docs') { prefix.set('/manual/') }
                    }
                    """.formatted(executable.toString().replace("\\", "/").replace("'", "\\'")));
            Files.writeString(project.resolve("elide.pkl"), "Intentionally invalid project manifest.");
            Files.writeString(sources.resolve("index.md"), "# Gradle site\n\n[guide](guide.md)\n");
            Files.writeString(sources.resolve("guide.md"), "# Guide\n");
            Files.writeString(sources.resolve("app.js"), "console.log('Hello');\n");
            Files.writeString(sources.resolve("theme.css"), "body { color: green; }\n");
            Files.writeString(sources.resolve("logo.svg"), "<svg xmlns='http://www.w3.org/2000/svg'/>\n");
            Path manual = Files.createDirectories(project.resolve("src/sites/docs"));
            Files.writeString(manual.resolve("index.md"), "# Reference manual\n");
            Files.writeString(manual.resolve("reference.html"), "<h1>API reference</h1>\n");
            var build = runner.withProjectDir(project.toFile()).build();
            assertEquals(checkout.equals("original") ? TaskOutcome.SUCCESS : TaskOutcome.FROM_CACHE,
                    build.task(":elideSite").getOutcome(), build.getOutput());
            Path output = project.resolve("build/elide/site");
            String html = Files.readString(output.resolve("index.html"));
            for (String expected : new String[] {"Gradle site", "guide.html", "theme.css", "app.js"}) {
                assertTrue(html.contains(expected), html);
            }
            assertFalse(html.contains(root.toString()));
            assertTrue(Files.isRegularFile(output.resolve("guide.html")));
            assertFalse(Files.exists(project.resolve(".dev")));
            assertFalse(Files.exists(output.resolve("elide.pkl")));
            assertEquals("Intentionally invalid project manifest.", Files.readString(project.resolve("elide.pkl")));
            Path archive = project.resolve("build/distributions/elide-site.zip");
            try (var zip = new ZipFile(archive.toFile())) {
                assertNotNull(zip.getEntry("guide.html"));
                assertNotNull(zip.getEntry("index.html"));
                assertNotNull(zip.getEntry("app.js"));
                assertNotNull(zip.getEntry("theme.css"));
                assertNotNull(zip.getEntry("logo.svg"));
                assertNull(zip.getEntry("elide.pkl"));
                assertNull(zip.getEntry("reference.html"));
            }
            try (var zip = new ZipFile(project.resolve("build/distributions/elide-site-Docs.zip").toFile())) {
                assertNotNull(zip.getEntry("reference.html"));
                assertNull(zip.getEntry("guide.html"));
                try (var page = zip.getInputStream(zip.getEntry("index.html"))) {
                    assertTrue(new String(page.readAllBytes(), StandardCharsets.UTF_8).contains("Reference manual"));
                }
            }
            if (original == null) original = Files.readAllBytes(archive);
            else assertArrayEquals(original, Files.readAllBytes(archive));
            var repeat = runner.build();
            assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(":elideSite").getOutcome(), repeat.getOutput());
            assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(":elideSiteZip").getOutcome(), repeat.getOutput());
            assertTrue(repeat.getOutput().contains("Reusing configuration cache"));
            if (checkout.equals("relocated checkout")) {
                Files.delete(sources.resolve("guide.md"));
                Files.writeString(sources.resolve("index.md"), "# Changed\n");
                assertEquals(TaskOutcome.SUCCESS, runner.build().task(":elideSite").getOutcome());
                assertTrue(Files.readString(output.resolve("index.html")).contains("Changed"));
                assertFalse(Files.exists(output.resolve("guide.html")));
                try (var zip = new ZipFile(archive.toFile())) {
                    assertNull(zip.getEntry("guide.html"));
                }
                Files.writeString(project.resolve("build.gradle"),
                        "\nelide { site { scripts.add('../outside.js') } }\n", java.nio.file.StandardOpenOption.APPEND);
                assertTrue(runner.buildAndFail().getOutput().contains("site asset relative to the source directory"));
                assertFalse(Files.exists(project.resolve(".dev")));
            }
        }
    }
}
