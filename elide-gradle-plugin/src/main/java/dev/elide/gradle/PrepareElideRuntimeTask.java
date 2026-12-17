package dev.elide.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ArchiveOperations;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileCopyDetails;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.logging.Logger;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Prepares one checksum-verified Elide distribution in Gradle User Home. */
@DisableCachingByDefault(because = "The runtime cache is shared between independent builds.")
public abstract class PrepareElideRuntimeTask extends DefaultTask {
    @Inject
    public PrepareElideRuntimeTask() {
        onlyIf("the selected Elide runtime is managed",
                ignored -> getRuntimeSource().get() == ElideRuntimeSource.MANAGED);
        getOutputs().upToDateWhen(ignored -> cacheEntryIsComplete());
    }

    @Input
    public abstract Property<ElideRuntimeSource> getRuntimeSource();

    @Input
    public abstract Property<String> getRuntimeVersion();

    @Input
    public abstract Property<String> getPlatformOs();

    @Input
    public abstract Property<String> getPlatformArch();

    @Input
    public abstract Property<String> getArchiveExtension();

    @Input
    public abstract Property<String> getExecutableName();

    @Input
    public abstract Property<String> getReleaseBaseUri();

    @Input
    public abstract Property<Boolean> getOffline();

    @OutputDirectory
    public abstract DirectoryProperty getRuntimeDirectory();

    @Inject
    protected abstract ArchiveOperations getArchiveOperations();

    @Inject
    protected abstract FileSystemOperations getFileSystemOperations();

    @TaskAction
    public void prepareRuntime() throws IOException, InterruptedException {
        Path runtimeDirectory = getRuntimeDirectory().get().getAsFile().toPath();
        Path versionDirectory = runtimeDirectory.getParent();
        Path lockFile = versionDirectory.resolve(runtimeDirectory.getFileName() + ".lock");
        Files.createDirectories(versionDirectory);
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = lock(channel, getLogger(), LOCK_WAIT_TIMEOUT)) {
            prepareWhileLocked(runtimeDirectory);
        }
    }

    private void prepareWhileLocked(Path runtimeDirectory) throws IOException, InterruptedException {
        ElidePlatform platform = platform();
        Path executable = runtimeDirectory.resolve("bin").resolve(platform.executableName());
        if (isComplete(runtimeDirectory, executable)) {
            return;
        }
        if (hasValidMarkerAndRegularExecutable(runtimeDirectory, executable)) {
            validateExecutable(executable, platform);
            if (isComplete(runtimeDirectory, executable)) {
                return;
            }
        }
        if (getOffline().get()) {
            throw new GradleException("Elide runtime version " + getRuntimeVersion().get()
                    + " is not cached at " + runtimeDirectory);
        }

        Path staging = runtimeDirectory.resolveSibling(runtimeDirectory.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            Files.createDirectories(staging);
            ElideRelease release = new ElideRelease(
                    java.net.URI.create(getReleaseBaseUri().get()),
                    getRuntimeVersion().get(),
                    platform);
            Path archive = staging.resolve(platform.assetName());
            new ElideDownloader().downloadVerified(release, archive);
            String archiveChecksum = ElideDownloader.sha256(archive);
            extract(archive, staging, platform);
            Path stagedExecutable = staging.resolve("bin").resolve(platform.executableName());
            validateExecutable(stagedExecutable, platform);
            Files.deleteIfExists(archive);
            Files.writeString(staging.resolve(".complete"), archiveChecksum + "\n", StandardCharsets.US_ASCII,
                    StandardOpenOption.CREATE_NEW);
            deleteRecursively(runtimeDirectory);
            promote(staging, runtimeDirectory);
        } finally {
            deleteRecursively(staging);
        }
    }

    private boolean isComplete(Path runtimeDirectory, Path executable) {
        if (!hasValidMarkerAndRegularExecutable(runtimeDirectory, executable)) {
            return false;
        }
        return getPlatformOs().get().equals("windows") || Files.isExecutable(executable);
    }

    private boolean cacheEntryIsComplete() {
        Path runtimeDirectory = getRuntimeDirectory().get().getAsFile().toPath();
        Path executable = runtimeDirectory.resolve("bin").resolve(getExecutableName().get());
        return isComplete(runtimeDirectory, executable);
    }

    private ElidePlatform platform() {
        return new ElidePlatform(
                getPlatformOs().get(),
                getPlatformArch().get(),
                getArchiveExtension().get(),
                getExecutableName().get());
    }

    private static boolean hasValidMarkerAndRegularExecutable(Path runtimeDirectory, Path executable) {
        Path complete = runtimeDirectory.resolve(".complete");
        if (!Files.isRegularFile(complete, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(executable, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            ElideDownloader.parseSha256(Files.readString(complete, StandardCharsets.US_ASCII));
            return true;
        } catch (IOException | IllegalArgumentException ignored) {
            return false;
        }
    }

    private void extract(Path archive, Path staging, ElidePlatform platform) throws IOException {
        Map<String, String> aliases = ElideArchiveInspector.requireSafeArchive(archive, platform);
        getFileSystemOperations().copy(copy -> {
            copy.from(platform.archiveExtension().equals("zip")
                    ? getArchiveOperations().zipTree(archive.toFile())
                    : getArchiveOperations().tarTree(archive.toFile()));
            copy.into(staging.toFile());
            copy.setIncludeEmptyDirs(false);
            copy.eachFile(file -> {
                requireSafeDestination(staging, file);
                if (aliases.containsKey(file.getPath().replaceFirst("^\\./", ""))) file.exclude();
            });
        });
        rejectSymbolicLinks(staging);
        for (var alias : aliases.entrySet()) {
            Path source = staging.resolve(alias.getValue());
            Path destination = staging.resolve(alias.getKey());
            Files.createDirectories(destination.getParent());
            if (alias.getValue().equals("lib/svm/clibraries") && Files.isDirectory(source)) {
                Files.createDirectory(destination);
                getFileSystemOperations().copy(copy -> {
                    copy.from(source.toFile());
                    copy.into(destination.toFile());
                });
            } else if (Files.isRegularFile(source)) {
                Files.copy(source, destination, StandardCopyOption.COPY_ATTRIBUTES);
            } else {
                throw new GradleException("Missing Elide toolchain alias source: " + alias.getValue());
            }
        }
    }

    private static void requireSafeDestination(Path staging, FileCopyDetails file) {
        Path destination = staging.resolve(file.getRelativePath().getPathString()).normalize();
        if (!destination.startsWith(staging)) {
            throw new GradleException("Refusing Elide archive entry outside runtime staging directory");
        }
        for (Path parent = destination.getParent(); parent != null && !parent.equals(staging);
             parent = parent.getParent()) {
            if (Files.isSymbolicLink(parent)) {
                throw new GradleException("Refusing Elide archive entry below symbolic link: " + file.getPath());
            }
        }
    }

    private static void rejectSymbolicLinks(Path staging) {
        try {
            Files.walkFileTree(staging, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (Files.isSymbolicLink(file)) {
                        throw new GradleException("Refusing symbolic link in Elide runtime archive: " + file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException exception) {
            throw new GradleException("Unable to validate extracted Elide runtime", exception);
        }
    }

    private static void validateExecutable(Path executable, ElidePlatform platform) throws IOException {
        if (!Files.isRegularFile(executable, LinkOption.NOFOLLOW_LINKS)) {
            throw new GradleException("Elide archive does not contain " + executable.getFileName());
        }
        if (!platform.os().equals("windows")) {
            try {
                Files.setPosixFilePermissions(executable, Set.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE,
                        PosixFilePermission.GROUP_READ,
                        PosixFilePermission.GROUP_EXECUTE,
                        PosixFilePermission.OTHERS_READ,
                        PosixFilePermission.OTHERS_EXECUTE));
            } catch (UnsupportedOperationException exception) {
                throw new GradleException("Unable to set executable permissions for " + executable, exception);
            }
        }
    }

    private static void promote(Path staging, Path runtimeDirectory) throws IOException {
        try {
            Files.move(staging, runtimeDirectory, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(staging, runtimeDirectory);
        }
    }

    private static final Duration LOCK_WAIT_TIMEOUT = Duration.ofMinutes(30);

    static FileLock lock(FileChannel channel, Logger logger, Duration timeout)
            throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        boolean reported = false;
        while (true) {
            try {
                FileLock fileLock = channel.tryLock();
                if (fileLock != null) {
                    return fileLock;
                }
            } catch (OverlappingFileLockException ignored) {
            }
            if (!reported) {
                logger.lifecycle("Waiting for Elide runtime lock held by another build...");
                reported = true;
            }
            if (System.nanoTime() >= deadline) {
                throw new GradleException("Timed out waiting for Elide runtime lock; another build may be stuck");
            }
            Thread.sleep(50);
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException exception) throws IOException {
                if (exception != null) {
                    throw exception;
                }
                Files.deleteIfExists(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
