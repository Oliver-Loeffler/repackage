package net.raumzeitfalle.repackage.web;

import java.util.Optional;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

import net.raumzeitfalle.repackage.build.MaintenanceModeException;
import net.raumzeitfalle.repackage.build.PackagingService;
import net.raumzeitfalle.repackage.build.WorkDirectory;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.quarkus.vertx.http.runtime.security.SecurityHandlerPriorities;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.RoutingContext;

/** Rejects uploads before anything of them is stored: in the maintenance mode, or if they do not fit on the disk. */
@ApplicationScoped
class UploadFilter {

    private static final Set<String> UPLOAD_PATHS = Set.of("/api/jobs", "/api/bundles");
    private static final int SERVICE_UNAVAILABLE = 503;
    private static final int INSUFFICIENT_STORAGE = 507;

    private final WorkDirectory workDirectory;
    private final PackagingService packaging;

    UploadFilter(WorkDirectory workDirectory, PackagingService packaging) {
        this.workDirectory = workDirectory;
        this.packaging = packaging;
    }

    /** Quarkus asks for the filters before it opens the port. This one is only for requests of users who are logged in. */
    void register(@Observes Filters filters) {
        workDirectory.prepare();
        filters.register(this::check, SecurityHandlerPriorities.AUTHORIZATION - 10);
    }

    private void check(RoutingContext context) {
        if (context.request().method() == HttpMethod.POST && UPLOAD_PATHS.contains(context.normalizedPath())) {
            if (packaging.maintenanceMode()) {
                reject(context, SERVICE_UNAVAILABLE, MaintenanceModeException.MESSAGE);
                return;
            }
            Optional<String> problem = workDirectory.spaceProblem(contentLength(context));
            if (problem.isPresent()) {
                reject(context, INSUFFICIENT_STORAGE, problem.get());
                return;
            }
        }
        context.next();
    }

    /** The connection cannot be used again, because the rest of the request is not read. */
    private static void reject(RoutingContext context, int status, String message) {
        context.response().setStatusCode(status).putHeader(HttpHeaders.CONNECTION, "close")
                .putHeader(HttpHeaders.CONTENT_TYPE, "text/plain").end(message);
    }

    private static long contentLength(RoutingContext context) {
        try {
            return Long.parseLong(context.request().getHeader(HttpHeaders.CONTENT_LENGTH));
        } catch (NumberFormatException e) {
            return 0; // not known in advance
        }
    }
}
