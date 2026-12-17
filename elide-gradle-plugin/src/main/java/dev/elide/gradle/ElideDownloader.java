package dev.elide.gradle;

import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Downloads Elide release archives only after their published SHA-256 is verified. */
public final class ElideDownloader {
    private static final Pattern SHA256_LINE = Pattern.compile("^([0-9a-fA-F]{64})(?:\\s+\\*?\\S+)?$");
    private static final Logger LOGGER = Logging.getLogger(ElideDownloader.class);

    private final HttpClient client;
    private final Duration requestTimeout;
    private final PathDeleter pathDeleter;

    public ElideDownloader() {
        this(defaultClient(), Files::deleteIfExists);
    }

    ElideDownloader(HttpClient client) {
        this(client, Files::deleteIfExists);
    }

    ElideDownloader(PathDeleter pathDeleter) {
        this(defaultClient(), pathDeleter);
    }

    ElideDownloader(HttpClient client, PathDeleter pathDeleter) {
        this(client, pathDeleter, Duration.ofMinutes(10));
    }

    ElideDownloader(HttpClient client, Duration requestTimeout) {
        this(client, Files::deleteIfExists, requestTimeout);
    }

    private ElideDownloader(HttpClient client, PathDeleter pathDeleter, Duration requestTimeout) {
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        this.client = client;
        this.pathDeleter = pathDeleter;
    }

    private static HttpClient defaultClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    /** Deletes one temporary download path; the default implementation calls {@link Files#deleteIfExists}. */
    @FunctionalInterface
    interface PathDeleter {
        void delete(Path temporary) throws IOException;
    }

    public void downloadVerified(ElideRelease release, Path archiveTarget) throws IOException, InterruptedException {
        Path absoluteTarget = archiveTarget.toAbsolutePath();
        Path parent = absoluteTarget.getParent();
        Files.createDirectories(parent);
        String prefix = absoluteTarget.getFileName().toString() + ".";
        Path checksumTemporary = null;
        Path archiveTemporary = null;
        Throwable failure = null;
        try {
            checksumTemporary = Files.createTempFile(parent, prefix, ".sha256.tmp");
            archiveTemporary = Files.createTempFile(parent, prefix, ".archive.tmp");
            download(release.checksumUri(), checksumTemporary);
            String expected = parseSha256(Files.readString(checksumTemporary, StandardCharsets.UTF_8));
            download(release.archiveUri(), archiveTemporary);
            String actual = sha256(archiveTemporary);
            if (!MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.US_ASCII),
                    actual.getBytes(StandardCharsets.US_ASCII))) {
                throw new IOException("SHA-256 mismatch for Elide archive " + release.archiveUri());
            }
            Files.move(archiveTemporary, absoluteTarget, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | InterruptedException exception) {
            failure = exception;
            throw exception;
        } catch (RuntimeException | Error exception) {
            failure = exception;
            throw exception;
        } finally {
            if (failure != null) {
                deleteTemporaryFile(checksumTemporary, failure);
                deleteTemporaryFile(archiveTemporary, failure);
            } else {
                cleanTemporaryFile(checksumTemporary);
                cleanTemporaryFile(archiveTemporary);
            }
        }
    }

    private void cleanTemporaryFile(Path temporary) {
        if (temporary == null) {
            return;
        }
        try {
            deleteTempBestEffort(temporary);
        } catch (RuntimeException | Error exception) {
            registerDeleteOnExit(temporary);
            LOGGER.warn(
                    "Unable to delete temporary Elide download file '" + temporary
                            + "'; it may be removed when the build exits.",
                    exception);
        }
    }

    private void deleteTempBestEffort(Path temporary) {
        IOException ioFailure = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                pathDeleter.delete(temporary);
                return;
            } catch (IOException exception) {
                ioFailure = exception;
                if (attempt < 3) {
                    try {
                        Thread.sleep(50L * attempt);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        registerDeleteOnExit(temporary);
        LOGGER.warn(
                "Unable to delete temporary Elide download file '" + temporary
                        + "'; it will be removed when the build exits.",
                ioFailure);
    }

    private static void registerDeleteOnExit(Path temporary) {
        try {
            temporary.toFile().deleteOnExit();
        } catch (RuntimeException ignored) {
            // Best effort; the JVM may still remove the file on exit when it can.
        }
    }

    private static Throwable deleteTemporaryFile(Path temporary, Throwable failure) {
        if (temporary == null) {
            return failure;
        }
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException | RuntimeException | Error exception) {
            return appendSuppressed(failure, exception);
        }
        return failure;
    }

    private static Throwable appendSuppressed(Throwable failure, Throwable next) {
        if (failure == null) {
            return next;
        }
        failure.addSuppressed(next);
        return failure;
    }

    public static String parseSha256(String checksumFile) {
        String checksum = null;
        for (String line : checksumFile.split("\\R")) {
            String candidate = line.trim();
            if (candidate.isEmpty()) {
                continue;
            }
            Matcher matcher = SHA256_LINE.matcher(candidate);
            if (!matcher.matches() || checksum != null) {
                throw new IllegalArgumentException("Expected one SHA-256 checksum");
            }
            checksum = matcher.group(1).toLowerCase(Locale.ROOT);
        }
        if (checksum == null) {
            throw new IllegalArgumentException("Expected one SHA-256 checksum");
        }
        return checksum;
    }

    private void download(URI uri, Path destination) throws IOException, InterruptedException {
        HttpResponse<Path> response = client.send(
                HttpRequest.newBuilder(uri).GET().timeout(requestTimeout).build(),
                HttpResponse.BodyHandlers.ofFile(destination));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Unable to download " + uri + ": HTTP " + response.statusCode());
        }
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
        try (var input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            for (int read; (read = input.read(buffer)) != -1; ) {
                digest.update(buffer, 0, read);
            }
        }
        byte[] bytes = digest.digest();
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            hex.append(Character.forDigit((value >>> 4) & 0xf, 16));
            hex.append(Character.forDigit(value & 0xf, 16));
        }
        return hex.toString();
    }
}
