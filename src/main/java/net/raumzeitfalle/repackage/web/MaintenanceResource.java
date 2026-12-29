package net.raumzeitfalle.repackage.web;

import java.io.IOException;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import net.raumzeitfalle.repackage.build.PackagingService;
import net.raumzeitfalle.repackage.build.PackagingService.Overview;

import io.quarkus.security.identity.SecurityIdentity;

/**
 * For the tab "Maintenance". Every request returns the state after it. Only administrators may change anything that affects
 * other users.
 */
@Path("/api/maintenance")
@Produces(MediaType.APPLICATION_JSON)
public class MaintenanceResource {

    private final PackagingService packaging;
    private final SecurityIdentity identity;

    MaintenanceResource(PackagingService packaging, SecurityIdentity identity) {
        this.packaging = packaging;
        this.identity = identity;
    }

    @GET
    public Overview overview() throws IOException {
        return packaging.overview();
    }

    @RolesAllowed(Roles.ADMINISTRATOR)
    @POST
    @Path("/delete-files")
    public Overview deleteFiles() throws IOException {
        packaging.deleteEndedJobs();
        return packaging.overview();
    }

    /** Every user may do that, because it only deletes the own jobs. */
    @POST
    @Path("/empty-history")
    public Overview emptyHistory() throws IOException {
        // The same jobs as in the list that this user sees.
        packaging.deleteHistory(identity.getPrincipal().getName(), identity.hasRole(Roles.ADMINISTRATOR));
        return packaging.overview();
    }

    /** The jobs may need a moment to stop. */
    @RolesAllowed(Roles.ADMINISTRATOR)
    @POST
    @Path("/stop-jobs")
    public Overview stopJobs() throws IOException {
        packaging.cancelAll();
        return packaging.overview();
    }

    /** There is no request to end this mode, that needs a restart of the application. */
    @RolesAllowed(Roles.ADMINISTRATOR)
    @POST
    @Path("/start-mode")
    public Overview startMode() throws IOException {
        packaging.startMaintenanceMode(identity.getPrincipal().getName());
        return packaging.overview();
    }
}
