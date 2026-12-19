package dev.elide.gradle;

import com.sun.net.httpserver.HttpServer;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PkgStFunctionalTest {
    @TempDir
    Path directory;

    @Test
    void resolvesPluginsTransitivesCatalogAndLibrariesThroughMirrors() throws IOException {
        checkRouting(directory, null);
    }

    static void checkRouting(Path directory, String gradleVersion) throws IOException {
        Map<String, byte[]> artifacts = new HashMap<>();
        publish(artifacts, "portal", "fixture.route", "fixture.route.gradle.plugin", "pom", null, "implementation");
        publish(artifacts, "portal", "fixture", "implementation", "jar", jar(true), "transitive");
        publish(artifacts, "central", "fixture", "transitive", "jar", jar(false), null);
        publish(artifacts, "central", "fixture", "catalog", "toml",
                "[libraries]\nwidget = \"fixture:widget:1\"\n".getBytes(UTF_8), null);
        artifacts.put("/central/fixture/catalog/1/catalog-1.module", """
                {
                  "formatVersion": "1.1",
                  "component": {"group": "fixture", "module": "catalog", "version": "1"},
                  "variants": [{
                    "name": "versionCatalogElements",
                    "attributes": {"org.gradle.category": "platform", "org.gradle.usage": "version-catalog"},
                    "files": [{"name": "catalog-1.toml", "url": "catalog-1.toml"}]
                  }]
                }
                """.getBytes(UTF_8));
        publish(artifacts, "central", "fixture", "widget", "jar", jar(false), null);

        List<String> requests = new CopyOnWriteArrayList<>();
        List<String> authenticated = new CopyOnWriteArrayList<>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                requests.add(path);
                if (exchange.getRequestHeaders().containsKey("Authorization")) {
                    authenticated.add(path);
                }
                byte[] body = artifacts.get(path);
                if (body == null) {
                    exchange.sendResponseHeaders(404, -1);
                } else if (exchange.getRequestMethod().equals("HEAD")) {
                    exchange.getResponseHeaders().set("Content-Length", Integer.toString(body.length));
                    exchange.sendResponseHeaders(200, -1);
                } else {
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            }
        });
        server.start();
        try {
            Files.writeString(directory.resolve("settings.gradle"), """
                    pluginManagement {
                        repositories {
                            gradlePluginPortal()
                            maven { url = 'https://maven.pkg.st/' }
                        }
                    }
                    plugins { id 'dev.elide.pkgst' }
                    pkgSt { strict = true }
                    dependencyResolutionManagement {
                        repositories {
                            maven {
                                name = 'privateRepo'
                                url = 'http://127.0.0.1:%1$d/private'
                                credentials { username = 'user'; password = 'private-password' }
                                content { includeGroup('private') }
                            }
                            mavenCentral { content { includeGroup('fixture') } }
                        }
                        versionCatalogs { libs { from('fixture:catalog:1') } }
                    }
                    gradle.settingsEvaluated { s ->
                        // Check the exact repositories Gradle would use before substituting local HTTP fixtures.
                        def plugins = s.pluginManagement.repositories
                        def deps = s.dependencyResolutionManagement.repositories
                        assert plugins*.url*.toString() == ['https://gradle.pkg.st', 'https://maven.pkg.st/']
                        assert deps*.url*.toString() == ['http://127.0.0.1:%1$d/private', 'https://maven.pkg.st']
                        assert deps.privateRepo.credentials.username == 'user'
                        assert deps.privateRepo.credentials.password == 'private-password'
                        assert !s.extensions.findByName('elide')
                        plugins[0].url = 'http://127.0.0.1:%1$d/portal'
                        plugins[1].url = 'http://127.0.0.1:%1$d/central'
                        deps[1].url = 'http://127.0.0.1:%1$d/central'
                    }
                    """.formatted(server.getAddress().getPort()));
            Files.writeString(directory.resolve("build.gradle"), """
                    plugins {
                        id 'fixture.route' version '1'
                        id 'maven-publish'
                    }
                    publishing.repositories.maven { url = 'https://repo.maven.apache.org/maven2' }
                    assert publishing.repositories[0].url.host == 'repo.maven.apache.org'
                    configurations { sample }
                    dependencies {
                        sample libs.widget
                        if (providers.gradleProperty('missing').isPresent()) {
                            sample 'fixture:missing:1'
                            sample 'filtered:other:1'
                        }
                    }
                    tasks.register('fetch', Copy) {
                        from configurations.sample
                        into layout.buildDirectory.dir('result')
                    }
                    """);
            var first = runner(directory, gradleVersion, "fetch").build();
            assertTrue(Files.exists(directory.resolve("build/result/widget-1.jar")), first.getOutput());
            assertTrue(requests.containsAll(artifacts.keySet()), requests.toString());
            assertFalse(requests.stream().anyMatch(path -> path.startsWith("/private/")), requests.toString());
            assertTrue(authenticated.isEmpty(), authenticated.toString());

            requests.clear();
            var second = runner(directory, gradleVersion, "fetch").build();
            assertTrue(second.getOutput().contains("Reusing configuration cache"), second.getOutput());
            runner(directory, gradleVersion, "fetch", "--offline", "--rerun-tasks").build();
            assertTrue(requests.isEmpty(), requests.toString());

            var missing = runner(directory, gradleVersion, "fetch", "-Pmissing=true").buildAndFail();
            assertTrue(missing.getOutput().contains("fixture:missing:1"), missing.getOutput());
            assertTrue(requests.contains("/central/fixture/missing/1/missing-1.pom"), requests.toString());
            assertTrue(requests.stream().allMatch(path -> path.startsWith("/central/fixture/")), requests.toString());
            assertTrue(authenticated.isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void optInAddsDefaultsOnceAndPreservesElideMaven() throws IOException {
        Files.writeString(directory.resolve("settings.gradle.kts"), """
                plugins { id("dev.elide.settings") }
                elide {
                    pkgSt()
                    pkgSt { strict = true }
                }
                gradle.settingsEvaluated {
                    fun urls(r: org.gradle.api.artifacts.dsl.RepositoryHandler) =
                        r.withType(org.gradle.api.artifacts.repositories.MavenArtifactRepository::class.java)
                            .map { it.url.toString() }
                    check(urls(pluginManagement.repositories) == listOf("https://gradle.pkg.st", "https://maven.pkg.st"))
                    check(urls(dependencyResolutionManagement.repositories) ==
                        listOf("https://maven.elide.dev", "https://maven.pkg.st"))
                    check(dependencyResolutionManagement.repositoriesMode.get() == RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                }
                """);
        runner("help", "-Dorg.gradle.unsafe.isolated-projects=true").build();
    }

    @Test
    void refusesToRedirectAuthenticatedPublicEndpointsWithoutExposingSecrets() throws IOException {
        Files.writeString(directory.resolve("settings.gradle"), """
                plugins { id 'dev.elide.pkgst' }
                dependencyResolutionManagement.repositories.maven {
                    url = 'https://repo1.maven.org/maven2/'
                    credentials { username = 'test'; password = 'secret-password' }
                }
                """);
        var result = runner("help").buildAndFail();
        assertTrue(result.getOutput().contains("cannot redirect an authenticated public repository"), result.getOutput());
        assertFalse(result.getOutput().contains("secret-password"));
    }

    @Test
    void strictModeRejectsTheLegacyProjectRepository() throws IOException {
        Files.writeString(directory.resolve("settings.gradle"), """
                plugins {
                    id 'dev.elide.settings'
                    id 'dev.elide.pkgst'
                }
                elide { pkgSt { strict = true } }
                """);
        Files.writeString(directory.resolve("build.gradle"), """
                plugins { id 'dev.elide' }
                elide { install = true; maven = true }
                """);
        var result = runner("help").buildAndFail();
        assertTrue(result.getOutput().contains("elide.maven = false"), result.getOutput());
    }

    private GradleRunner runner(String... tasks) {
        return runner(directory, null, tasks);
    }

    private static GradleRunner runner(Path directory, String gradleVersion, String... tasks) {
        var arguments = new ArrayList<>(List.of("--max-workers=2", "--warning-mode=fail",
                "--configuration-cache", "--configuration-cache-problems=fail"));
        arguments.addAll(List.of(tasks));
        var runner = GradleRunner.create().withPluginClasspath().withProjectDir(directory.toFile()).withArguments(arguments);
        return gradleVersion == null ? runner : runner.withGradleVersion(gradleVersion);
    }

    private static void publish(Map<String, byte[]> artifacts, String repo, String group, String name,
                                String packaging, byte[] artifact, String dependency) {
        String path = "/" + repo + "/" + group.replace('.', '/') + "/" + name + "/1/" + name + "-1.";
        String pom = """
                <project>
                  <modelVersion>4.0.0</modelVersion><groupId>%s</groupId>
                  <artifactId>%s</artifactId><version>1</version><packaging>%s</packaging>
                  %s
                </project>
                """.formatted(group, name, packaging, dependency == null ? "" : """
                <dependencies><dependency><groupId>fixture</groupId><artifactId>%s</artifactId>
                <version>1</version></dependency></dependencies>
                """.formatted(dependency));
        if (packaging.equals("toml")) {
            pom = pom.replace("<project>", "<project><!-- do_not_remove: published-with-gradle-metadata -->");
        }
        artifacts.put(path + "pom", pom.getBytes(UTF_8));
        if (artifact != null) {
            artifacts.put(path + packaging, artifact);
        }
    }

    private static byte[] jar(boolean plugin) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(bytes)) {
            if (plugin) {
                jar.putNextEntry(new JarEntry("META-INF/gradle-plugins/fixture.route.properties"));
                jar.write("implementation-class=org.gradle.api.plugins.BasePlugin\n".getBytes(UTF_8));
                jar.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
