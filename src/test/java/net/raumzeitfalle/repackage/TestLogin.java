package net.raumzeitfalle.repackage;

import static io.restassured.RestAssured.given;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import io.restassured.RestAssured;
import io.restassured.builder.RequestSpecBuilder;
import io.restassured.specification.RequestSpecification;

/** Sends all requests of a test as a user who is logged in. It has to be registered after {@code QuarkusTest}. */
class TestLogin implements BeforeEachCallback, AfterEachCallback {

    static final String COOKIE = "quarkus-credential";
    /** The users are in application.properties, but only exist for the tests. This one has the role "users". */
    static final String USER = "tester";
    static final String ADMINISTRATOR = "test-admin";
    /** Has neither of the two roles. */
    static final String GUEST = "guest";
    static final String PASSWORD = "test";

    /** @return the cookie of the new session */
    static String login() {
        return login(USER);
    }

    /** Starts a request of another user, also in a test with this extension. */
    static RequestSpecification as(String user) {
        RequestSpecification before = RestAssured.requestSpecification;
        RestAssured.requestSpecification = null;
        try {
            return given().redirects().follow(false).cookie(COOKIE, login(user));
        } finally {
            RestAssured.requestSpecification = before;
        }
    }

    private static String login(String user) {
        return given().redirects().follow(false).formParam("j_username", user).formParam("j_password", PASSWORD)
                .post("/j_security_check").then().statusCode(302).extract().cookie(COOKIE);
    }

    @Override
    public void beforeEach(ExtensionContext context) {
        RestAssured.requestSpecification = null;
        RestAssured.requestSpecification = new RequestSpecBuilder().addCookie(COOKIE, login()).build();
    }

    @Override
    public void afterEach(ExtensionContext context) {
        RestAssured.requestSpecification = null;
    }
}
