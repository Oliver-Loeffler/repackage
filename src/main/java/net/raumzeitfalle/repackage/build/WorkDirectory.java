package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.logging.Logger;

/**
 * The directory for uploads and jobs. It makes sure that the space is freed again, even if the application crashed.
 * <p>
 * Nobody can access the jobs of a previous run, so all of them are deleted at the start. Each running application holds a
 * shared lock on a file in the directory. If the start can get an exclusive one, no other application uses the directory.
 * The operating system releases the lock when a process ends, no matter how.
 */
@ApplicationScoped
public class WorkDirectory {

    private static final Logger LOG = Logger.getLogger(WorkDirectory.class);

    /** Quarkus stores uploads here while they are received, see application.properties. */
    private static final String INCOMING = "incoming";
    private static final String LOCK_FILE = "lock";
    /** Most file systems store files in blocks of this size, which matters for packages with many small ones. */
    private static final long BLOCK_SIZE = 4096;

    private final Path path;
    private final long minFreeSpace;
    private FileChannel lockFile;

    WorkDirectory(PackagingConfig settings) {
        this.path = settings.workDir().toAbsolutePath();
        this.minFreeSpace = settings.minFreeSpace().asLongValue();
    }

    @PostConstruct
    void open() throws IOException {
        Files.createDirectories(path);
        lockFile = FileChannel.open(path.resolve(LOCK_FILE), StandardOpenOption.CREATE, StandardOpenOption.READ,
                StandardOpenOption.WRITE);
        try (FileLock exclusive = lockFile.tryLock()) {
            if (exclusive != null) {
                int count = deleteEntries(name -> false, Instant.MAX);
                if (count > 0) {
                    LOG.infof("Deleted %d leftovers of a previous run in %s", count, path);
                }
            } else {
                LOG.infof("%s is also used by another running application, leftovers are not deleted", path);
            }
        }
        lockFile.lock(0, Long.MAX_VALUE, true);
    }

    @PreDestroy
    void close() throws IOException {
        lockFile.close();
    }

    /** Has to be called before the application accepts requests, so that the cleanup cannot affect new uploads. */
    public void prepare() {
        // The first call of any method creates the instance, which does the cleanup.
    }

    Path path() {
        return path;
    }

    /**
     * Checks whether there is enough space, apart from a reserve for the rest of the system.
     *
     * @return a message for the user if there is not
     */
    public Optional<String> spaceProblem(long required) {
        long available = Math.max(0, freeSpace() - minFreeSpace);
        if (required < available) {
            return Optional.empty();
        }
        return Optional.of("not enough disk space, about " + megabytes(required) + " are needed and "
                + megabytes(available) + " are available");
    }

    long freeSpace() {
        return path.toFile().getUsableSpace();
    }

    /** The disk space that the files in the directory need, by the name of each entry in it. */
    Map<String, Long> sizes() throws IOException {
        Map<String, Long> result = new HashMap<>();
        try (var entries = Files.newDirectoryStream(path)) {
            for (Path entry : entries) {
                result.put(entry.getFileName().toString(), size(entry));
            }
        }
        return result;
    }

    private static long size(Path fileOrDirectory) throws IOException {
        // Uploads can be linked into the package, so they are found twice.
        Set<Object> files = new HashSet<>();
        long[] size = { 0 };
        Files.walkFileTree(fileOrDirectory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.fileKey() == null || files.add(attributes.fileKey())) {
                    size[0] += Math.ceilDiv(attributes.size(), BLOCK_SIZE) * BLOCK_SIZE;
                }
                return FileVisitResult.CONTINUE;
            }

            // Running jobs delete files at the same time.
            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        return size[0];
    }

    private static String megabytes(long bytes) {
        return String.format(Locale.ENGLISH, "%,d MB", Math.ceilDiv(bytes, 1_000_000));
    }

    /**
     * Deletes the jobs and uploads that were not changed since the limit.
     *
     * @param active whether the job with this directory name still needs its files
     */
    void deleteOlderThan(Instant limit, Predicate<String> active) throws IOException {
        deleteEntries(active, limit);
    }

    private int deleteEntries(Predicate<String> keep, Instant limit) throws IOException {
        int count = 0;
        try (var jobs = Files.newDirectoryStream(path, Job.DIRECTORY_PREFIX + "*")) {
            for (Path job : jobs) {
                if (!keep.test(job.getFileName().toString()) && isOlder(job, limit)) {
                    delete(job);
                    count++;
                }
            }
        }
        Path incoming = path.resolve(INCOMING);
        if (Files.isDirectory(incoming)) {
            try (var uploads = Files.newDirectoryStream(incoming)) {
                for (Path upload : uploads) {
                    if (isOlder(upload, limit)) {
                        delete(upload);
                        count++;
                    }
                }
            }
        }
        return count;
    }

    /** @return false if the file does not exist any more */
    boolean isNewerThan(Instant limit, Path file) {
        return Files.exists(file) && !isOlder(file, limit);
    }

    private static boolean isOlder(Path file, Instant limit) {
        try {
            return Files.getLastModifiedTime(file).toInstant().isBefore(limit);
        } catch (IOException e) {
            return false; // deleted in the meantime
        }
    }

    /** Deletes a file or directory if it exists. A failure is only logged, the regular cleanup tries it again. */
    void delete(Path fileOrDirectory) {
        if (!Files.exists(fileOrDirectory)) {
            return;
        }
        try {
            Files.walkFileTree(fileOrDirectory, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException e) throws IOException {
                    if (e != null) {
                        throw e;
                    }
                    Files.deleteIfExists(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            LOG.warnf(e, "Cannot delete %s", fileOrDirectory);
        }
    }
}
