package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import jakarta.enterprise.context.ApplicationScoped;

import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.Problem;
import net.raumzeitfalle.repackage.wix.FileLayout.StoredFile;

/**
 * Removes debug information from programs that were built with MinGW.
 * <p>
 * strip does not care about signatures and appended data: it removes both and reports success. It also changes the
 * protection of some sections. So this only touches files for which it is safe, repairs the result and compares it with
 * the original.
 */
@ApplicationScoped
class SymbolStripper {

    /** The normal one can usually handle Windows programs as well. */
    private static final List<String> TOOLS = List.of("x86_64-w64-mingw32-strip", "strip");
    /** The object identifier of "certificate trust list" (1.3.6.1.4.1.311.10.1), the content of a security catalog. */
    private static final String CATALOG = "\u002B\u0006\u0001\u0004\u0001\u0082\u0037\n\u0001";
    private static final int CATALOG_HEADER = 128;

    private final PackagingConfig settings;

    SymbolStripper(PackagingConfig settings) {
        this.settings = settings;
    }

    private Optional<String> tool() {
        return settings.strip().or(() -> TOOLS.stream().filter(tool -> MsiTools.locate(tool).isPresent()).findFirst());
    }

    Optional<Problem> problem(InstallerConfig config) {
        if (!config.packaging().stripDebug() || tool().isPresent()) {
            return Optional.empty();
        }
        return Optional.of(new Problem("packaging.stripDebug",
                "strip is not installed. It is part of the package binutils"));
    }

    /** @param reason why the file was not changed, or null */
    private record Outcome(StoredFile file, long saved, String reason) {
    }

    /**
     * @param files the unpacked files
     * @param directory where they are
     * @param temporary a directory in the same file system
     * @return the files with their new sizes
     */
    Unpacker.Result strip(Unpacker.Result files, Path directory, Path temporary, JobLog log)
            throws IOException, PackagingException, InterruptedException {
        String tool = tool().orElseThrow(() -> new PackagingException("strip is not installed"));
        Map<String, List<String>> paths = paths(files);
        Set<String> catalogDirectories = catalogDirectories(paths, directory);
        Files.createDirectories(temporary);
        List<Callable<Outcome>> tasks = new ArrayList<>();
        for (StoredFile file : files.stored()) {
            Path result = temporary.resolve(Integer.toString(tasks.size()));
            String path = file.file().path();
            if (paths.get(path).stream().anyMatch(SymbolStripper::isProgram)) {
                String protection = protection(path, paths.get(path), catalogDirectories);
                tasks.add(() -> strip(tool, file, protection, directory.resolve(path), result));
            } else {
                tasks.add(() -> new Outcome(file, 0, null));
            }
        }
        log.info("Removing debug information with " + tool + " --strip-debug");
        List<Outcome> outcomes = run(tasks);

        for (Outcome outcome : outcomes) {
            if (outcome.reason() != null) {
                log.info("Not changed: " + outcome.file().file().path() + " " + outcome.reason());
            }
        }
        List<Outcome> changed = outcomes.stream().filter(outcome -> outcome.saved() > 0).toList();
        log.info(String.format(Locale.ENGLISH, "Removed debug information from %,d programs, this saves %,d MB",
                changed.size(), changed.stream().mapToLong(Outcome::saved).sum() / 1_000_000));
        return new Unpacker.Result(outcomes.stream().map(Outcome::file).toList(), files.originals(),
                files.savedBytes(), files.symbolFiles());
    }

    private static List<Outcome> run(List<Callable<Outcome>> tasks)
            throws IOException, PackagingException, InterruptedException {
        List<Outcome> outcomes = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors())) {
            for (Future<Outcome> future : executor.invokeAll(tasks)) {
                outcomes.add(future.get());
            }
        } catch (ExecutionException e) {
            switch (e.getCause()) {
                case IOException cause -> throw cause;
                case PackagingException cause -> throw cause;
                default -> throw new IllegalStateException(e.getCause());
            }
        }
        return outcomes;
    }

    /** For each stored file all paths where it gets installed. */
    private static Map<String, List<String>> paths(Unpacker.Result files) {
        Map<String, List<String>> result = new HashMap<>();
        files.stored().forEach(file -> result.put(file.file().path(), new ArrayList<>(List.of(file.file().path()))));
        files.originals().forEach((path, original) -> result.get(original.path()).add(path));
        return result;
    }

    private static boolean isProgram(String path) {
        String name = path.toLowerCase(Locale.ROOT);
        return name.endsWith(".exe") || name.endsWith(".dll");
    }

    /**
     * Identical files are stored once, so all of them change or none.
     *
     * @return why a stored file must not be changed, or null
     */
    private static String protection(String stored, List<String> paths, Set<String> catalogDirectories) {
        for (String path : paths) {
            String name = path.equals(stored) ? "it" : "the identical file " + path;
            if (!isProgram(path)) {
                return "because " + name + " is not an .exe or .dll file";
            }
            String directory = directory(path);
            if (catalogDirectories.stream().anyMatch(catalog -> catalog.isEmpty() || directory.equals(catalog)
                    || directory.startsWith(catalog + "/"))) {
                return "because " + name + " may be signed by a security catalog";
            }
        }
        return null;
    }

    private static String directory(String path) {
        return path.substring(0, Math.max(path.lastIndexOf('/'), 0)).toLowerCase(Locale.ROOT);
    }

    /**
     * A security catalog contains the signatures of other files, for example in driver packages. These files do not show
     * that they are signed, so all programs in the directory of a catalog and below are left alone.
     */
    private static Set<String> catalogDirectories(Map<String, List<String>> paths, Path directory)
            throws IOException {
        Set<String> result = new HashSet<>();
        for (var file : paths.entrySet()) {
            List<String> catalogs = file.getValue().stream()
                    .filter(path -> path.toLowerCase(Locale.ROOT).endsWith(".cat")).toList();
            if (!catalogs.isEmpty() && isCatalog(directory.resolve(file.getKey()))) {
                catalogs.forEach(path -> result.add(directory(path)));
            }
        }
        return result;
    }

    private static boolean isCatalog(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return new String(in.readNBytes(CATALOG_HEADER), StandardCharsets.ISO_8859_1).contains(CATALOG);
        }
    }

    /** @param protection why the file must not be changed, or null */
    private Outcome strip(String tool, StoredFile file, String protection, Path path, Path result)
            throws IOException, PackagingException, InterruptedException {
        Optional<PeFile> program = PeFile.open(path);
        if (program.isEmpty()) {
            return new Outcome(file, 0, null);
        }
        try (PeFile original = program.get()) {
            if (!original.hasDebugInfo() || !original.isLinkedByGnuOrLlvm()) {
                return new Outcome(file, 0, null);
            }
            if (original.isSigned()) {
                return new Outcome(file, 0, "is signed");
            }
            if (protection != null) {
                return new Outcome(file, 0, protection);
            }
            if (original.hasAppendedData()) {
                return new Outcome(file, 0, "contains additional data after the program");
            }
            List<String> errors = new ArrayList<>();
            // strip would replace the time in the header by the current one, or by this if it is set.
            int exitCode = ToolRunner.run(
                    List.of(tool, "--strip-debug", "-o", result.toString(), path.toString()), result.getParent(),
                    Map.of("SOURCE_DATE_EPOCH", Long.toString(original.timestamp())), settings.toolTimeout(),
                    line -> { }, errors::add);
            if (exitCode != 0 || !Files.exists(result)) {
                return new Outcome(file, 0, "because strip failed: " + String.join(" ", errors));
            }
            if (!repairAndCompare(original, result)) {
                return new Outcome(file, 0, "because the result of strip is not the same program");
            }
        } catch (IndexOutOfBoundsException e) {
            return new Outcome(file, 0, "because it is damaged");
        }
        long size = Files.size(result);
        if (size >= file.size()) {
            return new Outcome(file, 0, null);
        }
        Files.move(result, path, StandardCopyOption.REPLACE_EXISTING);
        return new Outcome(new StoredFile(file.file(), size, packedSize(path)), file.size() - size, null);
    }

    private static boolean repairAndCompare(PeFile original, Path result) throws IOException {
        Optional<PeFile> update = PeFile.openForUpdate(result);
        if (update.isPresent()) {
            try (PeFile program = update.get()) {
                program.copySectionFlags(original);
            }
        }
        Optional<PeFile> stripped = PeFile.open(result);
        if (stripped.isEmpty()) {
            return false;
        }
        try (PeFile program = stripped.get()) {
            return original.isSameWithoutDebugInfo(program);
        }
    }

    private static long packedSize(Path file) throws IOException, InterruptedException {
        Deflater deflater = new Deflater();
        try (InputStream in = Files.newInputStream(file);
                DeflaterOutputStream out = new DeflaterOutputStream(OutputStream.nullOutputStream(), deflater)) {
            Interruptible.copy(in, out);
            out.finish();
            return deflater.getBytesWritten();
        } finally {
            deflater.end();
        }
    }
}
