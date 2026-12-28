package net.raumzeitfalle.repackage;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import net.raumzeitfalle.repackage.build.PackagingConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.*;
import net.raumzeitfalle.repackage.config.Payload;
import net.raumzeitfalle.repackage.wix.FileLayout;
import net.raumzeitfalle.repackage.wix.WixGenerator;

import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import tools.jackson.databind.json.JsonMapper;

/** Starts the application in a directory with leftovers, on a disk that has enough space. See also LowDiskSpaceTest. */
@QuarkusTest
@ExtendWith(TestLogin.class)
@TestProfile(DiskSpaceTest.Leftovers.class)
class DiskSpaceTest {

    public static class Leftovers implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            Path directory = Path.of("target/test-leftovers");
            try {
                Files.createDirectories(directory.resolve("job-crashed/uploads"));
                Files.writeString(directory.resolve("job-crashed/uploads/0"), "x");
                Files.createDirectories(directory.resolve("incoming"));
                Files.writeString(directory.resolve("incoming/partial"), "x");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return Map.of("repackage.work-dir", directory.toString());
        }
    }

    @Inject
    PackagingConfig settings;

    @Inject
    JsonMapper json;

    @Test
    void startDeletesLeftovers() {
        assertTrue(Files.exists(settings.workDir().resolve("lock")));
        assertTrue(Files.notExists(settings.workDir().resolve("job-crashed")));
        assertTrue(Files.notExists(settings.workDir().resolve("incoming/partial")));
    }

    @Test
    void severeErrorDoesNotLeaveFiles() throws Exception {
        QuarkusMock.installMockForType(new WixGenerator(null) {
            @Override
            public String generate(InstallerConfig config, Payload payload, FileLayout layout,
                    Map<String, String> fontNames) {
                throw new OutOfMemoryError("simulated");
            }
        }, WixGenerator.class);
        InstallerConfig config = TestConfigs.config(Scope.PER_USER, List.of(), List.of(),
                List.of(new ExtraItem("a.txt", false, 1, new Upload("a", "a.txt"), "")), null, null);

        String id = given().multiPart("config", "config.json", json.writeValueAsBytes(config), "application/json")
                .multiPart("a", "a.txt", new byte[] { 1 }).post("/api/jobs").then().statusCode(200).extract().path("id");
        for (int i = 0; i < 100 && !given().get("/api/jobs/" + id).<Boolean> path("finished"); i++) {
            Thread.sleep(50);
        }

        given().get("/api/jobs/" + id).then().body("status", org.hamcrest.Matchers.is("FAILED"))
                .body("lines.text", hasItem(containsString("simulated")));
        try (var files = Files.list(settings.workDir().resolve("job-" + id))) {
            assertEquals(List.of("build.log"), files.map(file -> file.getFileName().toString()).toList());
        }
        try (var files = Files.list(settings.workDir().resolve("incoming"))) {
            assertEquals(0, files.count());
        }
    }
}
