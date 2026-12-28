package net.raumzeitfalle.repackage;

import static io.restassured.RestAssured.given;
import static net.raumzeitfalle.repackage.CancelTest.await;
import static net.raumzeitfalle.repackage.CancelTest.send;
import static net.raumzeitfalle.repackage.CancelTest.state;
import static net.raumzeitfalle.repackage.CancelTest.submit;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import net.raumzeitfalle.repackage.build.PackagingConfig;

import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.path.json.JsonPath;
import tools.jackson.databind.json.JsonMapper;

/**
 * Has a profile and only one test, because the mode cannot be ended without a new start of the application. The requests
 * without another user are those of a plain user.
 */
@QuarkusTest
@ExtendWith(TestLogin.class)
@TestProfile(MaintenanceModeTest.OwnApplication.class)
class MaintenanceModeTest {

    public static class OwnApplication extends CancelTest.HangingWixl {
    }

    private static final String HIDDEN_NOTE = "id=\"maintenance-mode\" class=\"alert alert-warning frame\" role=\"alert\" hidden";

    @Inject
    PackagingConfig settings;

    @Inject
    JsonMapper json;

    @TestHTTPResource("/api/jobs")
    URL jobs;

    @AfterEach
    void doNotHang() throws IOException {
        Files.deleteIfExists(CancelTest.HANG);
    }

    @Test
    void rejectsNewJobsButContinuesOthers() throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/wixl")), "wixl is not installed");
        Files.write(CancelTest.HANG, new byte[0]);
        String cancelled = submit(json, "jobs", new byte[1]);
        send(cancelled, "cancel", 204);
        await(cancelled, state -> state.getBoolean("finished"));
        String running = submit(json, "jobs", new byte[1]);
        await(running, state -> state.getString("lines.text").contains("wixl hangs"));
        String waiting = submit(json, "bundles", new byte[1]);
        Set<String> directories = Set.of("job-" + cancelled, "job-" + running, "job-" + waiting);
        assertFalse(given().get("/api/maintenance").then().extract().jsonPath().getBoolean("maintenanceMode"));
        given().get("/").then().body(containsString(HIDDEN_NOTE));

        byte[] file = new byte[200_000];
        byte[] upload = multipart(CancelTest.configWithFile(json, file.length), file);
        HttpURLConnection connection = (HttpURLConnection) jobs.openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(upload.length);
        connection.setRequestProperty("Cookie", TestLogin.COOKIE + "=" + TestLogin.login());
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=limit");
        try (var body = connection.getOutputStream()) {
            body.write(upload, 0, upload.length / 2);
            body.flush();
            for (int i = 0; i < 200 && list("incoming").isEmpty(); i++) {
                Thread.sleep(25);
            }
            assertFalse(list("incoming").isEmpty(), "the server has to receive the upload already");

            for (String path : List.of("/api/maintenance/start-mode", "//api/maintenance/start-mode/",
                    "/api/maintenance/start-mode;a=1")) {
                given().urlEncodingEnabled(false).post(path).then().statusCode(403);
            }
            assertFalse(given().get("/api/maintenance").then().extract().jsonPath().getBoolean("maintenanceMode"));

            // The second request does not change anything, in particular it does not end the mode.
            for (int i = 0; i < 2; i++) {
                JsonPath state = TestLogin.as(TestLogin.ADMINISTRATOR).post("/api/maintenance/start-mode")
                        .then().statusCode(200).extract().jsonPath();
                assertTrue(state.getBoolean("maintenanceMode"));
                assertEquals(List.of(1, 1), List.of(state.getInt("running"), state.getInt("waiting")));
            }
            body.write(upload, upload.length / 2, upload.length - upload.length / 2);
        }
        assertEquals(503, connection.getResponseCode());

        for (String path : List.of("jobs", "bundles")) {
            given().multiPart("config", "config.json", new byte[] { '{', '}' }, "application/json").post("/api/" + path)
                    .then().statusCode(503).body(containsString("maintenance mode"));
        }
        given().contentType("application/json").body("{}").post("/api/validate?goal=BUNDLE").then().statusCode(200)
                .body("problems.field", hasItem("server"));
        send(cancelled, "restart", 503);
        assertEquals("CANCELLED", state(cancelled).getString("status"));
        assertEquals(directories, list("").stream().filter(name -> name.startsWith("job-")).collect(Collectors.toSet()));
        given().get("/").then().body(not(containsString(HIDDEN_NOTE)));

        Files.delete(CancelTest.HANG);
        send(running, "cancel", 204);
        assertEquals("CANCELLED", await(running, state -> state.getBoolean("finished")).getString("status"));
        assertEquals("SUCCEEDED", await(waiting, state -> state.getBoolean("finished")).getString("status"));
        given().get("/api/jobs/" + waiting + "/files/bundle.zip").then().statusCode(200);

        TestLogin.as(TestLogin.ADMINISTRATOR).post("/api/maintenance/delete-files").then().statusCode(200);
        TestLogin.as(TestLogin.ADMINISTRATOR).post("/api/maintenance/stop-jobs").then().statusCode(200);
        assertTrue(given().get("/api/maintenance").then().extract().jsonPath().getBoolean("maintenanceMode"));
    }

    private static byte[] multipart(byte[] config, byte[] file) throws IOException {
        var result = new ByteArrayOutputStream();
        String header = "--limit\r\nContent-Disposition: form-data; name=\"%s\"; filename=\"%s\"\r\nContent-Type: %s\r\n\r\n";
        result.write(header.formatted("config", "config.json", "application/json").getBytes(StandardCharsets.US_ASCII));
        result.write(config);
        result.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        result.write(header.formatted("app", "app.exe", "application/octet-stream").getBytes(StandardCharsets.US_ASCII));
        result.write(file);
        result.write("\r\n--limit--\r\n".getBytes(StandardCharsets.US_ASCII));
        return result.toByteArray();
    }

    private List<String> list(String directory) throws IOException {
        try (var files = Files.list(settings.workDir().resolve(directory))) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }
}
