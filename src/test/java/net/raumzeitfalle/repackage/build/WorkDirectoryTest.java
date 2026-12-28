package net.raumzeitfalle.repackage.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.quarkus.runtime.configuration.MemorySize;

class WorkDirectoryTest {

    @TempDir
    Path directory;

    /** Another running application. The test kills it, like a crash or the kernel would do. */
    static final class OtherApplication {
        public static void main(String[] args) throws Exception {
            Path directory = Path.of(args[0]);
            WorkDirectory workDirectory = create(directory, 0);
            workDirectory.open();
            createLeftovers(directory);
            System.out.println("ready");
            Thread.sleep(Duration.ofMinutes(1));
            workDirectory.close();
        }
    }

    @Test
    void deletesLeftoversOfCrashedApplicationButNotOfRunningOne() throws Exception {
        Process other = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-cp",
                System.getProperty("java.class.path"), OtherApplication.class.getName(), directory.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            assertEquals("ready", other.inputReader().readLine());

            WorkDirectory whileRunning = create(directory, 0);
            whileRunning.open();
            whileRunning.close();
            assertTrue(Files.exists(directory.resolve("job-1/uploads/0")));
            assertTrue(Files.exists(directory.resolve("incoming/partial")));
        } finally {
            other.destroyForcibly().waitFor();
        }

        WorkDirectory afterCrash = create(directory, 0);
        afterCrash.open();
        afterCrash.close();
        assertEquals(List.of("incoming", "lock", "other"), names(directory));
        assertEquals(List.of(), names(directory.resolve("incoming")));
    }

    @Test
    void regularCleanupKeepsActiveAndRecentJobs() throws Exception {
        WorkDirectory workDirectory = create(directory, 0);
        workDirectory.open();
        createLeftovers(directory);
        Files.createDirectories(directory.resolve("job-active"));
        Files.createDirectories(directory.resolve("job-recent"));
        for (String old : List.of("job-1", "job-active", "incoming/partial")) {
            Files.setLastModifiedTime(directory.resolve(old), FileTime.from(Instant.now().minusSeconds(7200)));
        }

        workDirectory.deleteOlderThan(Instant.now().minusSeconds(3600), "job-active"::equals);
        workDirectory.close();

        assertEquals(List.of("incoming", "job-active", "job-recent", "lock", "other"), names(directory));
        assertEquals(List.of(), names(directory.resolve("incoming")));
    }

    @Test
    void countsLinkedFilesOnce() throws Exception {
        WorkDirectory workDirectory = create(directory, 0);
        workDirectory.open();
        Path upload = Files.createDirectories(directory.resolve("job-1/uploads")).resolve("0");
        Files.write(upload, new byte[5000]);
        Files.createLink(Files.createDirectories(directory.resolve("job-1/sources/payload")).resolve("a"), upload);
        Files.write(directory.resolve("job-1/sources/b"), new byte[1]);
        Files.createDirectories(directory.resolve("incoming"));

        assertEquals(Map.of("job-1", 3L * 4096, "incoming", 0L, "lock", 0L), workDirectory.sizes());
        workDirectory.close();
    }

    @Test
    void keepsReserveFree() {
        long usable = directory.toFile().getUsableSpace();

        assertTrue(create(directory, 0).spaceProblem(1).isEmpty());
        assertFalse(create(directory, 0).spaceProblem(2 * usable).isEmpty());
        assertFalse(create(directory, 2 * usable).spaceProblem(0).isEmpty());
    }

    private static void createLeftovers(Path directory) throws IOException {
        Files.createDirectories(directory.resolve("job-1/uploads"));
        Files.writeString(directory.resolve("job-1/uploads/0"), "x");
        Files.createDirectories(directory.resolve("incoming"));
        Files.writeString(directory.resolve("incoming/partial"), "x");
        Files.writeString(directory.resolve("other"), "not from this application");
    }

    private static List<String> names(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private static WorkDirectory create(Path directory, long minFreeSpace) {
        PackagingConfig settings = (PackagingConfig) Proxy.newProxyInstance(PackagingConfig.class.getClassLoader(),
                new Class<?>[] { PackagingConfig.class }, (proxy, method, arguments) -> switch (method.getName()) {
                    case "workDir" -> directory;
                    case "minFreeSpace" -> new MemorySize(BigInteger.valueOf(minFreeSpace));
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return new WorkDirectory(settings);
    }
}
