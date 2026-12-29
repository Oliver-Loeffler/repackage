package net.raumzeitfalle.repackage;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import net.raumzeitfalle.repackage.build.PackagingConfig;

import io.quarkus.security.credential.PasswordCredential;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.UsernamePasswordAuthenticationRequest;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;

@QuarkusTest
@TestProfile(LoginTest.OwnDirectory.class)
class LoginTest {

    public static class OwnDirectory implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("repackage.work-dir", "target/test-login");
        }
    }

    @Inject
    PackagingConfig settings;

    @Inject
    IdentityProviderManager identities;

    private static ValidatableResponse login(String user, String password) {
        return given().redirects().follow(false).formParam("j_username", user).formParam("j_password", password)
                .post("/j_security_check").then();
    }

    @ParameterizedTest
    @ValueSource(strings = { "/", "/index.html", "/js/app.js", "/js/build.js", "/unknown", "/login/x", "//", "/q/health",
            "/login;/../js/app.js", "/api;a=1/jobs/x" })
    void pagesNeedLogin(String path) {
        given().redirects().follow(false).urlEncodingEnabled(false).get(path).then().statusCode(302)
                .header("Location", endsWith("/login"));
    }

    /** A redirect would look like a successful answer to the scripts of the page. */
    @ParameterizedTest
    @CsvSource({ "GET,/api/jobs", "GET,/api/jobs/x", "GET,/api/jobs/x/files/setup.msi", "POST,/api/validate", "POST,/api/configuration",
            "POST,//api/configuration", "POST,/api/jobs/x/cancel", "POST,/api/jobs/x/restart", "GET,/api/maintenance",
            "POST,/api/maintenance/delete-files", "POST,/api/maintenance/stop-jobs",
            "POST,/api/maintenance/empty-history", "POST,/api/maintenance/start-mode", "GET,/api/unknown" })
    void requestsOfScriptsNeedLogin(String method, String path) {
        given().redirects().follow(false).urlEncodingEnabled(false).contentType(ContentType.JSON).request(method, path)
                .then().statusCode(401).header("Location", (String) null);
    }

    @ParameterizedTest
    @ValueSource(strings = { "/api/jobs", "/api/bundles" })
    void uploadsWithoutLoginAreNotStored(String path) throws Exception {
        given().multiPart("config", "config.json", new byte[] { '{', '}' }).multiPart("zip", "a.zip", new byte[100_000])
                .post(path).then().statusCode(401);

        try (var files = Files.walk(settings.workDir())) {
            assertEquals(Set.of("lock"), files.filter(Files::isRegularFile).map(file -> file.getFileName().toString())
                    .collect(Collectors.toSet()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "/login", "/favicon.svg", "/css/app.css", "/js/theme.js" })
    void loginPageIsPublic(String path) {
        given().redirects().follow(false).get(path).then().statusCode(200);
    }

    /** The address of Bootstrap contains its version, which is also in pom.xml and application.properties. */
    @Test
    void everythingOnTheLoginPageIsPublic() {
        String page = given().get("/login").then().extract().asString();
        List<String> paths = Pattern.compile("(?:href|src)=\"(/[^\"]+)\"").matcher(page).results()
                .map(match -> match.group(1)).distinct().toList();

        assertEquals(4, paths.size(), paths::toString);
        paths.forEach(path -> given().redirects().follow(false).get(path).then().statusCode(200));
    }

    @Test
    void bothPagesUseTheSameVersionOfBootstrap() {
        Pattern link = Pattern.compile("/webjars/bootstrap/[^\"]+");
        List<String> links = Stream.of("/login", "/").map(path -> given().cookie(TestLogin.COOKIE, TestLogin.login())
                .get(path).then().extract().asString()).map(page -> link.matcher(page).results().findFirst()
                .orElseThrow().group()).distinct().toList();

        assertEquals(1, links.size(), links::toString);
    }

    @Test
    void loginPageHasForm() {
        given().get("/login").then().contentType(ContentType.HTML)
                .body(containsString("/favicon.svg"), containsString("name=\"j_username\""),
                        containsString("name=\"j_password\""), not(containsString("is wrong")));
    }

    @ParameterizedTest
    @CsvSource({ "tester,wrong", "tester,''", "'',''", "nobody,test", "Tester,test" })
    void rejectsWrongPassword(String user, String password) {
        var response = login(user, password).statusCode(302).extract();
        String location = response.header("Location");

        assertNull(response.cookie(TestLogin.COOKIE));
        assertTrue(location.endsWith("/login?failed=true"), location);
        given().get(location).then().statusCode(200).body(containsString("The user or the password is wrong."));
    }

    @Test
    void loginOpensThePage() {
        var response = login(TestLogin.USER, TestLogin.PASSWORD).statusCode(302).header("Location", endsWith("/"));
        String cookie = response.extract().header("Set-Cookie");

        assertTrue(cookie.contains("HTTPOnly") && cookie.contains("SameSite=Strict"), cookie);
        given().cookie(TestLogin.COOKIE, TestLogin.login()).get("/").then().statusCode(200)
                .body(containsString("Installer UUID"), containsString("Logged in as tester"));
    }

    @Test
    void ignoresForgedSession() {
        given().redirects().follow(false).cookie(TestLogin.COOKIE, "forged").get("/api/jobs/x").then().statusCode(401);
    }

    @Test
    void logoutEndsSession() {
        var response = given().redirects().follow(false).cookie(TestLogin.COOKIE, TestLogin.login()).post("/logout")
                .then().statusCode(303).header("Location", endsWith("/login")).extract();

        assertTrue(response.headers().getValues("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith(TestLogin.COOKIE + "=;")), () -> response.headers().toString());
        assertNull(given().redirects().follow(false).post("/logout").then().statusCode(302).extract()
                .cookie(TestLogin.COOKIE));
    }

    @Test
    void groupsAreRoles() {
        SecurityIdentity identity = identities.authenticateBlocking(new UsernamePasswordAuthenticationRequest(
                TestLogin.USER, new PasswordCredential(TestLogin.PASSWORD.toCharArray())));

        assertEquals(Set.of("users"), identity.getRoles());
    }

    @ParameterizedTest
    @CsvSource({ "GET,/", "GET,/js/app.js", "GET,/api/maintenance", "GET,//api/maintenance", "POST,/api/validate",
            "POST,/api/jobs", "POST,/api/bundles", "POST,/api/maintenance/start-mode" })
    void usersWithoutRoleHaveNoAccess(String method, String path) {
        TestLogin.as(TestLogin.GUEST).urlEncodingEnabled(false).contentType(ContentType.JSON).request(method, path)
                .then().statusCode(403);
    }

    @ParameterizedTest
    @ValueSource(strings = { "delete-files", "stop-jobs", "start-mode" })
    void onlyAdministratorsHaveTheActionsForMaintenance(String action) {
        Pattern button = Pattern.compile("<button[^>]* id=\"" + action + "\"[^>]*>");
        Map<String, Boolean> hidden = Stream.of(TestLogin.USER, TestLogin.ADMINISTRATOR).collect(Collectors.toMap(
                user -> user, user -> button.matcher(TestLogin.as(user).get("/").then().statusCode(200).extract()
                        .asString()).results().findFirst().orElseThrow().group().contains(" hidden")));

        assertEquals(Map.of(TestLogin.USER, true, TestLogin.ADMINISTRATOR, false), hidden);
        for (String path : List.of("/api/maintenance/" + action, "//api/maintenance/" + action + "/",
                "/api/maintenance/" + action + ";a=1")) {
            TestLogin.as(TestLogin.USER).urlEncodingEnabled(false).post(path).then().statusCode(403);
        }
        TestLogin.as(TestLogin.USER).get("/api/maintenance").then().statusCode(200)
                .body("maintenanceMode", equalTo(false));
    }
}
