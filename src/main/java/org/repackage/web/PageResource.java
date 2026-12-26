package org.repackage.web;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import org.repackage.build.PackagingConfig;
import org.repackage.config.FormattedText;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;

/** The single page of the front end. */
@jakarta.ws.rs.Path("/")
public class PageResource {

    @CheckedTemplate(basePath = "")
    static class Templates {

        /** @param missingTools the tools that are needed for packaging but not installed */
        static native TemplateInstance index(String upgradeCode, List<String> references, List<String> missingTools);
    }

    private final PackagingConfig settings;

    PageResource(PackagingConfig settings) {
        this.settings = settings;
    }

    @GET
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance index() {
        List<String> missing = Stream.of(settings.wixl(), settings.msiinfo(), settings.msibuild())
                .filter(tool -> !isInstalled(tool)).toList();
        return Templates.index(UUID.randomUUID().toString().toUpperCase(Locale.ROOT), FormattedText.REFERENCES,
                missing);
    }

    private static boolean isInstalled(String tool) {
        String searchPath = System.getenv().getOrDefault("PATH", "");
        return Stream.of(searchPath.split(java.io.File.pathSeparator))
                .anyMatch(directory -> Files.isExecutable(Path.of(directory).resolve(tool)));
    }
}
