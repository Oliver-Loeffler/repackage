package net.raumzeitfalle.repackage.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Everything the user enters in the front end. A saved configuration is this structure as JSON, see
 * {@link FileNames#configuration} for its name. The icon in it is the one of the application, which Windows shows in the
 * list of the installed ones.
 *
 * @param fileName the name for the MSI without its extension; if it is empty, {@link FileNames#installer} creates one
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InstallerConfig(
        String name,
        String manufacturer,
        String version,
        String upgradeCode,
        Scope scope,
        Arch arch,
        UserLocation userLocation,
        String subdirectory,
        String startMenuFolder,
        String fileName,
        String iconPath,
        Upload iconUpload,
        List<Shortcut> shortcuts,
        List<EnvironmentVariable> environment,
        List<ExtraItem> extras,
        List<Font> fonts,
        List<Execution> executions,
        List<Cleanup> cleanup,
        List<Feature> features,
        List<FeatureFolder> featureFolders,
        Dialogs dialogs,
        Packaging packaging,
        Zip zip) implements IconChoice {

    public InstallerConfig {
        name = trim(name);
        manufacturer = trim(manufacturer);
        version = trim(version);
        upgradeCode = trim(upgradeCode).replaceAll("[{}]", "").toUpperCase();
        arch = arch == null ? Arch.X64 : arch;
        subdirectory = trim(subdirectory);
        startMenuFolder = trim(startMenuFolder);
        fileName = trim(trim(fileName).replaceFirst("(?i)\\.msi$", ""));
        iconPath = trim(iconPath);
        shortcuts = copy(shortcuts);
        environment = copy(environment);
        extras = copy(extras);
        fonts = copy(fonts);
        executions = copy(executions);
        cleanup = copy(cleanup);
        features = copy(features);
        featureFolders = copy(featureFolders);
        dialogs = dialogs == null ? new Dialogs(false, false, null, null, "", null) : dialogs;
        packaging = packaging == null ? new Packaging(null, null, false, false) : packaging;
        zip = zip == null ? new Zip("", false, List.of()) : zip;
    }

    public enum Scope {
        PER_USER, PER_MACHINE
    }

    /** Packages are 64-bit unless the user decides otherwise. */
    public enum Arch {
        X64, X86
    }

    public enum UserLocation {
        LOCAL, ROAMING
    }

    public enum ShortcutType {
        FILE, URL
    }

    public enum EnvironmentMode {
        SET, APPEND, PREPEND
    }

    /**
     * A part of the package that the user can leave out. The other records refer to it with its ID, and those with an empty
     * one are always installed.
     *
     * @param id identifies the feature in the MSI. Upgrades use it to find out what the user has selected, so it has to stay
     *        the same, even if the name changes
     * @param selected whether it is installed if the user does not decide
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Feature(String id, String name, String description, boolean selected) {
        public Feature {
            id = trim(id);
            name = trim(name);
            description = trim(description);
        }
    }

    /**
     * Assigns everything in a folder of the ZIP file to a feature, except for subfolders with their own entries.
     *
     * @param path the folder as it is installed
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FeatureFolder(String path, String feature) {
        public FeatureFolder {
            path = trim(path);
            feature = trim(feature);
        }
    }

    /** @param target path inside the installation directory, or the address for {@link ShortcutType#URL} */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Shortcut(String name, ShortcutType type, String target, String arguments, String description,
            String iconPath, Upload iconUpload, String feature) implements IconChoice {
        public Shortcut {
            name = trim(name);
            type = type == null ? ShortcutType.FILE : type;
            target = trim(target);
            arguments = trim(arguments);
            description = trim(description);
            iconPath = trim(iconPath);
            feature = trim(feature);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EnvironmentVariable(String name, String value, EnvironmentMode mode, String feature) {
        public EnvironmentVariable {
            name = trim(name);
            value = value == null ? "" : value;
            mode = mode == null ? EnvironmentMode.SET : mode;
            feature = trim(feature);
        }
    }

    /** A file, or an empty directory, that is added to the contents of the ZIP or replaces a file in it. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExtraItem(String path, boolean directory, long size, Upload upload, String feature) {
        public ExtraItem {
            path = trim(path);
            feature = trim(feature);
        }
    }

    /** A TrueType font that is installed in Windows, so that all programs can use it. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Font(String fileName, long size, Upload upload, String feature) {
        public Font {
            fileName = trim(fileName);
            feature = trim(feature);
        }
    }

    public enum FailureMode {
        /** Undo the installation. */
        CANCEL,
        CONTINUE
    }

    /**
     * A directory that an uninstall removes with everything in it, also with files that are not part of the package.
     *
     * @param directory a path below the installation directory, with or without [INSTALLDIR] before it; only [INSTALLDIR]
     *        means the installation directory itself
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Cleanup(String directory) {
        private static final String PREFIX = "(?i)^\\[INSTALLDIR][/\\\\]*";

        public Cleanup {
            directory = trim(directory);
        }

        /** The path below the installation directory, which is empty for the installation directory itself. */
        public String path() {
            return directory.replaceFirst(PREFIX, "");
        }

        public boolean everything() {
            return !directory.isEmpty() && path().isEmpty();
        }
    }

    /**
     * A program that runs at the end of the installation.
     *
     * @param program path inside the installation directory, which is also the working directory
     * @param onFailure what happens if the program ends with an exit code other than 0
     * @param repair whether it also runs when the installation is repaired
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Execution(String program, String arguments, FailureMode onFailure, boolean repair, String feature) {
        public Execution {
            program = trim(program);
            arguments = trim(arguments);
            onFailure = onFailure == null ? FailureMode.CANCEL : onFailure;
            feature = trim(feature);
        }
    }

    /**
     * @param wizard whether the MSI shows dialogs at all; without them Windows only shows a progress bar
     * @param directoryChoice whether the user can change the installation directory in the wizard
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Dialogs(boolean wizard, boolean directoryChoice, Upload banner, Upload background, String licenseText,
            Upload licenseFile) {
        public Dialogs {
            licenseText = licenseText == null ? "" : licenseText;
        }

        public boolean hasLicense() {
            return wizard && (licenseFile != null || !licenseText.isBlank());
        }

        public boolean choosesDirectory() {
            return wizard && directoryChoice;
        }
    }

    public enum Duplicates {
        /** Like {@link #ONCE} for large packages, otherwise like {@link #EACH}. */
        AUTO,
        /** Files with the same content are stored once, and Windows creates the copies. */
        ONCE,
        EACH
    }

    public enum Cabinets {
        /** In the MSI, unless that would get too large. */
        AUTO,
        EMBEDDED,
        /** As files that have to be in the same directory as the MSI. */
        SEPARATE
    }

    /**
     * What is done with the files, and how they are stored.
     *
     * @param removePdb whether to leave out the debug symbols of MSVC, which are separate files
     * @param stripDebug whether to remove the debug information in programs that were built with MinGW
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Packaging(Duplicates duplicates, Cabinets cabinets, boolean removePdb, boolean stripDebug) {
        public Packaging {
            duplicates = duplicates == null ? Duplicates.ONCE : duplicates;
            cabinets = cabinets == null ? Cabinets.AUTO : cabinets;
        }
    }

    /**
     * Reference to an uploaded file.
     *
     * @param key the name of the part in the multipart request
     * @param content the file itself with the encoding Base64. Only a saved configuration has it, and only for the
     *        {@link InstallerConfig#images}. Otherwise it is null
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Upload(String key, String fileName, @JsonInclude(JsonInclude.Include.NON_NULL) String content) {
        public Upload(String key, String fileName) {
            this(key, fileName, null);
        }

        private static Upload withContent(Upload upload, Map<String, String> contents) {
            return upload == null || !contents.containsKey(upload.key) ? upload
                    : new Upload(upload.key, upload.fileName, contents.get(upload.key));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Zip(String fileName, boolean stripRoot, List<ZipItem> entries) {
        public Zip {
            fileName = trim(fileName);
            entries = copy(entries);
        }
    }

    /** Directories end with a slash, as they do in the ZIP. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ZipItem(String path, long size) {
    }

    /**
     * A place where an icon can be selected.
     *
     * @param field the field of the front end
     * @param name a unique name for files that belong to it
     */
    public record IconField(String field, String name, IconChoice choice) {
    }

    /** All places where an icon can be selected, whether there is one or not. The first one is the application. */
    public List<IconField> iconFields() {
        List<IconField> fields = new ArrayList<>();
        fields.add(new IconField("iconPath", "application", this));
        for (int i = 0; i < shortcuts.size(); i++) {
            fields.add(new IconField("shortcuts[" + i + "].iconPath", "shortcut-" + i, shortcuts.get(i)));
        }
        return fields;
    }

    /**
     * A place where a feature can be selected.
     *
     * @param field the field of the front end
     * @param feature the ID of the selected one, or an empty text
     */
    public record FeatureField(String field, String feature) {
    }

    /** All places where a feature can be selected, whether there is one or not. */
    public List<FeatureField> featureFields() {
        List<FeatureField> fields = new ArrayList<>();
        addFeatureFields(fields, "shortcuts", shortcuts, Shortcut::feature);
        addFeatureFields(fields, "environment", environment, EnvironmentVariable::feature);
        addFeatureFields(fields, "extras", extras, ExtraItem::feature);
        addFeatureFields(fields, "fonts", fonts, Font::feature);
        addFeatureFields(fields, "executions", executions, Execution::feature);
        addFeatureFields(fields, "featureFolders", featureFolders, FeatureFolder::feature);
        return fields;
    }

    private static <T> void addFeatureFields(List<FeatureField> fields, String list, List<T> items,
            Function<T, String> feature) {
        for (int i = 0; i < items.size(); i++) {
            fields.add(new FeatureField(list + "[" + i + "].feature", feature.apply(items.get(i))));
        }
    }

    public InstallerConfig withZipEntries(List<ZipItem> entries) {
        return new InstallerConfig(name, manufacturer, version, upgradeCode, scope, arch, userLocation, subdirectory,
                startMenuFolder, fileName, iconPath, iconUpload, shortcuts, environment, extras, fonts, executions, cleanup,
                features, featureFolders, dialogs, packaging, new Zip(zip.fileName(), zip.stripRoot(), entries));
    }

    /**
     * The uploaded icons and the uploaded images for the dialogs. They are small and belong to the settings, so a saved
     * configuration contains them, unlike all other files.
     */
    public List<Upload> images() {
        return Stream.concat(iconFields().stream().map(field -> field.choice().iconUpload()),
                Stream.of(dialogs.banner(), dialogs.background())).filter(Objects::nonNull).toList();
    }

    /** @param contents the {@link Upload#content} of the {@link #images} by the {@link Upload#key} */
    public InstallerConfig withImages(Map<String, String> contents) {
        List<Shortcut> shortcutsWithIcons = shortcuts.stream()
                .map(s -> new Shortcut(s.name(), s.type(), s.target(), s.arguments(), s.description(), s.iconPath(),
                        Upload.withContent(s.iconUpload(), contents), s.feature()))
                .toList();
        Dialogs dialogsWithImages = new Dialogs(dialogs.wizard(), dialogs.directoryChoice(),
                Upload.withContent(dialogs.banner(), contents), Upload.withContent(dialogs.background(), contents),
                dialogs.licenseText(), dialogs.licenseFile());
        return new InstallerConfig(name, manufacturer, version, upgradeCode, scope, arch, userLocation, subdirectory,
                startMenuFolder, fileName, iconPath, Upload.withContent(iconUpload, contents), shortcutsWithIcons,
                environment, extras, fonts, executions, cleanup, features, featureFolders, dialogsWithImages, packaging, zip);
    }

    public boolean perMachine() {
        return scope == Scope.PER_MACHINE;
    }

    /** Whether the wizard has a page to select the features. */
    public boolean choosesFeatures() {
        return dialogs.wizard() && !features.isEmpty();
    }

    /**
     * Whether Windows Installer registers the fonts itself, with a table that lists them. It can only do that for all users.
     * Otherwise the MSI has to write to the registry.
     */
    public boolean usesFontTable() {
        return perMachine() && !fonts.isEmpty();
    }

    public String effectiveSubdirectory() {
        return subdirectory.isEmpty() ? name : subdirectory;
    }

    public String effectiveStartMenuFolder() {
        return startMenuFolder.isEmpty() ? name : startMenuFolder;
    }

    private static String trim(String value) {
        return value == null ? "" : value.strip();
    }

    private static <T> List<T> copy(List<T> list) {
        return list == null ? List.of() : List.copyOf(list);
    }
}
