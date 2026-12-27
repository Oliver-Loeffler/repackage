package net.raumzeitfalle.repackage.config;

import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Everything the user enters in the front end. A saved configuration is this structure as JSON, see
 * {@link FileNames#configuration} for its name.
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
        List<Shortcut> shortcuts,
        List<EnvironmentVariable> environment,
        List<ExtraItem> extras,
        Dialogs dialogs,
        Packaging packaging,
        Zip zip) {

    public InstallerConfig {
        name = trim(name);
        manufacturer = trim(manufacturer);
        version = trim(version);
        upgradeCode = trim(upgradeCode).replaceAll("[{}]", "").toUpperCase();
        arch = arch == null ? Arch.X64 : arch;
        subdirectory = trim(subdirectory);
        startMenuFolder = trim(startMenuFolder);
        shortcuts = copy(shortcuts);
        environment = copy(environment);
        extras = copy(extras);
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
     * @param target path inside the installation directory, or the address for {@link ShortcutType#URL}
     * @param iconPath path of an icon or image inside the installation directory
     * @param iconUpload an uploaded icon or image, takes precedence over {@code iconPath}
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Shortcut(String name, ShortcutType type, String target, String arguments, String description,
            String iconPath, Upload iconUpload) {
        public Shortcut {
            name = trim(name);
            type = type == null ? ShortcutType.FILE : type;
            target = trim(target);
            arguments = trim(arguments);
            description = trim(description);
            iconPath = trim(iconPath);
        }

        /** Whether the file at {@link #iconPath} can be used directly. Images have to be converted. */
        public boolean usesIcoFile() {
            return iconPath.toLowerCase(Locale.ROOT).endsWith(".ico");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EnvironmentVariable(String name, String value, EnvironmentMode mode) {
        public EnvironmentVariable {
            name = trim(name);
            value = value == null ? "" : value;
            mode = mode == null ? EnvironmentMode.SET : mode;
        }
    }

    /** A file, or an empty directory, that is added to the contents of the ZIP or replaces a file in it. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExtraItem(String path, boolean directory, long size, Upload upload) {
        public ExtraItem {
            path = trim(path);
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

    /** Reference to an uploaded file: {@code key} is the name of the part in the multipart request. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Upload(String key, String fileName) {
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

    public InstallerConfig withZipEntries(List<ZipItem> entries) {
        return new InstallerConfig(name, manufacturer, version, upgradeCode, scope, arch, userLocation, subdirectory,
                startMenuFolder, shortcuts, environment, extras, dialogs, packaging,
                new Zip(zip.fileName(), zip.stripRoot(), entries));
    }

    public boolean perMachine() {
        return scope == Scope.PER_MACHINE;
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
