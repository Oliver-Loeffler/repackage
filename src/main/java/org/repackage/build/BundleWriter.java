package org.repackage.build;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import jakarta.enterprise.context.ApplicationScoped;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.Dialogs;
import org.repackage.config.InstallerConfig.Upload;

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
    void write(Job job, InstallerConfig config, List<String> options, Map<String, Path> uploads) throws IOException {
        List<String> commands = BuildCommands.create("wixl", "msibuild", config, options, OUTPUT).stream()
                .map(BuildCommands::toShell).toList();
        Files.writeString(job.sources().resolve(SCRIPT), script.data("commands", commands, "output", OUTPUT).render());
        Files.writeString(job.sources().resolve("README.txt"), readme
                .data("config", config, "commands", commands, "output", OUTPUT)
                .data("directoryChoice", config.dialogs().choosesDirectory())
                .data("hasZip", uploads.containsKey(PackagingService.ZIP_KEY)).render());

        if (config.dialogs().choosesDirectory()) {
            try (InputStream in = BundleWriter.class.getResourceAsStream("/scripts/" + TOOLS_SCRIPT)) {
                Files.copy(in, job.sources().resolve(TOOLS_SCRIPT));
            }
        }

        Path originals = Files.createDirectories(job.sources().resolve("originals"));
        Dialogs dialogs = config.dialogs();
        copyOriginal("banner", dialogs.banner(), uploads, originals);
        copyOriginal("background", dialogs.background(), uploads, originals);
        copyOriginal("license", dialogs.licenseFile(), uploads, originals);

        zip(job.sources(), job.baseName(), job.bundleFile());
    }

    /** Images and licenses are converted for the installer, so the uploaded files are added as well. */
    private static void copyOriginal(String kind, Upload upload, Map<String, Path> uploads, Path directory)
            throws IOException {
        if (upload != null && uploads.containsKey(upload.key())) {
            String name = String.valueOf(upload.fileName()).replaceAll("[^\\p{L}\\p{N}._-]+", "_");
            Files.copy(uploads.get(upload.key()), directory.resolve(kind + "-" + name));
        }
    }

    /**
     * With Unix permissions the ZIP is marked as created on Unix. Otherwise unzip does not decode the file names as UTF-8,
     * and the main.wxs would not match the files any more. The classes of the JDK do not support this.
     */
    private static void zip(Path directory, String root, Path target) throws IOException {
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(target); Stream<Path> files = Files.walk(directory)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile).sorted()::iterator) {
                ZipArchiveEntry entry = new ZipArchiveEntry(file, root + "/" + directory.relativize(file));
                boolean script = file.equals(directory.resolve(SCRIPT)) || file.equals(directory.resolve(TOOLS_SCRIPT));
                entry.setUnixMode(script ? 0100755 : 0100644);
                zip.putArchiveEntry(entry);
                Files.copy(file, zip);
                zip.closeArchiveEntry();
            }
        }
    }
}
