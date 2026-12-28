package net.raumzeitfalle.repackage.config;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import net.raumzeitfalle.repackage.config.InstallerConfig.ExtraItem;
import net.raumzeitfalle.repackage.config.InstallerConfig.Font;
import net.raumzeitfalle.repackage.config.InstallerConfig.Shortcut;
import net.raumzeitfalle.repackage.config.InstallerConfig.ShortcutType;
import net.raumzeitfalle.repackage.config.InstallerConfig.ZipItem;

/**
 * The files and directories below the installation directory: the contents of the ZIP, overlaid with the extra files, plus
 * one .url file for each web link. The fonts for Windows are separate, because they are installed somewhere else. Paths are compared like Windows does, ignoring case.
 */
public final class Payload {

    /** The format of cabinets does not allow larger files. */
    public static final long MAX_FILE_SIZE = 0x7FFF8000L;

    private static final String LINK_DIRECTORY = "Links";

    /** Where the content of a file comes from. */
    public sealed interface Source {
        record FromZip(String entryName) implements Source {
        }

        record FromUpload(String key) implements Source {
        }

        record Generated(byte[] content) implements Source {
        }
    }

    /** @param feature the ID of the feature that installs the file, or an empty text if it is always installed */
    public record PayloadFile(String path, long size, Source source, String feature) {
        public String name() {
            return path.substring(path.lastIndexOf('/') + 1);
        }

        public String directory() {
            return parent(path);
        }
    }

    /**
     * @param features those that install something in this directory or below it, with an empty text for what is always
     *        installed
     * @param createdBy the one of them that has to create the directory, because none of its files does that; null if this
     *        is not necessary
     */
    public record PayloadDirectory(String path, Set<String> features, String createdBy) {
    }

    private final TreeMap<String, PayloadFile> files = new TreeMap<>();
    private final TreeMap<String, String> directories = new TreeMap<>();
    /** The features of the folders in the ZIP file that are assigned to one. */
    private final Map<String, String> zipFeatures = new HashMap<>();
    private final Set<String> zipDirectories = new HashSet<>();
    /** The features of the additional directories. */
    private final Map<String, String> extraDirectories = new HashMap<>();
    private final TreeMap<String, PayloadFile> fonts = new TreeMap<>();
    private final List<Problem> problems = new ArrayList<>();

    private Payload() {
    }

    /** Items that cannot be installed are left out and reported by {@link #problems()}. */
    public static Payload of(InstallerConfig config) {
        Payload payload = new Payload();
        config.featureFolders().forEach(
                folder -> payload.zipFeatures.put(key(WindowsPath.normalize(folder.path())), folder.feature()));
        payload.addZip(config.zip().entries(), config.zip().stripRoot());
        payload.addExtras(config.extras());
        payload.addFonts(config.fonts());
        payload.addLinks(config.shortcuts());
        payload.checkConflicts();
        payload.checkFileSizes();
        return payload;
    }

    /** The same payload without some of its files. Their directories stay. */
    public Payload without(Collection<String> paths) {
        Payload payload = new Payload();
        payload.files.putAll(files);
        payload.directories.putAll(directories);
        payload.zipFeatures.putAll(zipFeatures);
        payload.zipDirectories.addAll(zipDirectories);
        payload.extraDirectories.putAll(extraDirectories);
        payload.fonts.putAll(fonts);
        payload.problems.addAll(problems);
        paths.forEach(path -> payload.files.remove(key(path)));
        return payload;
    }

    /** The .url file that is installed for a web link. */
    public static String linkPath(Shortcut shortcut) {
        return LINK_DIRECTORY + "/" + shortcut.name() + ".url";
    }

    public Collection<PayloadFile> files() {
        return files.values();
    }

    /** The fonts for Windows. They are not in the installation directory, so their path is only a file name. */
    public Collection<PayloadFile> fonts() {
        return fonts.values();
    }

    public boolean isEmpty() {
        return files.isEmpty() && fonts.isEmpty();
    }

    public Optional<PayloadFile> file(String path) {
        return Optional.ofNullable(files.get(key(WindowsPath.normalize(path))));
    }

    /** All directories including the implicit ones, parents first. */
    public List<PayloadDirectory> directories() {
        Map<String, Set<String>> features = new HashMap<>();
        files.values().forEach(file -> addFeature(features, file.directory(), file.feature()));
        List<PayloadDirectory> result = new ArrayList<>();
        for (var directory : directories.descendingMap().entrySet()) { // subdirectories first
            String key = directory.getKey();
            Set<String> contents = features.computeIfAbsent(key, k -> new TreeSet<>());
            String feature = extraDirectories.getOrDefault(key, zipFeature(key));
            // An additional directory must also exist if its contents belong to other features that are not installed.
            boolean create = contents.isEmpty()
                    || extraDirectories.containsKey(key) && !contents.contains("") && !contents.contains(feature);
            if (create) {
                addFeature(features, key, feature);
            }
            result.add(new PayloadDirectory(directory.getValue(), contents, create ? feature : null));
        }
        return result.reversed();
    }

    private static void addFeature(Map<String, Set<String>> features, String directory, String feature) {
        for (String path = key(directory); !path.isEmpty(); path = parent(path)) {
            if (!features.computeIfAbsent(path, p -> new TreeSet<>()).add(feature)) {
                return; // then the directories above have it as well
            }
        }
    }

    /** Whether the ZIP file has this folder, or files in it. */
    public boolean hasZipDirectory(String path) {
        return zipDirectories.contains(key(WindowsPath.normalize(path)));
    }

    /** The feature of a directory from the ZIP file. The entry for the nearest directory counts. */
    private String zipFeature(String directory) {
        for (String path = key(directory); !path.isEmpty(); path = parent(path)) {
            String feature = zipFeatures.get(path);
            if (feature != null) {
                return feature;
            }
        }
        return "";
    }

    public List<Problem> problems() {
        return List.copyOf(problems);
    }

    public long totalSize() {
        return Stream.concat(files.values().stream(), fonts.values().stream()).mapToLong(PayloadFile::size).sum();
    }

    /** The top-level directory if everything in the ZIP is inside of it. */
    static Optional<String> commonRoot(List<ZipItem> entries) {
        String root = null;
        for (ZipItem entry : entries) {
            List<String> segments = WindowsPath.segments(entry.path());
            if (segments.isEmpty()) {
                continue;
            }
            boolean topLevelFile = segments.size() == 1 && !isDirectory(entry);
            if (topLevelFile || root != null && !root.equals(segments.getFirst())) {
                return Optional.empty();
            }
            root = segments.getFirst();
        }
        return Optional.ofNullable(root);
    }

    private static boolean isDirectory(ZipItem entry) {
        return entry.path().endsWith("/") || entry.path().endsWith("\\");
    }

    private void addZip(List<ZipItem> entries, boolean stripRoot) {
        int skip = stripRoot && commonRoot(entries).isPresent() ? 1 : 0;
        for (ZipItem entry : entries) {
            List<String> segments = WindowsPath.segments(entry.path());
            if (segments.size() <= skip) {
                continue;
            }
            String path = String.join("/", segments.subList(skip, segments.size()));
            Optional<String> problem = WindowsPath.problemWithPath(path);
            if (problem.isPresent()) {
                problems.add(new Problem("zip", "\"" + entry.path() + "\" cannot be installed: " + problem.get()));
            } else if (isDirectory(entry)) {
                addDirectory(path);
            } else {
                PayloadFile previous = addFile(new PayloadFile(path, entry.size(), new Source.FromZip(entry.path()),
                        zipFeature(parent(path))));
                if (previous != null) {
                    problems.add(new Problem("zip", "\"" + previous.path() + "\" and \"" + path
                            + "\" are the same file on Windows"));
                }
            }
        }
        zipDirectories.addAll(directories.keySet());
    }

    private void addExtras(List<ExtraItem> extras) {
        for (int i = 0; i < extras.size(); i++) {
            ExtraItem extra = extras.get(i);
            Optional<String> problem = WindowsPath.problemWithPath(extra.path());
            if (problem.isPresent()) {
                problems.add(new Problem("extras[" + i + "].path", problem.get()));
                continue;
            }
            String path = WindowsPath.normalize(extra.path());
            if (extra.directory()) {
                addDirectory(path);
                extraDirectories.put(key(path), extra.feature());
                continue;
            }
            String uploadKey = extra.upload() == null ? "" : extra.upload().key();
            PayloadFile previous = addFile(
                    new PayloadFile(path, extra.size(), new Source.FromUpload(uploadKey), extra.feature()));
            if (previous != null && previous.source() instanceof Source.FromUpload) {
                problems.add(new Problem("extras[" + i + "].path", "\"" + path + "\" is added more than once"));
            }
        }
    }

    private void addFonts(List<Font> fonts) {
        for (int i = 0; i < fonts.size(); i++) {
            Font font = fonts.get(i);
            String name = font.fileName();
            Optional<String> problem = WindowsPath.problemWithName(name);
            if (problem.isEmpty() && !key(name).endsWith(".ttf")) {
                problem = Optional.of("\"" + name + "\" must be a .ttf file");
            }
            String uploadKey = font.upload() == null ? "" : font.upload().key();
            if (problem.isEmpty() && this.fonts.putIfAbsent(key(name),
                    new PayloadFile(name, font.size(), new Source.FromUpload(uploadKey), font.feature())) != null) {
                problem = Optional.of("\"" + name + "\" is added more than once");
            }
            String field = "fonts[" + i + "]";
            problem.ifPresent(message -> problems.add(new Problem(field, message)));
        }
    }

    private void addLinks(List<Shortcut> shortcuts) {
        for (int i = 0; i < shortcuts.size(); i++) {
            Shortcut shortcut = shortcuts.get(i);
            if (shortcut.type() != ShortcutType.URL || WindowsPath.problemWithName(shortcut.name()).isPresent()) {
                continue;
            }
            byte[] content = ("[InternetShortcut]\r\nURL=" + asciiUrl(shortcut.target()) + "\r\n")
                    .getBytes(StandardCharsets.UTF_8);
            if (addFile(new PayloadFile(linkPath(shortcut), content.length, new Source.Generated(content),
                    shortcut.feature())) != null) {
                problems.add(new Problem("shortcuts[" + i + "].name",
                        "the file \"" + linkPath(shortcut) + "\" for this link already exists"));
            }
        }
    }

    private static String asciiUrl(String url) {
        try {
            return URI.create(url).toASCIIString();
        } catch (IllegalArgumentException e) {
            return ""; // reported by the ConfigValidator
        }
    }

    private void checkConflicts() {
        for (var entry : files.entrySet()) {
            if (directories.containsKey(entry.getKey())) {
                problems.add(new Problem(fieldOf(entry.getValue()),
                        "\"" + entry.getValue().path() + "\" is both a file and a directory"));
            }
        }
    }

    private void checkFileSizes() {
        for (PayloadFile file : files.values()) {
            if (file.size() > MAX_FILE_SIZE) {
                problems.add(new Problem(fieldOf(file), "\"" + file.path()
                        + "\" is larger than 2 GB, an installer cannot contain such a file"));
            }
        }
    }

    private static String fieldOf(PayloadFile file) {
        return file.source() instanceof Source.FromUpload ? "extras" : "zip";
    }

    private PayloadFile addFile(PayloadFile file) {
        if (!file.directory().isEmpty()) {
            addDirectory(file.directory());
        }
        return files.put(key(file.path()), file);
    }

    private void addDirectory(String path) {
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            directories.putIfAbsent(key(path.substring(0, slash)), path.substring(0, slash));
        }
        directories.putIfAbsent(key(path), path);
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    static String key(String path) {
        return path.toLowerCase(Locale.ROOT);
    }
}
