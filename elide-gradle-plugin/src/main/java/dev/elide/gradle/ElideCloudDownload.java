package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.*;
import org.gradle.work.DisableCachingByDefault;
import java.io.IOException;
import java.nio.file.*;

/** Downloads an immutable artifact and checks its SHA-256 before replacing the destination. */
@DisableCachingByDefault(because = "Recheck authorization for each download.")
public abstract class ElideCloudDownload extends ElideCloudArtifact {
    /** Local destination file. */
    @OutputFile public abstract RegularFileProperty getDestination();
    /** Optional independently trusted digest. */
    @Input @Optional public abstract Property<String> getSha256();
    /** Always check current authorization. */
    public ElideCloudDownload() { getOutputs().upToDateWhen(task -> false); }

    /** Publish only verified downloads to downstream tasks. */
    @TaskAction public void fetch() throws IOException {
        var path = address();
        var client = online();
        var target = getDestination().get().getAsFile().toPath();
        var dir = Files.createTempDirectory(target.getParent(), ".elide-download-");
        var file = dir.resolve("object");
        try {
            client.download(path, file);
            if (getSha256().isPresent() && !getSha256().get().equalsIgnoreCase(ElideDownloader.sha256(file)))
                throw new GradleException("Artifact does not match the pinned SHA-256.");
            Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(file); Files.deleteIfExists(dir); }
    }
}
