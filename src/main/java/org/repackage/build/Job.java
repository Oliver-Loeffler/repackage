package org.repackage.build;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.repackage.config.InstallerConfig;

/** One packaging run and its directory. */
public final class Job {

    static final String DIRECTORY_PREFIX = "job-";

    public enum Goal {
        /** Build the MSI. */
        INSTALLER,
        /** Collect everything that is needed to build the MSI by hand. */
        BUNDLE
    }

    public enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED;

        public boolean finished() {
            return this == SUCCEEDED || this == FAILED;
        }
    }

    /** A result that can be downloaded: the file in the job directory and the name for the user. */
    public record Artifact(String file, String downloadName, long size) {
    }

    private final String id = UUID.randomUUID().toString();
    private final Goal goal;
    private final InstallerConfig config;
    private final Path directory;
    private final JobLog log;
    private volatile Status status = Status.QUEUED;

    Job(Goal goal, InstallerConfig config, Path workDirectory) throws IOException {
        this.goal = goal;
        this.config = config;
        this.directory = Files.createDirectories(workDirectory.resolve(DIRECTORY_PREFIX + id));
        this.log = new JobLog(logFile());
    }

    public String id() {
        return id;
    }

    Goal goal() {
        return goal;
    }

    public InstallerConfig config() {
        return config;
    }

    public Path directory() {
        return directory;
    }

    public JobLog log() {
        return log;
    }

    public Status status() {
        return status;
    }

    void status(Status status) {
        this.status = status;
    }

    Path uploads() {
        return directory.resolve("uploads");
    }

    Path sources() {
        return directory.resolve("sources");
    }

    Path temporary() {
        return directory.resolve("temporary");
    }

    Path wxsFile() {
        return directory.resolve("main.wxs");
    }

    Path msiFile() {
        return directory.resolve("setup.msi");
    }

    /** For the MSI and the cabinets, if these are separate files. */
    Path installerDirectory() {
        return directory.resolve("installer");
    }

    /** The contents of that directory for the download. */
    Path installerArchive() {
        return directory.resolve("installer.zip");
    }

    Path bundleFile() {
        return directory.resolve("bundle.zip");
    }

    private Path logFile() {
        return directory.resolve("build.log");
    }

    /** Name, version and architecture in a form that is safe for file names. */
    String baseName() {
        String architecture = config.arch().name().toLowerCase();
        return (config.name() + "-" + config.version() + "-" + architecture).replaceAll("[^\\p{L}\\p{N}._-]+", "-");
    }

    /** The installer or bundle is only offered if the job succeeded, the other files as soon as they exist. */
    public List<Artifact> artifacts() {
        List<Artifact> result = new ArrayList<>();
        if (status == Status.SUCCEEDED) {
            addArtifact(result, msiFile(), baseName() + ".msi");
            addArtifact(result, installerArchive(), baseName() + "-installer.zip");
            addArtifact(result, bundleFile(), baseName() + "-bundle.zip");
        }
        addArtifact(result, logFile(), baseName() + ".log");
        addArtifact(result, wxsFile(), "main.wxs");
        return result;
    }

    private static void addArtifact(List<Artifact> artifacts, Path file, String downloadName) {
        if (Files.exists(file)) {
            artifacts.add(new Artifact(file.getFileName().toString(), downloadName, file.toFile().length()));
        }
    }
}
