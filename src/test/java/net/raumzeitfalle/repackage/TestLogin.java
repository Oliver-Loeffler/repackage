package net.raumzeitfalle.repackage;

import static io.restassured.RestAssured.given;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import io.restassured.RestAssured;
import io.restassured.builder.RequestSpecBuilder;

/** Sends all requests of a test as a user who is logged in. It has to be registered after {@code QuarkusTest}. */
class TestLogin implements BeforeEachCallback, AfterEachCallback {

    static final String COOKIE = "quarkus-credential";
    /** The user is in application.properties, but only exists for the tests. */
    static final String USER = "tester";
    static final String PASSWORD = "test";

    /** @return the cookie of the new session */
    static String login() {
        return given().redirects().follow(false).formParam("j_username", USER).formParam("j_password", PASSWORD)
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
