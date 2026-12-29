package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import jakarta.enterprise.context.ApplicationScoped;

import net.raumzeitfalle.repackage.config.FileNames;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.Dialogs;
import net.raumzeitfalle.repackage.config.InstallerConfig.IconField;
import net.raumzeitfalle.repackage.config.InstallerConfig.Upload;
import net.raumzeitfalle.repackage.wix.FileLayout;
import net.raumzeitfalle.repackage.wix.WixGenerator;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import tools.jackson.databind.json.JsonMapper;

/** Packs the sources of an installer and the instructions to build it into a ZIP file. */
@ApplicationScoped
class BundleWriter {

    private static final String DEFAULT_OUTPUT = "setup.msi";
    private static final String SCRIPT = "build.sh";
    private static final String TOOLS_SCRIPT = "build-msitools.sh";

    private final Template script;
    private final Template readme;
    private final JsonMapper json;

    BundleWriter(@Location("wix/build.txt") Template script, @Location("wix/readme.txt") Template readme,
            JsonMapper json) {
        this.script = script;
        this.readme = readme;
        this.json = json;
    }

    /** Expects that the directory with the sources is complete. */
    void write(Job job, InstallerConfig config, FileLayout layout, List<String> options, Map<String, Path> uploads)
            throws IOException, InterruptedException {
        String output = config.fileName().isEmpty() ? DEFAULT_OUTPUT : job.msiName();
        boolean severalCabinets = layout.cabinetCount() > 1 || !layout.embedded();
        boolean newerWixl = severalCabinets || config.dialogs().choosesDirectory() || config.choosesFeatures();
        // The checksum cannot be a part of the bundle: each build results in a different MSI, even with the same sources.
        List<String> commands = Stream.concat(
                BuildCommands.create("wixl", "msibuild", config, options, output).stream().map(BuildCommands::toShell),
                Stream.of(Checksum.command(output))).toList();
        String checksumFile = output + Checksum.EXTENSION;
        Files.writeString(job.sources().resolve(SCRIPT), script.data("commands", commands, "output", output)
                .data("showChecksum", BuildCommands.toShell(List.of("cat", checksumFile)))
                .data("message", BuildCommands.toShell(List.of("echo", "Created " + output))).render());
        String configFile = FileNames.configuration(config);
        Files.write(job.sources().resolve(configFile),
                json.writerWithDefaultPrettyPrinter().writeValueAsBytes(withImages(config, uploads)));
        Files.writeString(job.sources().resolve("README.txt"), readme
                .data("config", config, "commands", commands, "output", output, "configFile", configFile)
                .data("checksumFile", checksumFile)
                .data("checkedFile", BuildCommands.toShell(List.of(checksumFile)))
                .data("directoryChoice", config.dialogs().choosesDirectory()).data("newerWixl", newerWixl)
                .data("severalCabinets", severalCabinets).data("separate", !layout.embedded())
                .data("copies", layout.hasCopies())
                .data("hasZip", uploads.containsKey(PackagingService.ZIP_KEY)).render());

        if (newerWixl) {
            try (InputStream in = BundleWriter.class.getResourceAsStream("/scripts/" + TOOLS_SCRIPT)) {
                Files.copy(in, job.sources().resolve(TOOLS_SCRIPT));
            }
        }

        Path originals = Files.createDirectories(job.sources().resolve("originals"));
        Dialogs dialogs = config.dialogs();
        copyOriginal("banner", dialogs.banner(), uploads, originals);
        copyOriginal("background", dialogs.background(), uploads, originals);
        copyOriginal("license", dialogs.licenseFile(), uploads, originals);
        for (IconField icon : config.iconFields()) {
            Upload upload = icon.choice().iconUpload();
            // Icons that were not converted are already there.
            if (upload != null && uploads.containsKey(upload.key()) && Files.mismatch(uploads.get(upload.key()),
                    job.sources().resolve(WixGenerator.preparedIcon(icon))) >= 0) {
                copyOriginal(icon.name(), upload, uploads, originals);
            }
        }

        Archives.zip(job.sources(), job.baseName(), job.bundleFile(), true, Set.of(SCRIPT, TOOLS_SCRIPT));
    }

    /** The front end does the same for "Save configuration". */
    private static InstallerConfig withImages(InstallerConfig config, Map<String, Path> uploads) throws IOException {
        Map<String, String> contents = new HashMap<>();
        for (Upload image : config.images()) {
            if (uploads.containsKey(image.key())) {
                contents.put(image.key(), Base64.getEncoder().encodeToString(Files.readAllBytes(uploads.get(image.key()))));
            }
        }
        return config.withImages(contents);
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
