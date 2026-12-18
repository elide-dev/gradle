package dev.elide.gradle;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.*;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;

/** Nominates a single staged Maven publication on the hosted pkg.st service. */
@DisableCachingByDefault(because = "Explicit hosted Maven publication.")
public abstract class ElideCloudMaven extends DefaultTask implements ElideOfflineMode {
    /** Optional, redacted publication timings. */
    @Internal public abstract Property<ElideTraceService> getTraceService();
    /** Hosted repository ID. */
    @Input public abstract Property<String> getRepository();
    /** Maven group ID. */
    @Input public abstract Property<String> getGroupId();
    /** Maven module name. */
    @Input public abstract Property<String> getArtifactId();
    /** Immutable Maven version. */
    @Input public abstract Property<String> getReleaseVersion();
    /** Flat version directory created by a local maven-publish repository. */
    @InputDirectory @PathSensitive(PathSensitivity.RELATIVE) public abstract DirectoryProperty getAssets();
    /** Print the manifest without sending it. */
    @Input @Option(option="preview", description="Print the Maven manifest without publishing.")
    public abstract Property<Boolean> getPreview();
    /** Promote immediately after successful nomination and upload. */
    @Input @Option(option="promote", description="Promote the newly nominated release.")
    public abstract Property<Boolean> getPromote();

    /** Nomination alone is the default. */
    public ElideCloudMaven() {
        getPreview().convention(false);
        getPromote().convention(false);
        getOutputs().upToDateWhen(task -> false);
    }

    record Asset(String name, String sha256, long size) {}

    /** Validate the staged assets and send the selected release. */
    @TaskAction public void publish() throws IOException, InterruptedException {
        String repository = getRepository().get(), group = getGroupId().get();
        String artifact = getArtifactId().get(), version = getReleaseVersion().get();
        if (!repository.matches("[a-z0-9][a-z0-9_-]{0,63}") || version.endsWith("-SNAPSHOT")
                || List.of(group, artifact, version).stream().anyMatch(v -> !v.matches("[A-Za-z0-9][A-Za-z0-9._+-]*")))
            throw new GradleException("Expected a hosted repository and immutable Maven coordinates.");
        var folder = getAssets().get().getAsFile().toPath();
        String base = artifact + "-" + version;
        var files = new ArrayList<Asset>();
        try (var children = Files.list(folder)) {
            for (var file : children.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) ||
                        !(name.startsWith(base + ".") || name.startsWith(base + "-")))
                    throw new GradleException("Use a clean Maven version directory for just this release.");
                files.add(new Asset(name, ElideDownloader.sha256(file), Files.size(file)));
            }
        }
        byte[] manifest = new Gson().toJson(Map.of("groupId", group, "artifactId", artifact, "version", version,
                "assets", files)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (files.size() > 64 || manifest.length > 65536 || files.stream().noneMatch(f -> f.name.equals(base + ".pom")))
            throw new GradleException("Expected a POM and at most 64 release assets in a 64 KiB manifest.");
        if (getPreview().get()) {
            getLogger().lifecycle(new String(manifest, java.nio.charset.StandardCharsets.UTF_8));
            return;
        }
        if (isOfflineMode()) throw new GradleException("Maven publication requires network access.");
        String token = System.getenv("ELIDE_MAVEN_ACCESS_TOKEN");
        if (token == null || !token.matches("[A-Za-z0-9._~-]+"))
            throw new GradleException("Set ELIDE_MAVEN_ACCESS_TOKEN for the hosted Maven repository.");
        String root = "https://api.pkg.st/v1/hosted/repositories/" + repository + "/releases";
        var trace = getTraceService().getOrNull();
        var release = transfer(root, token, folder, files, manifest, getPromote().get(),
                (name, start, failed) -> {
                    if (trace != null) trace.record(getPath(), name, start, failed);
                });
        getLogger().lifecycle("Maven nomination {}", release);
    }

    static String transfer(String root, String token, Path folder, List<Asset> files, byte[] manifest,
            boolean promote) throws IOException, InterruptedException {
        return transfer(root, token, folder, files, manifest, promote, (name, start, failed) -> {});
    }

    interface Observer {
        void record(String name, long start, boolean failed);
    }

    static String transfer(String root, String token, Path folder, List<Asset> files, byte[] manifest,
            boolean promote, Observer observer) throws IOException, InterruptedException {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        String id = ElideCloudClient.string(send(observer, "elide.maven.nominate", http, token, root, "POST", "application/json",
                HttpRequest.BodyPublishers.ofByteArray(manifest)), "releaseId");
        if (!id.matches("[a-f0-9]{64}")) throw new GradleException("Invalid Maven nomination ID.");
        for (var file : files) {
            var receipt = send(observer, "elide.maven.upload", http, token, root + "/" + id + "/blobs/" + file.sha256, "PUT",
                    "application/octet-stream", HttpRequest.BodyPublishers.ofFile(folder.resolve(file.name)));
            if (!file.sha256.equals(ElideCloudClient.string(receipt, "sha256"))) throw new GradleException("Maven digest mismatch.");
        }
        if (promote) {
            var response = send(observer, "elide.maven.promote", http, token, root + "/" + id + "/promote", "POST",
                    "application/json", HttpRequest.BodyPublishers.noBody());
            if (!id.equals(ElideCloudClient.string(response, "releaseId")) || !"promoted".equals(ElideCloudClient.string(response, "state")))
                throw new GradleException("Maven promotion was not confirmed.");
        }
        return id;
    }

    private static JsonObject send(Observer observer, String operation, HttpClient client, String token, String url,
            String method, String type, HttpRequest.BodyPublisher body) throws IOException, InterruptedException {
        long start = System.currentTimeMillis();
        boolean failed = true;
        try {
            var result = request(client, token, url, method, type, body);
            failed = false;
            return result;
        } finally {
            observer.record(operation, start, failed);
        }
    }

    private static JsonObject request(HttpClient client, String token, String url, String method, String type,
            HttpRequest.BodyPublisher body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(2))
                .header("Authorization", "Bearer " + token).header("Content-Type", type).method(method, body).build();
        var result = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var input = result.body()) {
            if (result.statusCode() / 100 != 2)
                throw new GradleException("Maven publication failed with HTTP " + result.statusCode());
            byte[] bytes = input.readNBytes(65537);
            if (bytes.length > 65536) throw new GradleException("Oversized Maven response.");
            return ElideCloudClient.response(bytes);
        }
    }
}
