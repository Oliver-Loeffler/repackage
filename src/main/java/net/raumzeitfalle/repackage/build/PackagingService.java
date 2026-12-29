package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

import org.jboss.logging.Logger;
import net.raumzeitfalle.repackage.build.JobLog.Stream;
import net.raumzeitfalle.repackage.config.ConfigValidator;
import net.raumzeitfalle.repackage.config.IconChoice;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.Dialogs;
import net.raumzeitfalle.repackage.config.InstallerConfig.IconField;
import net.raumzeitfalle.repackage.config.InstallerConfig.Upload;
import net.raumzeitfalle.repackage.config.Payload;
import net.raumzeitfalle.repackage.config.Payload.PayloadFile;
import net.raumzeitfalle.repackage.config.Problem;
import net.raumzeitfalle.repackage.wix.FileLayout;
import net.raumzeitfalle.repackage.wix.WixGenerator;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;

/** Builds the installers in the background. */
@ApplicationScoped
public class PackagingService {

    /** The key of the upload with the ZIP file. */
    public static final String ZIP_KEY = "zip";

    private static final Logger LOG = Logger.getLogger(PackagingService.class);
    private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(5);
    private static final String SHUTDOWN_MESSAGE = "The application is shutting down";

    private final PackagingConfig settings;
    private final WorkDirectory workDirectory;
    private final MsiTools tools;
    private final SymbolStripper stripper;
    private final IconConverter icons;
    private final WixGenerator generator;
    private final BundleWriter bundleWriter;
    private final JobHistory history;
    private final ThreadPoolExecutor executor;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    /** Only a restart of the application ends this mode, so it must not be stored or reset anywhere. */
    private volatile boolean maintenanceMode;

    public PackagingService(PackagingConfig settings, WorkDirectory workDirectory, MsiTools tools,
            SymbolStripper stripper, IconConverter icons, WixGenerator generator, BundleWriter bundleWriter,
            JobHistory history) {
        this.bundleWriter = bundleWriter;
        this.history = history;
        this.settings = settings;
        this.workDirectory = workDirectory;
        this.tools = tools;
        this.stripper = stripper;
        this.icons = icons;
        this.generator = generator;
        this.executor = new ThreadPoolExecutor(settings.maxConcurrentBuilds(), settings.maxConcurrentBuilds(), 0,
                TimeUnit.SECONDS, new LinkedBlockingQueue<>(), Thread.ofPlatform().name("packaging-", 0).factory());
    }

    /** Stops the running builds and waits until they have deleted their files. */
    void shutdown(@Observes ShutdownEvent event) throws InterruptedException {
        // The waiting ones do not start any more. The history has to contain them as well.
        executor.shutdownNow().forEach(task -> finish(((Task) task).job, Job.Status.FAILED, SHUTDOWN_MESSAGE));
        executor.awaitTermination(SHUTDOWN_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }

    public Optional<Job> job(String id) {
        return Optional.ofNullable(jobs.get(id));
    }

    /** What is left of a job after its files were deleted. */
    public Optional<JobHistory.Entry> endedJob(String id) {
        return history.find(id);
    }

    /**
     * The jobs of a user, the newest one first. Those that have ended stay in the list as long as the history has their logs.
     *
     * @param withoutUser also the jobs from older versions, which did not store the user
     */
    public List<Job.Summary> jobs(String user, boolean withoutUser) throws IOException {
        Map<String, Job.Summary> result = new HashMap<>();
        history.list(user, withoutUser).forEach(job -> result.put(job.id(), job));
        // If a cancelled job was started again, the history still has its old status.
        jobs.values().stream().filter(job -> job.user().equals(user))
                .forEach(job -> result.put(job.id(), job.summary()));
        return result.values().stream().sorted(Comparator.comparing(Job.Summary::created).reversed()).toList();
    }

    /**
     * Deletes the jobs in the list of a user that have ended, with their results, uploads and logs. Those that are waiting or
     * running stay.
     *
     * @param withoutUser also the jobs from older versions, which did not store the user
     */
    public void deleteHistory(String user, boolean withoutUser) throws IOException {
        deleteEndedJobs(job -> job.user().equals(user));
        // A job that is just ending is already in the history, but its files still exist.
        history.delete(user, withoutUser, jobs::containsKey);
    }

    /** Checks whether the goal can be reached with this configuration and the available tools. */
    public List<Problem> validate(Job.Goal goal, InstallerConfig config, Payload payload, boolean hasZip) {
        // A bundle is useful without the ZIP file, too: its contents can be added to the directory later.
        boolean bundle = goal == Job.Goal.BUNDLE;
        List<Problem> problems = new ArrayList<>(ConfigValidator.validate(config, payload, bundle && !hasZip));
        stripper.problem(config).ifPresent(problems::add);
        problems.addAll(icons.problems(config));
        if (!bundle) {
            // A bundle may be built on another system, so these tools do not matter for it.
            problems.addAll(tools.problems(config, payload));
        }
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
     * @param user the job appears in the list of this user
     */
    public Job submit(Job.Goal goal, InstallerConfig config, Map<String, Path> uploadedFiles, String user)
            throws IOException {
        Job job = new Job(goal, config, user, workDirectory.path());
        try {
            Files.createDirectories(job.uploads());
            for (var upload : uploadedFiles.entrySet()) {
                Path target = job.uploads().resolve(Integer.toString(job.files().size()));
                Files.move(upload.getValue(), target);
                job.files().put(upload.getKey(), target);
            }
            enqueue(job);
            return job;
        } catch (IOException | RuntimeException e) {
            jobs.remove(job.id());
            job.log().close();
            workDirectory.delete(job.directory());
            throw e;
        }
    }

    /** Synchronized like the start of the maintenance mode: after that, no job can appear any more. */
    private synchronized void enqueue(Job job) {
        rejectInMaintenanceMode();
        jobs.put(job.id(), job);
        job.log().info("Waiting for a free slot");
        executor.execute(new Task(job));
    }

    /** A job in the queue of the executor. Tasks for the same job are equal, so that it can be found there. */
    private final class Task implements Runnable {

        private final Job job;

        Task(Job job) {
            this.job = job;
        }

        @Override
        public void run() {
            PackagingService.this.run(job);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Task task && task.job == job;
        }

        @Override
        public int hashCode() {
            return job.hashCode();
        }
    }

    /**
     * Stops a job, unless it has already finished. Everything that it has created is deleted, but the uploaded files stay.
     * This does not wait for the end of a running job.
     */
    public void cancel(Job job) {
        if (job.cancel() && executor.remove(new Task(job))) {
            finish(job, Job.Status.CANCELLED, null);
        }
    }

    public void cancelAll() {
        Map<Boolean, List<Job>> byWaiting = jobs.values().stream()
                .collect(Collectors.partitioningBy(job -> job.status() == Job.Status.QUEUED));
        // Otherwise a waiting job would start as soon as a running one has stopped.
        byWaiting.get(true).forEach(this::cancel);
        byWaiting.get(false).forEach(this::cancel);
    }

    /**
     * Starts a cancelled job again, with the same settings and files.
     *
     * @return false if the job is not cancelled
     */
    public synchronized boolean restart(Job job) throws IOException {
        rejectInMaintenanceMode();
        if (!job.reset()) {
            return false;
        }
        enqueue(job);
        return true;
    }

    private void rejectInMaintenanceMode() {
        if (maintenanceMode) {
            throw new MaintenanceModeException();
        }
    }

    /**
     * New jobs are rejected from now on, and cancelled ones cannot be restarted. Those that are waiting or running
     * continue. There is no way back except for a restart of the application.
     */
    public synchronized void startMaintenanceMode(String user) {
        if (!maintenanceMode) {
            maintenanceMode = true;
            LOG.warnf("%s has started the maintenance mode, new jobs are rejected until the next restart", user);
        }
    }

    public boolean maintenanceMode() {
        return maintenanceMode;
    }

    private void run(Job job) {
        if (!job.begin()) {
            finish(job, Job.Status.CANCELLED, null);
            return;
        }
        Job.Status result = Job.Status.FAILED;
        String error = null;
        Throwable unexpected = null;
        try {
            build(job, job.files());
            result = Job.Status.SUCCEEDED;
        } catch (PackagingException e) {
            error = e.getMessage();
        } catch (InterruptedException e) {
            error = SHUTDOWN_MESSAGE;
        } catch (Exception | Error e) {
            // Also errors like OutOfMemoryError: they only affect this job, and the user has to see them.
            error = "Unexpected error: " + e;
            unexpected = e;
        }
        if (job.end()) {
            // Any error is a consequence of that.
            finish(job, Job.Status.CANCELLED, null);
            return;
        }
        if (unexpected != null) {
            LOG.errorf(unexpected, "Job %s failed", job.id());
        }
        finish(job, result, error);
    }

    /** Deletes what is not needed any more. The status is set at the end, so nobody can see a job that is half finished. */
    private void finish(Job job, Job.Status result, String error) {
        try (JobLog log = job.log()) {
            if (error != null) {
                log.add(Stream.STDERR, error);
            }
            log.info(switch (result) {
                case SUCCEEDED -> "Finished";
                case CANCELLED -> "Cancelled. The uploaded files are kept, so the job can be restarted";
                default -> "Packaging failed";
            });
        } catch (IOException | UncheckedIOException e) {
            LOG.warnf(e, "Cannot write the log of job %s", job.id());
        } finally {
            workDirectory.delete(job.sources());
            workDirectory.delete(job.temporary());
            workDirectory.delete(job.installerDirectory());
            if (result != Job.Status.SUCCEEDED) {
                workDirectory.delete(job.msiFile());
                workDirectory.delete(job.checksumFile());
                workDirectory.delete(job.bundleFile());
                workDirectory.delete(job.installerArchive());
            }
            if (result == Job.Status.CANCELLED) {
                workDirectory.delete(job.wxsFile());
            } else {
                workDirectory.delete(job.uploads());
            }
            Job.Summary summary = job.summary();
            history.add(job.id(), new JobHistory.Entry(job.user(), summary.goal(), summary.name(), summary.created(), result,
                    job.log().linesFrom(0)));
            job.status(result);
        }
    }

    private void build(Job job, Map<String, Path> uploads)
            throws IOException, PackagingException, InterruptedException {
        JobLog log = job.log();
        InstallerConfig config = job.config();
        Payload payload;
        FileLayout layout;
        log.info("Packaging " + config.name() + " " + config.version());
        Path payloadDirectory = Files.createDirectories(job.sources().resolve(WixGenerator.PAYLOAD_DIRECTORY));

        try (ZipSource zip = uploads.containsKey(ZIP_KEY) ? ZipSource.open(uploads.get(ZIP_KEY)) : null) {
            // The front end only has a preview of the contents, the uploaded file is what counts.
            config = config.withZipEntries(zip == null ? List.of() : zip.items());
            payload = Payload.of(config);
            check(job, config, payload, zip != null);
            Optional<String> spaceProblem = spaceProblem(payload, 0);
            if (spaceProblem.isPresent()) {
                throw new PackagingException("The server has " + spaceProblem.get());
            }
            log.info("Unpacking " + payload.files().size() + " files");
            Unpacker.Result files = new Unpacker(zip, uploads, payloadDirectory).unpack(payload,
                    FileLayout.storesOnce(config, payload), config.packaging().removePdb(), log);
            if (!files.symbolFiles().isEmpty()) {
                payload = payload.without(files.symbolFiles().stream().map(PayloadFile::path).toList());
                log.info(String.format(Locale.ENGLISH, "Left out %,d files with MSVC debug symbols, this saves %,d MB",
                        files.symbolFiles().size(),
                        files.symbolFiles().stream().mapToLong(PayloadFile::size).sum() / 1_000_000));
                check(job, config, payload, zip != null);
            }
            if (!files.originals().isEmpty()) {
                log.info(String.format(Locale.ENGLISH,
                        "%,d of them have the same content as another one and are not stored again, this saves %,d MB",
                        files.originals().size(), files.savedBytes() / 1_000_000));
            }
            if (config.packaging().stripDebug()) {
                files = stripper.strip(files, payloadDirectory, job.temporary(), log);
                workDirectory.delete(job.temporary());
            }
            // Somebody who builds a bundle can get a wixl with this feature, it contains the script for that.
            boolean severalCabinets = job.goal() == Job.Goal.BUNDLE
                    || tools.inspectWixl().map(MsiTools.Wixl::severalCabinets).orElse(false);
            layout = FileLayout.of(config, payload, files.stored(), files.originals(), severalCabinets);
        }
        if (layout.tooLargeToEmbed()) {
            throw new PackagingException("The installer would be larger than 2 GB, which Windows does not support."
                    + " Select separate files for the cabinets");
        }
        if (layout.cabinetCount() > 1 || !layout.embedded()) {
            log.info("Cabinets: " + layout.cabinetCount()
                    + (layout.embedded() ? ", as a part of the MSI" : ", as separate files"));
        }

        Map<String, String> fontNames = prepareFonts(job, payload, uploads);
        prepareIcons(job, config, payload, layout, uploads);
        List<String> options = convertAssets(config, uploads, job.sources(), log);

        log.info("Generating main.wxs");
        Files.writeString(job.wxsFile(), generator.generate(config, payload, layout, fontNames));
        Files.copy(job.wxsFile(), job.sources().resolve("main.wxs"));
        if (config.usesFontTable()) {
            Files.writeString(job.sources().resolve(WixGenerator.FONT_TABLE), WixGenerator.fontTable(payload));
        }

        if (job.goal() == Job.Goal.BUNDLE) {
            if (!uploads.containsKey(ZIP_KEY)) {
                log.info("No ZIP file was selected, so the bundle only contains the additional files");
            }
            log.info("Creating the bundle");
            bundleWriter.write(job, config, layout, options, uploads);
            return;
        }
        tools.inspectWixl().ifPresent(wixl -> log.info("Building with wixl " + wixl.version()));
        Path msi = layout.embedded() ? job.msiFile()
                : Files.createDirectories(job.installerDirectory()).resolve(job.msiName());
        String output = job.sources().relativize(msi).toString();
        for (List<String> command : BuildCommands.create(tools.wixl(), tools.msibuild(), config, options, output)) {
            log.info("$ " + BuildCommands.toShell(command));
            runTool(job, line -> log.add(Stream.STDOUT, line), command);
        }
        verify(job, msi, layout, payload.files().size() + payload.fonts().size());
        if (config.usesFontTable() && countRows(job, msi, "Font") != payload.fonts().size()) {
            throw new PackagingException("The installer does not register all fonts");
        }
        String checksum = Checksum.sha256(msi);
        log.info("SHA256 of " + job.msiName() + ": " + checksum);
        Files.writeString(job.checksumFile(), Checksum.line(checksum, job.msiName()));
        if (!layout.embedded()) {
            Files.copy(job.checksumFile(), msi.resolveSibling(job.msiName() + Checksum.EXTENSION));
            log.info("Packing the MSI and its cabinets into a ZIP file");
            workDirectory.delete(payloadDirectory);
            Archives.zip(job.installerDirectory(), job.baseName(), job.installerArchive(), false, Set.of());
            workDirectory.delete(job.installerDirectory());
        }
    }

    private void check(Job job, InstallerConfig config, Payload payload, boolean hasZip) throws PackagingException {
        List<Problem> problems = validate(job.goal(), config, payload, hasZip);
        if (!problems.isEmpty()) {
            problems.forEach(
                    problem -> job.log().add(Stream.STDERR, problem.field() + ": " + problem.message()));
            throw new PackagingException("The configuration does not match the uploaded files");
        }
    }

    /** @return the names of the fonts by their files */
    private static Map<String, String> prepareFonts(Job job, Payload payload, Map<String, Path> uploads)
            throws IOException, PackagingException, InterruptedException {
        Unpacker unpacker = new Unpacker(null, uploads, job.sources().resolve(WixGenerator.FONTS_DIRECTORY));
        Map<String, String> names = new HashMap<>();
        Map<String, String> files = new HashMap<>();
        for (PayloadFile font : payload.fonts()) {
            Interruptible.check();
            String file = font.path();
            String name = FontFile.fullName(unpacker.add(font), file)
                    .orElseGet(() -> file.substring(0, file.lastIndexOf('.')));
            job.log().info("Adding the font " + name + " (" + file + ")");
            String other = files.putIfAbsent(name, file);
            if (other != null) {
                job.log().info("Note: " + other + " has the same name, so programs may only offer one of them");
            }
            names.put(file, name);
        }
        return names;
    }

    private void prepareIcons(Job job, InstallerConfig config, Payload payload, FileLayout layout,
            Map<String, Path> uploads) throws IOException, PackagingException, InterruptedException {
        for (IconField icon : config.iconFields()) {
            IconChoice choice = icon.choice();
            Path source;
            String name;
            if (choice.iconUpload() != null) {
                name = choice.iconUpload().fileName();
                source = Unpacker.upload(uploads, choice.iconUpload().key(), name);
            } else {
                Optional<PayloadFile> file = payload.file(choice.iconPath());
                if (choice.usesIcoFile() || file.isEmpty()) {
                    continue;
                }
                name = file.get().path();
                source = job.sources().resolve(WixGenerator.payloadPath(file.get(), layout));
            }
            icons.convert(source, name, job.sources().resolve(WixGenerator.preparedIcon(icon)), job.temporary(),
                    job.log());
            workDirectory.delete(job.temporary());
        }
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
                Assets.convertLicense(Unpacker.upload(uploads, file.key(), file.fileName()), target);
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
        Assets.convertImage(Unpacker.upload(uploads, image.key(), image.fileName()), image.fileName(),
                sources.resolve(target), width, height);
    }

    /** For some mistakes wixl only prints a warning and leaves the file out. */
    private void verify(Job job, Path msi, FileLayout layout, int expected)
            throws PackagingException, InterruptedException, IOException {
        int stored = countRows(job, msi, "File");
        int copies = layout.hasCopies() ? countRows(job, msi, "DuplicateFile") : 0;
        if (stored + copies != expected) {
            throw new PackagingException("The installer contains " + (stored + copies) + " files instead of " + expected
                    + ", see the output of wixl");
        }
        if (!layout.embedded()) {
            int packed = 0;
            for (int i = 1; i <= layout.cabinetCount(); i++) {
                packed += Archives.cabinetFileCount(msi.resolveSibling(FileLayout.cabinetName(i)));
            }
            if (packed != stored) {
                throw new PackagingException("The cabinets contain " + packed + " files instead of " + stored);
            }
        }
        job.log().info("Verified: the installer contains " + expected + " files"
                + (copies > 0 ? ", " + copies + " of them as copies" : ""));
    }

    private int countRows(Job job, Path msi, String table) throws PackagingException, InterruptedException {
        List<String> lines = new ArrayList<>();
        runTool(job, lines::add, List.of(tools.msiinfo(), "export", msi.toString(), table));
        // Three header lines: column names, column types, and the table with its keys.
        return lines.size() - 3;
    }

    private void runTool(Job job, Consumer<String> stdout, List<String> command)
            throws PackagingException, InterruptedException {
        JobLog log = job.log();
        int exitCode = ToolRunner.run(command, job.sources(), settings.toolTimeout(), stdout,
                line -> log.add(Stream.STDERR, line));
        if (exitCode != 0) {
            throw new PackagingException(command.getFirst() + " failed with exit code " + exitCode);
        }
    }

    @Scheduled(every = "1h")
    void deleteOldJobs() throws IOException {
        Instant limit = Instant.now().minus(settings.retention());
        deleteEndedJobs(job -> !workDirectory.isNewerThan(limit, job.directory()));
        // Leftovers that do not belong to a job any more.
        workDirectory.deleteOlderThan(limit, directory -> jobs.containsKey(id(directory)));
    }

    /** Deletes all jobs that have ended, with their results and uploads. Only the history still has their logs. */
    public void deleteEndedJobs() {
        deleteEndedJobs(job -> true);
    }

    private void deleteEndedJobs(Predicate<Job> selected) {
        for (Job job : jobs.values()) {
            if (selected.test(job) && job.discard()) {
                jobs.remove(job.id());
                workDirectory.delete(job.directory());
            }
        }
    }

    private static String id(String directory) {
        return directory.substring(Job.DIRECTORY_PREFIX.length());
    }

    /**
     * @param free the free space on the disk with the directory
     * @param reserve what new jobs have to leave of it
     * @param used the size of all files in the directory
     * @param deletable the part of it that belongs to jobs that have ended
     */
    public record Overview(String directory, long free, long reserve, long used, long deletable, long running,
            long waiting, boolean maintenanceMode) {
    }

    public Overview overview() throws IOException {
        List<Job.Status> active = jobs.values().stream().map(Job::status).filter(status -> !status.finished()).toList();
        long waiting = active.stream().filter(status -> status == Job.Status.QUEUED).count();
        long used = 0;
        long deletable = 0;
        for (var entry : workDirectory.sizes().entrySet()) {
            used += entry.getValue();
            if (entry.getKey().startsWith(Job.DIRECTORY_PREFIX)) {
                Job job = jobs.get(id(entry.getKey()));
                deletable += job != null && job.status().finished() ? entry.getValue() : 0;
            }
        }
        return new Overview(workDirectory.path().toString(), workDirectory.freeSpace(),
                settings.minFreeSpace().asLongValue(), used, deletable, active.size() - waiting, waiting,
                maintenanceMode);
    }
}
