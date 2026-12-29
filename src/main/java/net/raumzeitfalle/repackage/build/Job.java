package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.raumzeitfalle.repackage.config.FileNames;
import net.raumzeitfalle.repackage.config.InstallerConfig;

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
        QUEUED, RUNNING,
        /** The user has cancelled the job, but it has not stopped yet. */
        CANCELLING,
        SUCCEEDED, FAILED,
        /** Only the uploaded files and the log are left. The job can be started again. */
        CANCELLED;

        public boolean finished() {
            return this == SUCCEEDED || this == FAILED || this == CANCELLED;
        }
    }

    /** A result that can be downloaded: the file in the job directory and the name for the user. */
    public record Artifact(String file, String downloadName, long size) {
    }

    /**
     * What the list of jobs shows.
     *
     * @param goal null if the job is from an older version, which did not store it
     * @param name the name and version of the application
     */
    public record Summary(String id, Goal goal, String name, Instant created, Status status) {
    }

    private final String id = UUID.randomUUID().toString();
    private final Instant created = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private final Goal goal;
    private final InstallerConfig config;
    private final String user;
    private final Path directory;
    /** The uploaded files by the keys that the configuration uses for them. */
    private final Map<String, Path> files = new HashMap<>();
    private volatile JobLog log;
    private volatile Status status = Status.QUEUED;
    private boolean discarded;
    /** The thread that can be interrupted to stop the job. */
    private Thread thread;

    Job(Goal goal, InstallerConfig config, String user, Path workDirectory) throws IOException {
        this.goal = goal;
        this.config = config;
        this.user = user;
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

    /** The one who has submitted the job. */
    String user() {
        return user;
    }

    Summary summary() {
        return new Summary(id, goal, (config.name() + " " + config.version()).strip(), created, status);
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

    synchronized void status(Status status) {
        this.status = status;
    }

    Map<String, Path> files() {
        return files;
    }

    /**
     * Has to be called by the thread that does the work.
     *
     * @return false if the job was cancelled before
     */
    synchronized boolean begin() {
        if (status == Status.CANCELLING) {
            return false;
        }
        status = Status.RUNNING;
        thread = Thread.currentThread();
        return true;
    }

    /**
     * Has to be called by the same thread when the work is done or has failed. The job cannot be cancelled after that.
     *
     * @return whether it was cancelled
     */
    synchronized boolean end() {
        thread = null;
        if (status != Status.CANCELLING) {
            return false;
        }
        Thread.interrupted(); // the thread is used for other jobs
        return true;
    }

    /** @return false if there is nothing to cancel any more */
    synchronized boolean cancel() {
        if (status != Status.QUEUED && (status != Status.RUNNING || thread == null)) {
            return false;
        }
        status = Status.CANCELLING;
        if (thread != null) {
            thread.interrupt();
        }
        return true;
    }

    /** @return false if the job is not cancelled, and cannot be started again */
    synchronized boolean reset() throws IOException {
        if (status != Status.CANCELLED || discarded) {
            return false;
        }
        log = new JobLog(logFile());
        status = Status.QUEUED;
        return true;
    }

    /**
     * Has to be called before the files of the job are deleted. It cannot be started again after that.
     *
     * @return false if the job still needs its files
     */
    synchronized boolean discard() {
        discarded |= status.finished();
        return discarded;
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

    /** The SHA256 of the MSI, also if that is in the archive. */
    Path checksumFile() {
        return directory.resolve("setup.msi" + Checksum.EXTENSION);
    }

    /** For the MSI, its checksum and the cabinets, if these are separate files. */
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

    /** The name of the results without an extension. */
    String baseName() {
        return FileNames.installer(config);
    }

    /** The name of the MSI for the user. */
    String msiName() {
        return baseName() + ".msi";
    }

    /** The installer or bundle is only offered if the job succeeded, the other files as soon as they exist. */
    public List<Artifact> artifacts() {
        List<Artifact> result = new ArrayList<>();
        if (status == Status.SUCCEEDED) {
            addArtifact(result, msiFile(), msiName());
            addArtifact(result, installerArchive(), baseName() + "-installer.zip");
            addArtifact(result, checksumFile(), msiName() + Checksum.EXTENSION);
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
