package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.*;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;
import java.io.IOException;
import java.nio.file.*;
import java.util.Map;

/** Publishes one file or an archive supplied by a Gradle producer. */
@DisableCachingByDefault(because = "Explicit publication has a remote side effect.")
public abstract class ElideCloudUpload extends ElideCloudArtifact {
    /** File to publish. */
    @InputFile @PathSensitive(PathSensitivity.NAME_ONLY) public abstract RegularFileProperty getSource();
    /** Optional retention deadline in Unix milliseconds. */
    @Input @Optional public abstract Property<Long> getRetainUntil();
    /** Validate and show the digest locally. */
    @Input @Option(option="preview", description="Print the object manifest without uploading.")
    public abstract Property<Boolean> getPreview();

    /** Infer the filename from the producer. */
    public ElideCloudUpload() {
        getFilename().convention(getSource().map(file -> file.getAsFile().getName()));
        getPreview().convention(false);
        getOutputs().upToDateWhen(task -> false);
    }

    /** Upload immutable bytes and verify the published digest with HEAD. */
    @TaskAction public void publish() throws IOException {
        var path = address();
        var file = getSource().get().getAsFile().toPath();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > ElideCloudClient.ARTIFACT_LIMIT)
            throw new GradleException("Choose a regular artifact up to 256 MiB.");
        var digest = ElideDownloader.sha256(file);
        if (getPreview().get()) {
            getLogger().lifecycle("Cloud preview {} size={} sha256={}", path, Files.size(file), digest);
            return;
        }
        var client = online();
        var metadata = new java.util.LinkedHashMap<String,Object>();
        metadata.put("attributes", Map.of("producer", "gradle", "sha256", digest));
        if (getRetainUntil().isPresent()) metadata.put("lifecycle", Map.of("retainUntil", getRetainUntil().get()));
        client.upload(path, metadata, file, digest, getTemporaryDir().toPath());
        ElideCloudClient.verify(client.object("artifacts", "head", path), digest);
    }
}
