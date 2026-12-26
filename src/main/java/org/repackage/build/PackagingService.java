package org.repackage.build;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

import org.jboss.logging.Logger;
import org.repackage.build.JobLog.Stream;
import org.repackage.config.ConfigValidator;
import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.Dialogs;
import org.repackage.config.InstallerConfig.Shortcut;
import org.repackage.config.InstallerConfig.Upload;
import org.repackage.config.Payload;
import org.repackage.config.Payload.PayloadFile;
import org.repackage.config.Payload.Source;
import org.repackage.config.Problem;
import org.repackage.wix.WixGenerator;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;

/** Builds the installers in the background. */
@ApplicationScoped
public class PackagingService {

    /** The key of the upload with the ZIP file. */
    public static final String ZIP_KEY = "zip";

    private static final Logger LOG = Logger.getLogger(PackagingService.class);
    private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(5);

    private final PackagingConfig settings;
    private final WorkDirectory workDirectory;
    private final MsiTools tools;
    private final WixGenerator generator;
    private final BundleWriter bundleWriter;
    private final ExecutorService executor;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    public PackagingService(PackagingConfig settings, WorkDirectory workDirectory, MsiTools tools,
            WixGenerator generator, BundleWriter bundleWriter) {
        this.bundleWriter = bundleWriter;
        this.settings = settings;
        this.workDirectory = workDirectory;
        this.tools = tools;
        this.generator = generator;
        this.executor = Executors.newFixedThreadPool(settings.maxConcurrentBuilds(),
                Thread.ofPlatform().name("packaging-", 0).factory());
    }

    /** Stops the running builds and waits until they have deleted their files. */
    void shutdown(@Observes ShutdownEvent event) throws InterruptedException {
        executor.shutdownNow();
        executor.awaitTermination(SHUTDOWN_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }

    public Optional<Job> job(String id) {
        return Optional.ofNullable(jobs.get(id));
    }

    /** Checks whether the goal can be reached with this configuration and the available tools. */
    public List<Problem> validate(Job.Goal goal, InstallerConfig config, Payload payload, boolean hasZip) {
        if (goal == Job.Goal.BUNDLE) {
            // A bundle is useful without the ZIP file, too: its contents can be added to the directory later. It may also
            // be built on another system, so the tools of this one do not matter.
            return ConfigValidator.validate(config, payload, !hasZip);
        }
        List<Problem> problems = new ArrayList<>(ConfigValidator.validate(config, payload));
        problems.addAll(tools.problems(config));
        return problems;
    }

    /**
     * Checks whether there is enough disk space for a job: for the uploads, the unpacked files, and an installer or bundle
     * that is as large as these in the worst case.
     *
     * @return a message for the user if there is not
     */
    public Optional<String> spaceProblem(Payload payload, long uploadSize) {
        return workDirectory.spaceProblem(uploadSize + 2 * payload.totalSize());
    }

    /**
     * Takes over the uploaded files and queues the job.
     *
     * @param uploadedFiles the files by the keys that the configuration uses for them
     */
    public Job submit(Job.Goal goal, InstallerConfig config, Map<String, Path> uploadedFiles) throws IOException {
        Job job = new Job(goal, config, workDirectory.path());
        try {
            Map<String, Path> uploads = new HashMap<>();
            Files.createDirectories(job.uploads());
            for (var upload : uploadedFiles.entrySet()) {
                Path target = job.uploads().resolve(Integer.toString(uploads.size()));
                Files.move(upload.getValue(), target);
                uploads.put(upload.getKey(), target);
            }
            job.log().info("Waiting for a free slot");
            jobs.put(job.id(), job);
            executor.execute(() -> run(job, uploads));
            return job;
        } catch (IOException | RuntimeException e) {
            jobs.remove(job.id());
            job.log().close();
            workDirectory.delete(job.directory());
            throw e;
        }
    }

    private void run(Job job, Map<String, Path> uploads) {
        job.status(Job.Status.RUNNING);
        Job.Status result = Job.Status.FAILED;
        try (JobLog log = job.log()) {
            try {
                build(job, uploads);
                result = Job.Status.SUCCEEDED;
            } catch (PackagingException e) {
                log.add(Stream.STDERR, e.getMessage());
            } catch (InterruptedException e) {
                log.add(Stream.STDERR, "The application is shutting down");
            } catch (Exception | Error e) {
                // Also errors like OutOfMemoryError: they only affect this job, and the user has to see them.
                LOG.errorf(e, "Job %s failed", job.id());
                log.add(Stream.STDERR, "Unexpected error: " + e);
            }
            log.info(result == Job.Status.SUCCEEDED ? "Finished" : "Packaging failed");
        } catch (IOException | UncheckedIOException e) {
            LOG.warnf(e, "Cannot write the log of job %s", job.id());
        } finally {
            workDirectory.delete(job.uploads());
            workDirectory.delete(job.sources());
            if (result == Job.Status.FAILED) {
                workDirectory.delete(job.msiFile());
                workDirectory.delete(job.bundleFile());
            }
            job.status(result);
        }
    }

    private void build(Job job, Map<String, Path> uploads)
            throws IOException, PackagingException, InterruptedException {
        JobLog log = job.log();
        InstallerConfig config = job.config();
        Payload payload;
        log.info("Packaging " + config.name() + " " + config.version());
        Path payloadDirectory = Files.createDirectories(job.sources().resolve(WixGenerator.PAYLOAD_DIRECTORY));

        try (ZipSource zip = uploads.containsKey(ZIP_KEY) ? ZipSource.open(uploads.get(ZIP_KEY)) : null) {
            // The front end only has a preview of the contents, the uploaded file is what counts.
            config = config.withZipEntries(zip == null ? List.of() : zip.items());
            payload = Payload.of(config);
            List<Problem> problems = validate(job.goal(), config, payload, zip != null);
            if (!problems.isEmpty()) {
                problems.forEach(problem -> log.add(Stream.STDERR, problem.field() + ": " + problem.message()));
                throw new PackagingException("The configuration does not match the uploaded files");
            }
            Optional<String> spaceProblem = spaceProblem(payload, 0);
            if (spaceProblem.isPresent()) {
                throw new PackagingException("The server has " + spaceProblem.get());
            }
            log.info("Unpacking " + payload.files().size() + " files");
            unpack(payload, zip, uploads, payloadDirectory, log);
        }

        List<String> options = convertAssets(config, uploads, job.sources(), log);

        log.info("Generating main.wxs");
        Files.writeString(job.wxsFile(), generator.generate(config, payload));
        Files.copy(job.wxsFile(), job.sources().resolve("main.wxs"));

        if (job.goal() == Job.Goal.BUNDLE) {
            if (!uploads.containsKey(ZIP_KEY)) {
                log.info("No ZIP file was selected, so the bundle only contains the additional files");
            }
            log.info("Creating the bundle");
            bundleWriter.write(job, config, options, uploads);
            return;
        }
        tools.inspectWixl().ifPresent(wixl -> log.info("Building with wixl " + wixl.version()));
        String output = job.sources().relativize(job.msiFile()).toString();
        for (List<String> command : BuildCommands.create(tools.wixl(), tools.msibuild(), config, options, output)) {
            log.info("$ " + BuildCommands.toShell(command));
            runTool(job, line -> log.add(Stream.STDOUT, line), command);
        }
        verifyFileCount(job, payload.files().size());
    }

    private static void unpack(Payload payload, ZipSource zip, Map<String, Path> uploads, Path target, JobLog log)
            throws IOException, PackagingException {
        long remaining = Payload.MAX_BYTES;
        for (PayloadFile file : payload.files()) {
            Path path;
            try {
                path = target.resolve(file.path()).normalize();
            } catch (InvalidPathException e) {
                throw new PackagingException("Cannot store \"" + file.path()
                        + "\". The application must run with a UTF-8 locale, for example LC_ALL=C.UTF-8", e);
            }
            if (!path.startsWith(target)) {
                throw new PackagingException("\"" + file.path() + "\" is outside of the installation directory");
            }
            Files.createDirectories(path.getParent());
            if (file.source() instanceof Source.FromUpload(String key)) {
                log.info("Adding " + file.path());
                Files.move(upload(uploads, key, file.path()), path);
                remaining -= Files.size(path);
            } else {
                try (InputStream in = open(file.source(), zip); OutputStream out = Files.newOutputStream(path)) {
                    remaining -= copy(in, out, remaining);
                }
            }
            if (remaining < 0) {
                throw new PackagingException(Payload.tooLargeMessage());
            }
        }
    }

    private static InputStream open(Source source, ZipSource zip) throws IOException {
        return switch (source) {
            case Source.FromZip(String entryName) -> zip.content(entryName);
            case Source.Generated(byte[] content) -> new ByteArrayInputStream(content);
            case Source.FromUpload upload -> throw new IllegalArgumentException(upload.key());
        };
    }

    /** Stops after the limit, because the sizes in a ZIP file can be wrong. */
    private static long copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int count;
        while (total <= limit && (count = in.read(buffer)) > 0) {
            out.write(buffer, 0, count);
            total += count;
        }
        return total;
    }

    private static Path upload(Map<String, Path> uploads, String key, String description) throws PackagingException {
        Path file = uploads.get(key);
        if (file == null) {
            throw new PackagingException("The file for \"" + description + "\" was not uploaded");
        }
        return file;
    }

    /**
     * wixl searches the files for its dialogs in the current directory first. Later versions also have variables for
     * them, which older ones ignore.
     *
     * @return the options for wixl
     */
    private static List<String> convertAssets(InstallerConfig config, Map<String, Path> uploads, Path sources,
            JobLog log) throws IOException, PackagingException {
        List<String> options = new ArrayList<>();
        for (int i = 0; i < config.shortcuts().size(); i++) {
            Shortcut shortcut = config.shortcuts().get(i);
            if (shortcut.iconUpload() != null) {
                String name = shortcut.iconUpload().fileName();
                Assets.copyIcon(upload(uploads, shortcut.iconUpload().key(), name), name,
                        sources.resolve(WixGenerator.uploadedIcon(i)));
            }
        }
        Dialogs dialogs = config.dialogs();
        if (!dialogs.wizard()) {
            return options;
        }
        options.addAll(List.of("--ext", "ui"));
        if (dialogs.hasLicense()) {
            log.info("Converting the license");
            Path target = sources.resolve("License.rtf");
            if (dialogs.licenseFile() != null) {
                Upload file = dialogs.licenseFile();
                Assets.convertLicense(upload(uploads, file.key(), file.fileName()), target);
            } else {
                Assets.writeLicense(dialogs.licenseText(), target);
            }
            options.addAll(List.of("-D", "WixUILicenseRtf=License.rtf"));
        }
        if (dialogs.banner() != null) {
            log.info("Converting the banner image");
            convertImage(dialogs.banner(), uploads, sources, "ui/bitmaps/bannrbmp.bmp", Assets.BANNER_WIDTH,
                    Assets.BANNER_HEIGHT);
            options.addAll(List.of("-D", "WixUIBannerBmp=ui/bitmaps/bannrbmp.bmp"));
        }
        if (dialogs.background() != null) {
            log.info("Converting the background image");
            convertImage(dialogs.background(), uploads, sources, "ui/bitmaps/dlgbmp.bmp", Assets.BACKGROUND_WIDTH,
                    Assets.BACKGROUND_HEIGHT);
            options.addAll(List.of("-D", "WixUIDialogBmp=ui/bitmaps/dlgbmp.bmp"));
        }
        return options;
    }

    private static void convertImage(Upload image, Map<String, Path> uploads, Path sources, String target, int width,
            int height) throws IOException, PackagingException {
        Assets.convertImage(upload(uploads, image.key(), image.fileName()), image.fileName(), sources.resolve(target),
                width, height);
    }

    /** For some mistakes wixl only prints a warning and leaves the file out. */
    private void verifyFileCount(Job job, int expected) throws PackagingException, InterruptedException {
        List<String> lines = new ArrayList<>();
        runTool(job, lines::add, List.of(tools.msiinfo(), "export", job.msiFile().toString(), "File"));
        // Three header lines: column names, column types, and the table with its keys.
        int actual = lines.size() - 3;
        if (actual != expected) {
            throw new PackagingException(
                    "The installer contains " + actual + " files instead of " + expected + ", see the output of wixl");
        }
        job.log().info("Verified: the installer contains " + actual + " files");
    }

    private void runTool(Job job, Consumer<String> stdout, List<String> command)
            throws PackagingException, InterruptedException {
        int exitCode = ToolRunner.run(command, job.sources(), settings.toolTimeout(), stdout,
                line -> job.log().add(Stream.STDERR, line));
        if (exitCode != 0) {
            throw new PackagingException(command.getFirst() + " failed with exit code " + exitCode);
        }
    }

    @Scheduled(every = "1h")
    void deleteOldJobs() throws IOException {
        workDirectory.deleteOlderThan(Instant.now().minus(settings.retention()), directory -> {
            Job job = jobs.get(directory.substring(Job.DIRECTORY_PREFIX.length()));
            return job != null && !job.status().finished();
        });
        jobs.values().removeIf(job -> !Files.exists(job.directory()));
    }
}
