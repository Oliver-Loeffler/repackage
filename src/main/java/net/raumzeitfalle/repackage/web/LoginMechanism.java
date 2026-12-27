package net.raumzeitfalle.repackage.web;

import java.util.Set;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;

import io.netty.handler.codec.http.HttpResponseStatus;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.FormAuthenticationMechanism;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.quarkus.vertx.http.runtime.security.HttpCredentialTransport;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.RoutingContext;

/**
 * The login with a form. Only the answer to requests without a session is different:
 * <ul>
 * <li>Scripts get the status 401, because a redirect to the login page would look like a successful answer to them.
 * <li>Quarkus would store the requested address in a cookie, but there is only one page to return to. Moreover, it never
 * answers if the address contains a semicolon.
 * </ul>
 */
@Alternative
@Priority(1)
@ApplicationScoped
class LoginMechanism implements HttpAuthenticationMechanism {

    private static final String API = "/api/";
    private static final String LOGIN_PAGE = "/login";
    /** Where the form is sent to, the default of Quarkus. */
    private static final String LOGIN_ACTION = "/j_security_check";

    private final FormAuthenticationMechanism form;

    LoginMechanism(FormAuthenticationMechanism form) {
        this.form = form;
    }

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext context, IdentityProviderManager identityProviders) {
        return form.authenticate(context, identityProviders);
    }

    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext context) {
        String path = context.normalizedPath();
        if (path.equals(LOGIN_ACTION) && context.request().method() == HttpMethod.POST) {
            return form.getChallenge(context); // the password was wrong
        }
        return Uni.createFrom().item(path.startsWith(API)
                ? new ChallengeData(HttpResponseStatus.UNAUTHORIZED.code())
                : new ChallengeData(HttpResponseStatus.FOUND.code(), HttpHeaders.LOCATION, LOGIN_PAGE));
    }

    @Override
    public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
        return form.getCredentialTypes();
    }

    @Override
    public Uni<HttpCredentialTransport> getCredentialTransport(RoutingContext context) {
        return form.getCredentialTransport(context);
    }
}
