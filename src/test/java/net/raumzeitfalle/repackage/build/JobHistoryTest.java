package net.raumzeitfalle.repackage.build;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Comparator;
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

    private static final Instant CREATED = Instant.parse("2026-12-29T16:00:00.123Z");

    @TempDir
    Path directory;

    @Test
    void keepsLogsAfterARestart() {
        String id = UUID.randomUUID().toString();
        create(10).add(id, entry("eva", Job.Status.CANCELLED));
        Entry entry = new Entry("eva", Job.Goal.BUNDLE, "My App 1.0", CREATED, Job.Status.SUCCEEDED,
                List.of(new Line(Stream.INFO, "Packaging \"Ü\""), new Line(Stream.STDERR, "a\nb")));
        create(10).add(id, entry); // the cancelled job was restarted

        assertEquals(Optional.of(entry), create(10).find(id));
        assertEquals(Optional.empty(), create(10).find(UUID.randomUUID().toString()));
    }

    @Test
    void listsTheJobsOfAUser() throws IOException {
        List<String> ids = ids(3);
        JobHistory history = create(10);
        history.add(ids.get(0), entry("eva", Job.Status.CANCELLED));
        history.add(ids.get(1), entry("Eva", Job.Status.FAILED));
        history.add(ids.get(2), entry("eva", Job.Status.SUCCEEDED));

        assertEquals(List.of(summary(ids.get(1), Job.Status.FAILED)), history.list("Eva", false));
        assertEquals(List.of(), history.list("", false));
        assertEquals(List.of(Job.Status.CANCELLED, Job.Status.SUCCEEDED), statuses(history));

        history.add(ids.get(0), entry("eva", Job.Status.FAILED)); // it was restarted
        create(10).add(ids.get(1), entry("eva", Job.Status.FAILED)); // by another instance of the application
        assertEquals(List.of(Job.Status.SUCCEEDED, Job.Status.FAILED, Job.Status.FAILED), statuses(history));
        assertEquals(statuses(history), statuses(create(10)), "after a restart");
    }

    private static List<Job.Status> statuses(JobHistory history) throws IOException {
        return history.list("eva", false).stream().map(Job.Summary::status).sorted(Comparator.comparing(
                status -> List.of(Job.Status.CANCELLED, Job.Status.SUCCEEDED, Job.Status.FAILED).indexOf(status))).toList();
    }

    /** They only stored the status and the log. */
    @Test
    void listsJobsOfOlderVersionsSeparately() throws IOException {
        List<String> ids = ids(5);
        Path history = Files.createDirectories(directory.resolve("history"));
        for (String file : List.of(ids.get(0) + ".json", "other.json")) {
            Files.writeString(history.resolve(file), """
                    {"status":"SUCCEEDED","lines":[{"stream":"INFO","text":"Waiting for a free slot"},
                    {"stream":"INFO","text":"Packaging My App 1.0"},{"stream":"INFO","text":"Packaging x"}]}""");
            Files.setLastModifiedTime(history.resolve(file), FileTime.from(CREATED));
        }
        List<String> damaged = List.of("", "{\"status\":", "null", "{}");
        for (int i = 0; i < damaged.size(); i++) {
            Files.writeString(history.resolve(ids.get(i + 1) + ".json"), damaged.get(i));
        }

        assertEquals(List.of(new Job.Summary(ids.get(0), null, "My App 1.0", CREATED, Job.Status.SUCCEEDED)),
                create(10).list("eva", true));
        assertEquals(List.of(), create(10).list("eva", false));
        assertEquals(3, create(10).find(ids.get(0)).orElseThrow().lines().size());
    }

    @Test
    void deletesTheHistoryOfAUser() throws IOException {
        List<String> ids = ids(4);
        JobHistory history = create(10);
        history.add(ids.get(0), entry("eva", Job.Status.FAILED));
        history.add(ids.get(1), entry("eva", Job.Status.CANCELLED));
        history.add(ids.get(2), entry("adam", Job.Status.FAILED));
        history.add(ids.get(3), new Entry(null, null, null, null, Job.Status.FAILED, List.of())); // from an older version

        history.delete("eva", false, ids.get(1)::equals);

        assertEquals(List.of(summary(ids.get(1), Job.Status.CANCELLED)), history.list("eva", false));
        assertEquals(List.of(false, true, true, true), ids.stream().map(id -> history.find(id).isPresent()).toList());

        history.delete("eva", true, id -> false);
        assertEquals(List.of(false, false, true, false), ids.stream().map(id -> history.find(id).isPresent()).toList());
    }

    /** The limit applies to each user, so nobody loses the history because of the jobs of somebody else. */
    @Test
    void deletesTheOldestLogs() throws IOException {
        List<String> ids = ids(4);
        JobHistory history = create(3);
        String other = UUID.randomUUID().toString();
        history.add(other, entry("adam", Job.Status.FAILED));
        Files.setLastModifiedTime(directory.resolve("history/" + other + ".json"), FileTime.from(CREATED.minusSeconds(9999)));
        for (int i = 0; i < ids.size(); i++) {
            history.add(ids.get(i), entry("eva", Job.Status.FAILED));
            if (i < 3) { // the second one is the oldest
                Files.setLastModifiedTime(directory.resolve("history/" + ids.get(i) + ".json"),
                        FileTime.from(Instant.now().minusSeconds(i == 1 ? 1000 : 500)));
            }
        }

        assertEquals(List.of(true, false, true, true), ids.stream().map(id -> history.find(id).isPresent()).toList());
        assertEquals(3, history.list("eva", false).size());
        assertEquals(List.of(summary(other, Job.Status.FAILED)), history.list("adam", false));
    }

    private static List<String> ids(int count) {
        return java.util.stream.Stream.generate(() -> UUID.randomUUID().toString()).limit(count).toList();
    }

    private static Entry entry(String user, Job.Status status) {
        return new Entry(user, Job.Goal.INSTALLER, "My App 1.0", CREATED, status, List.of());
    }

    private static Job.Summary summary(String id, Job.Status status) {
        return new Job.Summary(id, Job.Goal.INSTALLER, "My App 1.0", CREATED, status);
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
