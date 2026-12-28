package net.raumzeitfalle.repackage.build;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import net.raumzeitfalle.repackage.TestConfigs;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.*;
import net.raumzeitfalle.repackage.config.Payload;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A cancelled job must not continue until the end of a large file. */
class InterruptibleTest {

    /** It takes much longer than the test to read this, but it needs no space. */
    private static final long SIZE = 1L << 40;

    @TempDir
    Path directory;

    private Path file;

    @BeforeEach
    void createLargeFile() throws Exception {
        file = Files.createDirectory(directory.resolve("files")).resolve("large");
        try (RandomAccessFile large = new RandomAccessFile(file.toFile(), "rw")) {
            large.setLength(SIZE);
        }
    }

    @Test
    void stopsToCreateAnArchive() throws Exception {
        assertStops(() -> {
            Archives.zip(file.getParent(), "root", directory.resolve("result.zip"), true, Set.of());
            return null;
        });
    }

    @Test
    void stopsToCompareUploads() throws Exception {
        InstallerConfig config = TestConfigs.config(Scope.PER_USER, List.of(), List.of(),
                List.of(new ExtraItem("large", false, SIZE, new Upload("key", "large"), "")), null, null);
        Path target = Files.createDirectory(directory.resolve("payload"));

        assertStops(() -> {
            try (JobLog log = new JobLog(directory.resolve("log"))) {
                return new Unpacker(null, Map.of("key", file), target).unpack(Payload.of(config), true, false, log);
            }
        });

        assertTrue(Files.exists(file));
    }

    private static void assertStops(Callable<?> operation) throws InterruptedException {
        AtomicReference<Exception> result = new AtomicReference<>();
        Thread thread = Thread.ofPlatform().daemon().start(() -> {
            try {
                operation.call();
            } catch (Exception e) {
                result.set(e);
            }
        });
        Thread.sleep(300);
        assertTrue(thread.isAlive());
        thread.interrupt();
        assertTrue(thread.join(Duration.ofSeconds(5)), "still running");
        assertInstanceOf(InterruptedException.class, result.get());
    }
}
