package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.logging.Logger;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The logs of the jobs that have ended, and whose jobs they were. They stay when the files of a job are deleted, and also
 * after a restart of the application. Only the oldest ones of a user are deleted if there are too many.
 */
@ApplicationScoped
public class JobHistory {

    private static final Logger LOG = Logger.getLogger(JobHistory.class);

    static final String DIRECTORY = "history";
    /** The IDs come from requests, so they must not be able to lead to other files. */
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    /** The first line of the log with the name of the application, see {@link PackagingService}. */
    private static final String NAME_LINE = "Packaging ";

    /** What is left of a job. Older versions only stored the status and the lines, the rest is null then. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Entry(String user, Job.Goal goal, String name, Instant created, Job.Status status,
            List<JobLog.Line> lines) {
    }

    /** @param job null if the file is damaged or something else */
    private record Known(String user, Job.Summary job, FileTime modified) {
    }

    private final Path directory;
    private final int maxEntries;
    private final JsonMapper json;
    /** What the list needs from the files, because it would take too long to read all logs each time. */
    private Map<Path, Known> known = Map.of();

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
        var byUser = scan().entrySet().stream()
                .sorted(Comparator.comparing(file -> file.getValue().modified()))
                .collect(Collectors.groupingBy(file -> Objects.toString(file.getValue().user(), "")));
        for (var files : byUser.values()) {
            for (var old : files.subList(0, Math.max(0, files.size() - maxEntries))) {
                Files.deleteIfExists(old.getKey());
            }
        }
    }

    /** Only reads files that are new or have changed. Another instance of the application may use the same directory. */
    private Map<Path, Known> scan() throws IOException {
        Map<Path, Known> result = new HashMap<>();
        if (Files.isDirectory(directory)) {
            try (var files = Files.newDirectoryStream(directory)) {
                for (Path file : files) {
                    FileTime modified = Files.getLastModifiedTime(file);
                    Known before = known.get(file);
                    result.put(file, before != null && before.modified().equals(modified) ? before : read(file, modified));
                }
            }
        }
        known = result;
        return result;
    }

    private Known read(Path file, FileTime modified) {
        String id = file.getFileName().toString().replaceFirst("\\.json$", "");
        return find(id).map(entry -> new Known(entry.user(), new Job.Summary(id, entry.goal(), name(entry),
                Objects.requireNonNullElse(entry.created(), modified.toInstant()), entry.status()), modified))
                .orElse(new Known(null, null, modified));
    }

    private static String name(Entry entry) {
        return entry.name() != null ? entry.name() : entry.lines().stream().map(JobLog.Line::text)
                .filter(text -> text.startsWith(NAME_LINE)).findFirst().orElse(NAME_LINE).substring(NAME_LINE.length());
    }

    /**
     * The jobs of a user, in any order.
     *
     * @param withoutUser also those from older versions, which did not store the user
     */
    synchronized List<Job.Summary> list(String user, boolean withoutUser) throws IOException {
        return scan().values().stream().filter(entry -> entry.job() != null)
                .filter(entry -> entry.user() == null ? withoutUser : entry.user().equals(user)).map(Known::job).toList();
    }

    /**
     * Deletes what {@link #list} returns.
     *
     * @param keep whether the job with this ID stays in the history
     */
    synchronized void delete(String user, boolean withoutUser, Predicate<String> keep) throws IOException {
        for (Job.Summary job : list(user, withoutUser)) {
            if (!keep.test(job.id())) {
                Files.deleteIfExists(file(job.id()));
            }
        }
    }

    public Optional<Entry> find(String id) {
        if (!ID.matcher(id).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(json.readValue(Files.readAllBytes(file(id)), Entry.class))
                    .filter(entry -> entry.status() != null && entry.lines() != null);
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
