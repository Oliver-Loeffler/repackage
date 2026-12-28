package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.logging.Logger;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The logs of the jobs that have ended. They stay when the files of a job are deleted, and also after a restart of the
 * application. Only the oldest ones are deleted if there are too many.
 */
@ApplicationScoped
public class JobHistory {

    private static final Logger LOG = Logger.getLogger(JobHistory.class);

    static final String DIRECTORY = "history";
    /** The IDs come from requests, so they must not be able to lead to other files. */
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    /** What is left of a job. */
    public record Entry(Job.Status status, List<JobLog.Line> lines) {
    }

    private final Path directory;
    private final int maxEntries;
    private final JsonMapper json;

    JobHistory(PackagingConfig settings, JsonMapper json) {
        this.directory = settings.workDir().toAbsolutePath().resolve(DIRECTORY);
        this.maxEntries = settings.maxJobLogs();
        this.json = json;
    }

    /** Replaces the entry of a job that was restarted. A failure is only logged, because the job itself has ended well. */
    synchronized void add(String id, Entry entry) {
        try {
            Files.createDirectories(directory);
            Path temporary = directory.resolve(id + ".tmp");
            Files.write(temporary, json.writeValueAsBytes(entry));
            Files.move(temporary, file(id), StandardCopyOption.REPLACE_EXISTING);
            deleteOldest();
        } catch (IOException | RuntimeException e) {
            LOG.warnf(e, "Cannot keep the log of job %s", id);
        }
    }

    private void deleteOldest() throws IOException {
        record Dated(Path file, long time) {
        }
        List<Dated> files = new ArrayList<>();
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path file : entries) {
                files.add(new Dated(file, Files.getLastModifiedTime(file).toMillis()));
            }
        }
        files.sort(Comparator.comparingLong(Dated::time));
        for (Dated old : files.subList(0, Math.max(0, files.size() - maxEntries))) {
            Files.deleteIfExists(old.file());
        }
    }

    public Optional<Entry> find(String id) {
        if (!ID.matcher(id).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(json.readValue(Files.readAllBytes(file(id)), Entry.class));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException | JacksonException e) {
            LOG.warnf(e, "Cannot read the log of job %s", id);
            return Optional.empty();
        }
    }

    private Path file(String id) {
        return directory.resolve(id + ".json");
    }
}
