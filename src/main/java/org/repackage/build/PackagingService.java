package org.repackage.build;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;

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

import io.quarkus.scheduler.Scheduled;

/** Builds the installers in the background. */
@ApplicationScoped
public class PackagingService {

    /** The key of the upload with the ZIP file. */
    public static final String ZIP_KEY = "zip";

    private static final Logger LOG = Logger.getLogger(PackagingService.class);

    private final PackagingConfig settings;
    private final WixGenerator generator;
    private final BundleWriter bundleWriter;
    private final ExecutorService executor;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    public PackagingService(PackagingConfig settings, WixGenerator generator, BundleWriter bundleWriter) {
        this.bundleWriter = bundleWriter;
        this.settings = settings;
        this.generator = generator;
        this.executor = Executors.newFixedThreadPool(settings.maxConcurrentBuilds(),
                Thread.ofPlatform().name("packaging-", 0).factory());
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public Optional<Job> job(String id) {
        return Optional.ofNullable(jobs.get(id));
    }

    /**
     * Takes over the uploaded files and queues the job.
     *
     * @param uploadedFiles the files by the keys that the configuration uses for them
     */
    public Job submit(Job.Goal goal, InstallerConfig config, Map<String, Path> uploadedFiles) throws IOException {
        Job job = new Job(goal, config, settings.workDir().toAbsolutePath());
        Map<String, Path> uploads = new HashMap<>();
        Files.createDirectories(job.uploads());
        for (var upload : uploadedFiles.entrySet()) {
            Path target = job.uploads().resolve(Integer.toString(uploads.size()));
            Files.move(upload.getValue(), target);
            uploads.put(upload.getKey(), target);
        }
        jobs.put(job.id(), job);
        job.log().info("Waiting for a free slot");
        executor.execute(() -> run(job, uploads));
        return job;
    }

    private void run(Job job, Map<String, Path> uploads) {
        job.status(Job.Status.RUNNING);
        Job.Status result = Job.Status.FAILED;
        try (JobLog log = job.log()) {
            try {
                build(job, uploads);
                log.info("Finished");
                result = Job.Status.SUCCEEDED;
            } catch (PackagingException e) {
                log.add(Stream.STDERR, e.getMessage());
            } catch (InterruptedException e) {
                log.add(Stream.STDERR, "The application is shutting down");
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                LOG.errorf(e, "Job %s failed", job.id());
                log.add(Stream.STDERR, "Unexpected error: " + e);
            }
            if (result == Job.Status.FAILED) {
                log.info("Packaging failed");
            }
            deleteRecursively(job.uploads());
            deleteRecursively(job.sources());
        } catch (IOException e) {
            LOG.warnf(e, "Cannot clean up job %s", job.id());
        } finally {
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
            // A bundle is useful without the ZIP file, too: its contents can be added to the directory later.
            boolean zipOptional = job.goal() == Job.Goal.BUNDLE && zip == null;
            List<Problem> problems = ConfigValidator.validate(config, payload, zipOptional);
            if (!problems.isEmpty()) {
                problems.forEach(problem -> log.add(Stream.STDERR, problem.field() + ": " + problem.message()));
                throw new PackagingException("The configuration does not match the uploaded files");
            }
            log.info("Unpacking " + payload.files().size() + " files");
            unpack(payload, zip, uploads, payloadDirectory, log);
        }

        List<String> options = convertAssets(config, uploads, job.sources(), log);

        log.info("Generating main.wxs");
        Files.writeString(job.wxsFile(), generator.generate(config, payload));
        Files.copy(job.wxsFile(), job.sources().resolve("main.wxs"));

        if (job.goal() == Job.Goal.BUNDLE) {
            log.info("Creating the bundle");
            bundleWriter.write(job, config, options, uploads);
            return;
        }
        String output = job.sources().relativize(job.msiFile()).toString();
        for (List<String> command : BuildCommands.create(settings.wixl(), settings.msibuild(), config, options, output)) {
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
        runTool(job, lines::add, List.of(settings.msiinfo(), "export", job.msiFile().toString(), "File"));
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

    /** Deletes old jobs, including those of a previous run of the application. */
    @Scheduled(every = "1h")
    void deleteOldJobs() throws IOException {
        Path workDirectory = settings.workDir();
        if (!Files.isDirectory(workDirectory)) {
            return;
        }
        Instant limit = Instant.now().minus(settings.retention());
        try (var directories = Files.newDirectoryStream(workDirectory, Job.DIRECTORY_PREFIX + "*")) {
            for (Path directory : directories) {
                String id = directory.getFileName().toString().substring(Job.DIRECTORY_PREFIX.length());
                Job job = jobs.get(id);
                boolean active = job != null && !job.status().finished();
                if (!active && Files.getLastModifiedTime(directory).toInstant().isBefore(limit)) {
                    jobs.remove(id);
                    deleteRecursively(directory);
                }
            }
        }
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                if (e != null) {
                    throw e;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
