package net.raumzeitfalle.repackage;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;

/** The reserve is larger than any disk, so there is never enough space. */
@QuarkusTest
@ExtendWith(TestLogin.class)
@TestProfile(LowDiskSpaceTest.HugeReserve.class)
class LowDiskSpaceTest {

    private static final Path DIRECTORY = Path.of("target/test-low-space");

    public static class HugeReserve implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("repackage.work-dir", DIRECTORY.toString(), "repackage.min-free-space", "1000000T");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "jobs", "bundles" })
    void rejectsUploads(String path) throws Exception {
        given().multiPart("config", "config.json", new byte[] { '{', '}' }, "application/json").post("/api/" + path)
                .then().statusCode(507).body(containsString("not enough disk space"));

        try (var files = Files.list(DIRECTORY)) {
            assertEquals(List.of(), files.map(file -> file.getFileName().toString())
                    .filter(name -> name.startsWith("job-")).toList());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "INSTALLER", "BUNDLE" })
    void reportsProblemBeforeTheUpload(String goal) {
        given().contentType("application/json").body("{}").post("/api/validate?uploadSize=5&goal=" + goal).then()
                .statusCode(200).body("problems.field", hasItem("server"));
    }
}
