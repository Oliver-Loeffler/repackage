package org.repackage.web;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import org.repackage.build.MsiTools;
import org.repackage.config.FormattedText;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;

/** The single page of the front end. */
@jakarta.ws.rs.Path("/")
public class PageResource {

    @CheckedTemplate(basePath = "")
    static class Templates {

        /**
         * @param missingTools the tools that are needed for packaging but not installed
         * @param wixl null if it is not installed
         */
        static native TemplateInstance index(String upgradeCode, List<String> references, List<String> missingTools,
                MsiTools.Wixl wixl);
    }

    private final MsiTools tools;

    PageResource(MsiTools tools) {
        this.tools = tools;
    }

    @GET
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance index() {
        return Templates.index(UUID.randomUUID().toString().toUpperCase(Locale.ROOT), FormattedText.REFERENCES,
                tools.missing(), tools.inspectWixl().orElse(null));
    }
}
