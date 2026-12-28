package net.raumzeitfalle.repackage.build;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import net.raumzeitfalle.repackage.build.JobHistory.Entry;
import net.raumzeitfalle.repackage.build.JobLog.Line;
import net.raumzeitfalle.repackage.build.JobLog.Stream;

import tools.jackson.databind.json.JsonMapper;

class JobHistoryTest {

    @TempDir
    Path directory;

    @Test
    void keepsLogsAfterARestart() {
        String id = UUID.randomUUID().toString();
        create(10).add(id, new Entry(Job.Status.CANCELLED, List.of()));
        Entry entry = new Entry(Job.Status.SUCCEEDED,
                List.of(new Line(Stream.INFO, "Packaging \"Ü\""), new Line(Stream.STDERR, "a\nb")));
        create(10).add(id, entry); // the cancelled job was restarted

        assertEquals(Optional.of(entry), create(10).find(id));
        assertEquals(Optional.empty(), create(10).find(UUID.randomUUID().toString()));
    }

    @Test
    void deletesTheOldestLogs() throws IOException {
        List<String> ids = java.util.stream.Stream.generate(() -> UUID.randomUUID().toString()).limit(4).toList();
        JobHistory history = create(3);
        for (int i = 0; i < ids.size(); i++) {
            history.add(ids.get(i), new Entry(Job.Status.FAILED, List.of()));
            if (i < 3) { // the second one is the oldest
                Files.setLastModifiedTime(directory.resolve("history/" + ids.get(i) + ".json"),
                        FileTime.from(Instant.now().minusSeconds(i == 1 ? 1000 : 500)));
            }
        }

        assertEquals(List.of(true, false, true, true), ids.stream().map(id -> history.find(id).isPresent()).toList());
    }

    /** The IDs come from requests. */
    @ParameterizedTest
    @ValueSource(strings = { "../secret", "secret", "", "..", "00000000-0000-0000-0000-000000000000/../../secret" })
    void doesNotReadOtherFiles(String id) throws IOException {
        Files.createDirectories(directory.resolve("history"));
        for (String file : List.of("secret.json", "history/secret.json")) {
            Files.writeString(directory.resolve(file), "{\"status\":\"FAILED\",\"lines\":[]}");
        }

        assertEquals(Optional.empty(), create(3).find(id));
    }

    private JobHistory create(int maxEntries) {
        PackagingConfig settings = (PackagingConfig) Proxy.newProxyInstance(PackagingConfig.class.getClassLoader(),
                new Class<?>[] { PackagingConfig.class }, (proxy, method, arguments) -> switch (method.getName()) {
                    case "workDir" -> directory;
                    case "maxJobLogs" -> maxEntries;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return new JobHistory(settings, new JsonMapper());
    }
}
