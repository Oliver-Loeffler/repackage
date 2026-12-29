package net.raumzeitfalle.repackage;

import static io.restassured.RestAssured.given;
import static net.raumzeitfalle.repackage.TestConfigs.config;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import net.raumzeitfalle.repackage.build.PackagingConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.*;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.path.json.JsonPath;
import tools.jackson.databind.json.JsonMapper;

/** Only one job can run at a time, and its wixl does not end as long as the file "hang" exists. */
@QuarkusTest
@ExtendWith(TestLogin.class)
@TestProfile(CancelTest.HangingWixl.class)
class CancelTest {

    private static final Path DIRECTORY = Path.of("target/test-cancel").toAbsolutePath();
    static final Path HANG = DIRECTORY.resolve("hang");

    public static class HangingWixl implements QuarkusTestProfile {

        /** While it hangs, another process continues to write files. */
        private static final String SCRIPT = """
                #!/bin/sh
                case "$*" in *main.wxs) if [ -e "%s" ]; then
                  echo "wixl hangs"
                  (while :; do mkdir -p late/$(date +%%N); done) &
                  wait
                fi;; esac
                exec /usr/bin/wixl "$@"
                """;

        @Override
        public Map<String, String> getConfigOverrides() {
            Path wixl = DIRECTORY.resolve("wixl");
            try {
                Files.createDirectories(DIRECTORY);
                Files.writeString(wixl, SCRIPT.formatted(HANG));
                Files.setPosixFilePermissions(wixl, PosixFilePermissions.fromString("rwxr-xr-x"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return Map.of("repackage.work-dir", DIRECTORY.resolve("jobs").toString(), "repackage.wixl", wixl.toString(),
                    "repackage.msitools-home", "target/no-msitools", "repackage.max-concurrent-builds", "1");
        }
    }

    @Inject
    PackagingConfig settings;

    @Inject
    JsonMapper json;

    @BeforeEach
    void hang() throws IOException {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/wixl")), "wixl is not installed");
        Files.write(HANG, new byte[0]);
    }

    @AfterEach
    void doNotHang() throws IOException {
        Files.deleteIfExists(HANG);
    }

    @Test
    void runningJobCanBeCancelledAndRestarted() throws Exception {
        byte[] program = Files.readAllBytes(Path.of("src/test/resources/programs/x64.exe"));
        String id = submit("jobs", program);
        await(id, state -> state.getString("lines.text").contains("wixl hangs"));
        assertTrue(files(id).containsAll(List.of("main.wxs", "sources", "uploads")));

        send(id, "cancel", 204);

        JsonPath cancelled = await(id, state -> state.getBoolean("finished"));
        assertEquals("CANCELLED", cancelled.getString("status"));
        assertEquals(List.of("build.log"), cancelled.getList("artifacts.file"));
        assertEquals(List.of(), wixlProcesses());
        assertEquals(List.of("build.log", "uploads"), files(id));
        // The debug information was only removed from the copy in the package.
        assertArrayEquals(program, Files.readAllBytes(settings.workDir().resolve("job-" + id + "/uploads/0")));

        Files.delete(HANG);
        send(id, "restart", 204);

        JsonPath restarted = await(id, state -> state.getBoolean("finished"));
        assertEquals("SUCCEEDED", restarted.getString("status"), () -> restarted.getString("lines.text"));
        assertTrue(restarted.getString("lines.text").contains("Removed debug information from 1 programs"));
        assertEquals(List.of("build.log", "main.wxs", "setup.msi", "setup.msi.sha256.txt"), files(id));
        assertEquals(List.of("setup.msi", "setup.msi.sha256.txt", "build.log", "main.wxs"), restarted.getList("artifacts.file"));

        // Too late for both.
        send(id, "cancel", 204);
        send(id, "restart", 409);
        assertEquals("SUCCEEDED", state(id).getString("status"));
    }

    @Test
    void waitingJobCanBeCancelledAndRestarted() throws Exception {
        String first = submit("jobs", new byte[1]);
        await(first, state -> state.getString("lines.text").contains("wixl hangs"));
        String second = submit("bundles", new byte[1]);
        send(second, "restart", 409);

        send(second, "cancel", 204);

        assertEquals("CANCELLED", state(second).getString("status"));
        assertEquals(List.of("build.log", "uploads"), files(second));

        send(second, "restart", 204);
        assertEquals("QUEUED", state(second).getString("status"));
        assertEquals("RUNNING", state(first).getString("status"));
        send(first, "cancel", 204);

        assertEquals("SUCCEEDED", await(second, state -> state.getBoolean("finished")).getString("status"));
        assertEquals(List.of("build.log", "bundle.zip", "main.wxs"), files(second));
        assertEquals("CANCELLED", state(first).getString("status"));
    }

    @Test
    void maintenanceStopsAllJobsAndDeletesTheirFiles() throws Exception {
        maintain("delete-files"); // from other tests
        String cancelled = submit("jobs", new byte[10_000]);
        send(cancelled, "cancel", 204);
        await(cancelled, state -> state.getBoolean("finished"));
        String running = submit("jobs", new byte[1]);
        await(running, state -> state.getString("lines.text").contains("wixl hangs"));
        String waiting = submit("bundles", new byte[1]);

        JsonPath before = given().get("/api/maintenance").then().statusCode(200).extract().jsonPath();
        assertEquals(settings.workDir().toAbsolutePath().toString(), before.getString("directory"));
        assertEquals(List.of(1, 1), List.of(before.getInt("running"), before.getInt("waiting")));
        // Three blocks for the upload and one for the log.
        assertEquals(4 * 4096, before.getLong("deletable"));
        assertTrue(before.getLong("used") > before.getLong("deletable"));
        assertTrue(before.getLong("free") > 0);
        assertEquals(settings.minFreeSpace().asLongValue(), before.getLong("reserve"));

        // Active jobs keep their files.
        JsonPath afterwards = maintain("delete-files");
        assertEquals(0, afterwards.getLong("deletable"));
        assertEquals(List.of(1, 1), List.of(afterwards.getInt("running"), afterwards.getInt("waiting")));
        assertEquals(Set.of("job-" + running, "job-" + waiting), jobDirectories());
        assertTrue(files(running).containsAll(List.of("main.wxs", "sources", "uploads")));
        send(cancelled, "restart", 404);
        JsonPath history = state(cancelled);
        assertEquals(List.of("CANCELLED", true, true, List.of()), List.of(history.getString("status"),
                history.getBoolean("finished"), history.getBoolean("filesDeleted"), history.getList("artifacts")));
        assertEquals("Cancelled. The uploaded files are kept, so the job can be restarted",
                history.getList("lines.text").getLast());
        assertFalse(state(running).getBoolean("filesDeleted"));

        assertEquals(0, maintain("stop-jobs").getInt("waiting"));
        await(running, state -> state.getBoolean("finished"));
        for (String id : List.of(running, waiting)) {
            assertEquals("CANCELLED", state(id).getString("status"));
            assertEquals(List.of("build.log", "uploads"), files(id));
        }
        assertFalse(state(waiting).getString("lines.text").contains("Packaging"), "it must not start in between");

        JsonPath empty = maintain("delete-files");
        assertEquals(List.of(0, 0, 0), List.of(empty.getInt("deletable"), empty.getInt("running"),
                empty.getInt("waiting")));
        assertEquals(Set.of(), jobDirectories());
        // Only the logs are left.
        try (var logs = Files.list(settings.workDir().resolve("history"))) {
            assertEquals(logs.count() * 4096, empty.getLong("used"));
        }

        Files.delete(HANG);
        String next = submit("jobs", new byte[1]);
        assertEquals("SUCCEEDED", await(next, state -> state.getBoolean("finished")).getString("status"));
    }

    @Test
    void usersOnlySeeTheirOwnJobs() throws Exception {
        String running = submit("jobs", new byte[1]);
        await(running, state -> state.getString("lines.text").contains("wixl hangs"));
        String waiting = submit("bundles", new byte[1]);
        String other = TestLogin.as(TestLogin.ADMINISTRATOR)
                .multiPart("config", "config.json", configWithFile(json, 1), "application/json")
                .multiPart("app", "app.exe", new byte[1]).post("/api/jobs").then().statusCode(200).extract().path("id");

        // TestLogin uses a new session for each request of another user, as another computer does.
        assertEquals(List.of(waiting + " BUNDLE My App 1.2.3 QUEUED", running + " INSTALLER My App 1.2.3 RUNNING"),
                jobs(TestLogin.USER).subList(0, 2));
        assertEquals(other + " INSTALLER My App 1.2.3 QUEUED", jobs(TestLogin.ADMINISTRATOR).getFirst());
        assertFalse(jobs(TestLogin.USER).toString().contains(other));
        assertFalse(jobs(TestLogin.ADMINISTRATOR).toString().contains(running));

        maintain("stop-jobs");
        await(running, state -> state.getBoolean("finished"));
        send(running, "restart", 204);
        assertEquals(running + " INSTALLER My App 1.2.3 RUNNING", awaitRunning(running), "not the status in the history");
        maintain("stop-jobs");
        await(running, state -> state.getBoolean("finished"));
        maintain("delete-files");

        assertEquals(List.of(waiting + " BUNDLE My App 1.2.3 CANCELLED", running + " INSTALLER My App 1.2.3 CANCELLED"),
                jobs(TestLogin.USER).subList(0, 2));
        assertEquals(other + " INSTALLER My App 1.2.3 CANCELLED", jobs(TestLogin.ADMINISTRATOR).getFirst());
    }

    @Test
    void usersCanEmptyTheirHistory() throws Exception {
        String cancelled = submit("jobs", new byte[1]);
        String other = TestLogin.as(TestLogin.ADMINISTRATOR)
                .multiPart("config", "config.json", configWithFile(json, 1), "application/json")
                .multiPart("app", "app.exe", new byte[1]).post("/api/jobs").then().statusCode(200).extract().path("id");
        maintain("stop-jobs");
        await(cancelled, state -> state.getBoolean("finished"));
        await(other, state -> state.getBoolean("finished"));
        String running = submit("jobs", new byte[1]);
        await(running, state -> state.getString("lines.text").contains("wixl hangs"));
        String waiting = submit("bundles", new byte[1]);

        given().post("/api/maintenance/empty-history").then().statusCode(200);

        assertEquals(List.of(waiting + " BUNDLE My App 1.2.3 QUEUED", running + " INSTALLER My App 1.2.3 RUNNING"),
                jobs(TestLogin.USER));
        given().get("/api/jobs/" + cancelled).then().statusCode(404);
        send(cancelled, "restart", 404);
        assertFalse(jobDirectories().contains("job-" + cancelled));
        assertEquals(other + " INSTALLER My App 1.2.3 CANCELLED", jobs(TestLogin.ADMINISTRATOR).getFirst());
        assertEquals(List.of("build.log", "uploads"), files(other));

        // Jobs that were not deleted end as usual, and are in the history then.
        send(running, "cancel", 204);
        await(waiting, state -> state.getBoolean("finished"));
        assertEquals(List.of(waiting + " BUNDLE My App 1.2.3 SUCCEEDED", running + " INSTALLER My App 1.2.3 CANCELLED"),
                jobs(TestLogin.USER));
        given().post("/api/maintenance/empty-history").then().statusCode(200);
        assertEquals(List.of(), jobs(TestLogin.USER));
        assertFalse(jobs(TestLogin.ADMINISTRATOR).isEmpty());
    }

    private static String awaitRunning(String id) throws InterruptedException {
        await(id, state -> state.getString("lines.text").contains("wixl hangs"));
        return jobs(TestLogin.USER).get(1);
    }

    private static List<String> jobs(String user) {
        List<Map<String, String>> jobs = TestLogin.as(user).get("/api/jobs").then().statusCode(200).extract().jsonPath()
                .getList("$");
        assertEquals(jobs.stream().map(job -> Instant.parse(job.get("created"))).sorted(Comparator.reverseOrder()).toList(),
                jobs.stream().map(job -> Instant.parse(job.get("created"))).toList());
        return jobs.stream().map(job -> String.join(" ", job.get("id"), job.get("goal"), job.get("name"), job.get("status")))
                .toList();
    }

    private static JsonPath maintain(String action) {
        return TestLogin.as(TestLogin.ADMINISTRATOR).post("/api/maintenance/" + action).then().statusCode(200).extract().jsonPath();
    }

    private Set<String> jobDirectories() throws IOException {
        try (var files = Files.list(settings.workDir())) {
            return files.map(file -> file.getFileName().toString()).filter(name -> name.startsWith("job-"))
                    .collect(Collectors.toSet());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "cancel", "restart" })
    void unknownJobs(String action) {
        send("x", action, 404);
    }

    private String submit(String path, byte[] file) {
        return submit(json, path, file);
    }

    static String submit(JsonMapper json, String path, byte[] file) {
        return given().multiPart("config", "config.json", configWithFile(json, file.length), "application/json")
                .multiPart("app", "app.exe", file).post("/api/" + path).then().statusCode(200).extract().path("id");
    }

    /** With one file in the field "app". */
    static byte[] configWithFile(JsonMapper json, int size) {
        return json.writeValueAsBytes(TestConfigs.with(config(Scope.PER_USER, List.of(), List.of(),
                List.of(new ExtraItem("bin/app.exe", false, size, new Upload("app", "app.exe"), "")), null, null),
                new Packaging(null, null, false, true)));
    }

    static void send(String id, String action, int status) {
        given().post("/api/jobs/" + id + "/" + action).then().statusCode(status);
    }

    static JsonPath state(String id) {
        return given().get("/api/jobs/" + id).then().statusCode(200).extract().jsonPath();
    }

    static JsonPath await(String id, Predicate<JsonPath> condition) throws InterruptedException {
        for (int i = 0; i < 400; i++) {
            JsonPath state = state(id);
            if (condition.test(state)) {
                return state;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Too slow: " + state(id).prettify());
    }

    /** Not only the children of this process, because the system gives them another parent when wixl ends. */
    private static List<String> wixlProcesses() {
        return ProcessHandle.allProcesses().map(process -> process.info().commandLine().orElse(""))
                .filter(command -> command.contains(DIRECTORY.resolve("wixl").toString())).toList();
    }

    private List<String> files(String id) throws IOException {
        try (var files = Files.list(settings.workDir().resolve("job-" + id))) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
