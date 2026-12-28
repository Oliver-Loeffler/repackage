package net.raumzeitfalle.repackage.web;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import net.raumzeitfalle.repackage.build.MsiTools;
import net.raumzeitfalle.repackage.build.PackagingService;
import net.raumzeitfalle.repackage.config.FormattedText;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.vertx.http.runtime.security.FormAuthenticationMechanism;

/** The page of the front end, and the one for the login. */
@jakarta.ws.rs.Path("/")
public class PageResource {

    @CheckedTemplate(basePath = "")
    static class Templates {

        /**
         * @param missingTools the tools that are needed for packaging but not installed
         * @param wixl null if it is not installed
         */
        static native TemplateInstance index(String user, String upgradeCode, List<String> references,
                List<String> missingTools, MsiTools.Wixl wixl, boolean maintenanceMode,
                boolean administrator);

        static native TemplateInstance login(boolean failed);
    }

    private final MsiTools tools;
    private final PackagingService packaging;
    private final SecurityIdentity identity;

    PageResource(MsiTools tools, PackagingService packaging, SecurityIdentity identity) {
        this.tools = tools;
        this.packaging = packaging;
        this.identity = identity;
    }

    @GET
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance index() {
        return Templates.index(identity.getPrincipal().getName(),
                UUID.randomUUID().toString().toUpperCase(Locale.ROOT), FormattedText.REFERENCES, tools.missing(),
                tools.inspectWixl().orElse(null), packaging.maintenanceMode(),
                identity.hasRole(Roles.ADMINISTRATOR));
    }

    /** Quarkus processes the form of this page. */
    @GET
    @jakarta.ws.rs.Path("/login")
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance login(@QueryParam("failed") boolean failed) {
        return Templates.login(failed);
    }

    @POST
    @jakarta.ws.rs.Path("/logout")
    public Response logout() {
        FormAuthenticationMechanism.logout(identity);
        return Response.seeOther(URI.create("/login")).build();
    }
}
