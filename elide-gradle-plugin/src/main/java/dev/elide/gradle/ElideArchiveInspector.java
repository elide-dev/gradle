package dev.elide.gradle;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.gradle.api.GradleException;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Rejects unsafe archive entries before extraction.
 *
 * <p>Gradle's own {@code tarTree}/{@code zipTree} cannot be relied on for this: it refuses a
 * traversing archive with a generic "the tar might be corrupted" message before any per-entry hook
 * runs, and it materializes a symbolic-link entry as an ordinary empty file, so inspecting the
 * extracted tree afterwards finds nothing to reject. Entry metadata is therefore read directly from
 * the archive first.
 *
 * <p>Only the commons-compress API present in 1.21 is used, because Gradle bundles its own copy
 * (1.21 on the Gradle 7.4.2 consumer floor) which may take precedence at runtime.
 */
final class ElideArchiveInspector {
    private static final long UNIX_FILE_TYPE_MASK = 0xF000L;
    private static final long UNIX_SYMLINK = 0xA000L;

    private ElideArchiveInspector() {
    }

    /**
     * Verifies every entry of a downloaded, checksum-verified archive.
     *
     * @throws GradleException if any entry escapes the staging directory or contains an unsupported link
     */
    static Map<String, String> requireSafeArchive(Path archive, ElidePlatform platform) {
        try {
            if (platform.archiveExtension().equals("zip")) {
                inspectZip(archive);
                return Map.of();
            }
            return inspectTar(archive);
        } catch (IOException exception) {
            // Distinct from a rejected entry: nothing has been extracted at this point, and this is
            // what a truncated download or a proxy error page surfaces as.
            throw new GradleException("Unable to read Elide archive " + archive, exception);
        }
    }

    @SuppressWarnings("deprecation") // Commons Compress 1.21 lacks the newer typed replacement.
    private static Map<String, String> inspectTar(Path archive) throws IOException {
        Map<String, String> aliases = new HashMap<>();
        try (InputStream fileInput = Files.newInputStream(archive);
             InputStream gzipInput = new GZIPInputStream(new BufferedInputStream(fileInput));
             TarArchiveInputStream tarInput = new TarArchiveInputStream(gzipInput)) {
            TarArchiveEntry entry;
            while ((entry = tarInput.getNextTarEntry()) != null) {
                requireContainedName(entry.getName());
                if (entry.isSymbolicLink()) {
                    String name = entry.getName().replaceFirst("^\\./", "");
                    String source = toolchainSource(name, entry.getLinkName());
                    if (source == null || aliases.putIfAbsent(name, source) != null) {
                        throw new GradleException(
                                "Refusing symbolic link in Elide runtime archive: " + entry.getName());
                    }
                }
                if (entry.isLink()) {
                    throw new GradleException(
                            "Refusing hard link in Elide runtime archive: " + entry.getName());
                }
            }
        }
        return Map.copyOf(aliases);
    }

    // Elide 1.7 ships these aliases in its Unix distributions. Never resolve archive-supplied
    // link targets on disk. Map each known pair to the regular file or directory to copy.
    private static String toolchainSource(String name, String target) {
        if (name.equals("lib/svm/builder/clibraries") && target.equals("../clibraries")) {
            return "lib/svm/clibraries";
        }
        String bin = "lib/llvm/toolchain/bin/";
        if (!name.startsWith(bin)) return null;
        String expected = switch (name.substring(bin.length())) {
            case "clang++", "ld.lld", "ld64.lld", "wasm-ld", "arm64-apple-darwin-clang",
                    "x86_64-unknown-linux-gnu-clang", "aarch64-unknown-linux-gnu-clang",
                    "aarch64-unknown-linux-gnu-hwasan-clang" -> "clang";
            case "arm64-apple-darwin-clang++", "x86_64-unknown-linux-gnu-clang++",
                    "aarch64-unknown-linux-gnu-clang++", "aarch64-unknown-linux-gnu-hwasan-clang++" -> "clang++";
            default -> null;
        };
        return target.equals(expected) ? bin + "clang" : null;
    }

    /**
     * Checks both views of a ZIP. {@link ZipFile} reads the central directory, while Gradle's
     * {@code zipTree} has historically streamed local file headers, and the two can disagree: an
     * archive with benign central-directory names and hostile local-header names would otherwise
     * pass inspection and still be extracted.
     */
    @SuppressWarnings("deprecation") // Compatible with Gradle 7 bundled Commons Compress.
    private static void inspectZip(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<ZipArchiveEntry> entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                requireSafeZipEntry(entries.nextElement());
            }
        }
        try (InputStream fileInput = Files.newInputStream(archive);
             ZipArchiveInputStream localHeaders =
                     new ZipArchiveInputStream(new BufferedInputStream(fileInput))) {
            ZipArchiveEntry entry;
            while ((entry = localHeaders.getNextZipEntry()) != null) {
                requireSafeZipEntry(entry);
            }
        }
    }

    private static void requireSafeZipEntry(ZipArchiveEntry entry) {
        if (isSymbolicLink(entry)) {
            throw new GradleException(
                    "Refusing symbolic link in Elide runtime archive: " + entry.getName());
        }
        requireContainedName(entry.getName());
    }

    /**
     * Tests the {@code S_IFLNK} bits in the raw external attributes rather than using
     * {@link ZipArchiveEntry#isUnixSymlink()}, which returns {@code false} unless the entry also
     * declares the Unix platform. A hostile archive can set the link mode while declaring FAT, and
     * this is the gate that is supposed to stop it before anything reaches the filesystem.
     */
    private static boolean isSymbolicLink(ZipArchiveEntry entry) {
        return ((entry.getExternalAttributes() >> 16) & UNIX_FILE_TYPE_MASK) == UNIX_SYMLINK;
    }

    /**
     * Rejects absolute paths, drive-qualified paths, and any {@code ..} segment. The check is on the
     * declared entry name rather than a resolved path, so it does not depend on the host filesystem.
     */
    private static void requireContainedName(String name) {
        String normalized = name.replace('\\', '/');
        // Any leading drive designator, not only a drive-absolute one: a drive-relative name such
        // as C:file resolves against that drive's own current directory, which is not the staging
        // directory either.
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new GradleException("Refusing Elide archive entry outside runtime staging directory");
        }
        for (String segment : normalized.split("/")) {
            if (segment.equals("..")) {
                throw new GradleException("Refusing Elide archive entry outside runtime staging directory");
            }
        }
    }
}
