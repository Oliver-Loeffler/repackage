package org.repackage.build;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;

import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.Dialogs;
import org.repackage.config.InstallerConfig.Upload;
import org.repackage.wix.FileLayout;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;

/** Packs the sources of an installer and the instructions to build it into a ZIP file. */
@ApplicationScoped
class BundleWriter {

    private static final String OUTPUT = "setup.msi";
    private static final String SCRIPT = "build.sh";
    private static final String TOOLS_SCRIPT = "build-msitools.sh";

    private final Template script;
    private final Template readme;

    BundleWriter(@Location("wix/build.txt") Template script, @Location("wix/readme.txt") Template readme) {
        this.script = script;
        this.readme = readme;
    }

    /** Expects that the directory with the sources is complete. */
    void write(Job job, InstallerConfig config, FileLayout layout, List<String> options, Map<String, Path> uploads)
            throws IOException, InterruptedException {
        boolean severalCabinets = layout.cabinetCount() > 1 || !layout.embedded();
        List<String> commands = BuildCommands.create("wixl", "msibuild", config, options, OUTPUT).stream()
                .map(BuildCommands::toShell).toList();
        Files.writeString(job.sources().resolve(SCRIPT), script.data("commands", commands, "output", OUTPUT).render());
        Files.writeString(job.sources().resolve("README.txt"), readme
                .data("config", config, "commands", commands, "output", OUTPUT)
                .data("directoryChoice", config.dialogs().choosesDirectory())
                .data("severalCabinets", severalCabinets).data("separate", !layout.embedded())
                .data("copies", layout.hasCopies())
                .data("hasZip", uploads.containsKey(PackagingService.ZIP_KEY)).render());

        if (config.dialogs().choosesDirectory() || severalCabinets) {
            try (InputStream in = BundleWriter.class.getResourceAsStream("/scripts/" + TOOLS_SCRIPT)) {
                Files.copy(in, job.sources().resolve(TOOLS_SCRIPT));
            }
        }

        Path originals = Files.createDirectories(job.sources().resolve("originals"));
        Dialogs dialogs = config.dialogs();
        copyOriginal("banner", dialogs.banner(), uploads, originals);
        copyOriginal("background", dialogs.background(), uploads, originals);
        copyOriginal("license", dialogs.licenseFile(), uploads, originals);

        Archives.zip(job.sources(), job.baseName(), job.bundleFile(), true, Set.of(SCRIPT, TOOLS_SCRIPT));
    }

    /** Images and licenses are converted for the installer, so the uploaded files are added as well. */
    private static void copyOriginal(String kind, Upload upload, Map<String, Path> uploads, Path directory)
            throws IOException {
        if (upload != null && uploads.containsKey(upload.key())) {
            String name = String.valueOf(upload.fileName()).replaceAll("[^\\p{L}\\p{N}._-]+", "_");
            Files.copy(uploads.get(upload.key()), directory.resolve(kind + "-" + name));
        }
    }
}
