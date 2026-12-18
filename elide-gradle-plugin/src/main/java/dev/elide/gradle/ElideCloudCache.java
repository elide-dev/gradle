package dev.elide.gradle;

import org.gradle.StartParameter;
import org.gradle.api.logging.Logging;
import org.gradle.caching.*;
import org.gradle.caching.configuration.AbstractBuildCache;
import javax.inject.Inject;
import java.io.*;
import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/** Remote cache backed by an enrolled device, a supplied lease, or a scoped Cloud project lease. */
public class ElideCloudCache extends AbstractBuildCache {
    private String executable = "elide-cloud", project = "";
    private boolean organization;

    /** Read-only remote by default. */
    public ElideCloudCache() { setPush(false); }
    /** Cloud CLI executable. */
    public String getExecutable() { return executable; }
    /** Set the Cloud CLI executable. */
    public void setExecutable(String value) { executable = value; }
    /** Optional project for automatic lease acquisition. */
    public String getProject() { return project; }
    /** Request a lease using the CLI's account token. */
    public void setProject(String value) { project = value; }
    /** Whether the requested project lease uses organization sharing. */
    public boolean isOrganization() { return organization; }
    /** Explicitly opt into organization sharing. */
    public void setOrganization(boolean value) { organization = value; }

    /** Creates a fresh cache service for the current invocation. */
    public static class Factory implements BuildCacheServiceFactory<ElideCloudCache> {
        private final StartParameter start;
        /** Gradle supplies current offline policy. */
        @Inject public Factory(StartParameter start) { this.start = start; }

        @Override public BuildCacheService createBuildCacheService(ElideCloudCache config, Describer description) {
            description.type("Elide Cloud");
            return new Remote(config, start.isOffline());
        }
    }

    private static final class Remote implements BuildCacheService {
        private final ElideCloudClient client;
        private final boolean offline, push;
        private final LongAdder hits = new LongAdder(), misses = new LongAdder(), bytes = new LongAdder();
        private volatile boolean unavailable;

        Remote(ElideCloudCache config, boolean offline) {
            this.offline = offline;
            push = config.isPush();
            client = new ElideCloudClient(config.executable, config.project, config.organization, push, 35000);
        }

        @Override public boolean load(BuildCacheKey key, BuildCacheEntryReader reader) {
            if (offline || unavailable) return false;
            try {
                var dir = Files.createTempDirectory("elide-cache-");
                var file = dir.resolve("entry");
                try {
                    var receipt = client.object("cache", "gradle-get", Map.of("key", key.getHashCode()),
                            "--output", file.toString());
                    if (receipt == null) { misses.increment(); return false; }
                    ElideCloudClient.verify(receipt, ElideDownloader.sha256(file));
                    try (var in = Files.newInputStream(file)) { reader.readFrom(in); }
                    hits.increment();
                    bytes.add(Files.size(file));
                    return true;
                } finally { Files.deleteIfExists(file); Files.deleteIfExists(dir); }
            } catch (IOException | RuntimeException failure) {
                disable();
                return false;
            }
        }

        @Override public void store(BuildCacheKey key, BuildCacheEntryWriter writer) {
            if (offline || unavailable || !push || writer.getSize() > ElideCloudClient.LIMIT) return;
            try {
                var file = Files.createTempFile("elide-cache-", ".bin");
                try {
                    try (var out = Files.newOutputStream(file)) { writer.writeTo(out); }
                    if (Files.size(file) > ElideCloudClient.LIMIT) return;
                    client.object("cache", "gradle-put", Map.of("key", key.getHashCode()), "--input", file.toString());
                    bytes.add(Files.size(file));
                } finally { Files.deleteIfExists(file); }
            } catch (IOException | RuntimeException failure) { disable(); }
        }

        private void disable() {
            unavailable = true;
            Logging.getLogger(ElideCloudCache.class).info("Elide Cloud cache unavailable or invalid. Continuing locally.");
        }

        @Override public void close() {
            client.close();
            Logging.getLogger(ElideCloudCache.class).info("Elide Cloud cache hits={}, misses={}, bytes={}", hits, misses, bytes);
        }
    }
}
