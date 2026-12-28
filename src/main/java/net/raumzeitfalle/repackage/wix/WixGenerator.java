package net.raumzeitfalle.repackage.wix;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Gatherers;
import java.util.stream.IntStream;

import jakarta.enterprise.context.ApplicationScoped;

import net.raumzeitfalle.repackage.config.FormattedText;
import net.raumzeitfalle.repackage.config.IconChoice;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.EnvironmentMode;
import net.raumzeitfalle.repackage.config.InstallerConfig.EnvironmentVariable;
import net.raumzeitfalle.repackage.config.InstallerConfig.FailureMode;
import net.raumzeitfalle.repackage.config.InstallerConfig.IconField;
import net.raumzeitfalle.repackage.config.InstallerConfig.ShortcutType;
import net.raumzeitfalle.repackage.config.InstallerConfig.UserLocation;
import net.raumzeitfalle.repackage.config.Payload;
import net.raumzeitfalle.repackage.config.Payload.PayloadFile;
import net.raumzeitfalle.repackage.config.WindowsPath;
import net.raumzeitfalle.repackage.wix.WixDocument.Cleanup;
import net.raumzeitfalle.repackage.wix.WixDocument.Component;
import net.raumzeitfalle.repackage.wix.WixDocument.Copy;
import net.raumzeitfalle.repackage.wix.WixDocument.Directory;
import net.raumzeitfalle.repackage.wix.WixDocument.Execution;
import net.raumzeitfalle.repackage.wix.WixDocument.File;
import net.raumzeitfalle.repackage.wix.WixDocument.Font;
import net.raumzeitfalle.repackage.wix.WixDocument.Icon;
import net.raumzeitfalle.repackage.wix.WixDocument.Media;
import net.raumzeitfalle.repackage.wix.WixDocument.Shortcut;
import net.raumzeitfalle.repackage.wix.WixDocument.Variable;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;

/** Creates the main.wxs. File names in it are relative to the directory of the main.wxs. */
@ApplicationScoped
public class WixGenerator {

    public static final String PAYLOAD_DIRECTORY = "payload";
    public static final String FONTS_DIRECTORY = "fonts";
    /** The table with the fonts of the MSI, which wixl cannot create. */
    public static final String FONT_TABLE = "Font.idt";
    /** Where Windows has the fonts for all users. */
    public static final String FONT_DIRECTORY = "FontsFolder";

    /** Windows allows 1600 components for each feature. */
    private static final int FEATURE_COMPONENTS = 1000;

    /** Between PublishProduct (6400) and InstallFinalize (6600), when the files and all settings are in place. */
    private static final int FIRST_EXECUTION = 6500;
    private static final int FIRST_CLEANUP = 6490;
    /** Not when the old version is removed during an upgrade, because the new one may need the files. */
    private static final String UNINSTALL = "REMOVE=\"ALL\" AND NOT UPGRADINGPRODUCTCODE";
    private static final String INSTALL_DIRECTORY = "INSTALLDIR";
    private static final String MENU_DIRECTORY = "MENUDIR";

    private final Template template;

    public WixGenerator(@Location("wix/main.xml") Template template) {
        this.template = template;
    }

    /** @param fontNames the names of the fonts by their files */
    public String generate(InstallerConfig config, Payload payload, FileLayout layout, Map<String, String> fontNames) {
        return template.data("wix", new Builder(config, payload, layout, fontNames).build()).render();
    }

    /** The contents of the {@link #FONT_TABLE}. Windows reads the names from the fonts if they are not in the table. */
    public static String fontTable(Payload payload) {
        return payload.fonts().stream().map(font -> fontId(font) + "\t\r\n")
                .collect(Collectors.joining("", "File_\tFontTitle\r\ns72\tS128\r\nFont\tFile_\r\n", ""));
    }

    private static String fontId(PayloadFile font) {
        return id("fnt", font.path());
    }

    /** Where an icon is expected if it was uploaded or created from an image. */
    public static String preparedIcon(IconField icon) {
        return "assets/" + icon.name() + ".ico";
    }

    /** The name of the custom action for one of the executions. */
    public static String executionId(int index) {
        return "Execution" + (index + 1);
    }

    /** Where the contents of a file are, which may be stored under the name of another one. */
    public static String payloadPath(PayloadFile file, FileLayout layout) {
        return PAYLOAD_DIRECTORY + "/" + layout.originalOf(file).orElse(file).path();
    }

    private final class Builder {

        private final InstallerConfig config;
        private final Payload payload;
        private final FileLayout layout;
        private final Map<String, String> fontNames;
        private final Map<String, Icon> icons = new LinkedHashMap<>();
        private final List<Directory> directories = new ArrayList<>();
        private final List<String> componentIds = new ArrayList<>();
        /** Makes the component GUIDs unique for the application and its location, but the same for each version. */
        private final String guidPrefix;

        Builder(InstallerConfig config, Payload payload, FileLayout layout, Map<String, String> fontNames) {
            this.config = config;
            this.payload = payload;
            this.layout = layout;
            this.fontNames = fontNames;
            this.guidPrefix = String.join("|", config.upgradeCode(), baseDirectory(),
                    WindowsPath.normalize(config.effectiveSubdirectory()).toLowerCase(Locale.ROOT));
        }

        WixDocument build() {
            // In the order of the fields: the first icon becomes the one of the application.
            List<String> iconIds = new ArrayList<>();
            config.iconFields().forEach(icon -> iconIds.add(iconId(icon)));
            addDirectoryPath(baseDirectory(), config.effectiveSubdirectory(), INSTALL_DIRECTORY,
                    installDirectoryComponents());
            addPayloadDirectories();
            if (!config.shortcuts().isEmpty()) {
                addDirectoryPath("ProgramMenuFolder", config.effectiveStartMenuFolder(), MENU_DIRECTORY,
                        List.of(menuComponent(iconIds.subList(1, iconIds.size()))));
            }
            createParentDirectories();
            directories.forEach(directory -> directory.components().forEach(c -> componentIds.add(c.id())));
            List<Font> fonts = fonts();
            fonts.forEach(font -> componentIds.add(font.componentId()));
            return new WixDocument(
                    config,
                    text(config.name()),
                    text(config.manufacturer()),
                    codepage(),
                    config.arch() == InstallerConfig.Arch.X64 ? "yes" : "no",
                    baseDirectory(),
                    text("Software\\" + registryName(config.manufacturer()) + "\\" + registryName(config.name())),
                    directories,
                    List.copyOf(icons.values()),
                    IntStream.rangeClosed(1, layout.cabinetCount())
                            .mapToObj(i -> new Media(i, FileLayout.cabinetName(i), layout.embedded() ? "yes" : "no"))
                            .toList(),
                    executions(),
                    cleanup(),
                    fonts,
                    split(componentIds, FEATURE_COMPONENTS));
        }

        private String baseDirectory() {
            if (config.perMachine()) {
                return config.arch() == InstallerConfig.Arch.X64 ? "ProgramFiles64Folder" : "ProgramFilesFolder";
            }
            return config.userLocation() == UserLocation.ROAMING ? "AppDataFolder" : "LocalAppDataFolder";
        }

        private void addDirectoryPath(String parentId, String path, String lastId, List<Component> components) {
            List<String> segments = WindowsPath.segments(path);
            String parent = parentId;
            StringBuilder key = new StringBuilder(parentId);
            for (int i = 0; i < segments.size(); i++) {
                boolean last = i == segments.size() - 1;
                key.append('/').append(segments.get(i));
                String id = last ? lastId : id("dir", key.toString());
                addDirectory(id, parent, segments.get(i), last ? components : List.of());
                parent = id;
            }
        }

        private void addPayloadDirectories() {
            Map<String, List<PayloadFile>> filesByDirectory = filesByDirectory();
            Set<String> parents = new HashSet<>();
            for (String path : payload.directories()) {
                if (path.contains("/")) {
                    parents.add(lower(path.substring(0, path.lastIndexOf('/'))));
                }
            }
            for (String path : payload.directories()) {
                int slash = path.lastIndexOf('/');
                List<Component> components = fileComponents(directoryId(path), path,
                        filesByDirectory.getOrDefault(lower(path), List.of()));
                if (components.isEmpty() && !parents.contains(lower(path))) {
                    components = List.of(emptyDirectoryComponent(path));
                }
                addDirectory(directoryId(path), slash < 0 ? INSTALL_DIRECTORY : directoryId(path.substring(0, slash)),
                        path.substring(slash + 1), components);
            }
        }

        /**
         * Windows Installer does not reliably remove directories that it created, in particular in the user profile. So
         * one of the components in each directory gets the task to remove it on uninstall, if it is empty then.
         */
        private void addDirectory(String id, String parentId, String name, List<Component> components) {
            List<Component> result = new ArrayList<>(components);
            if (result.isEmpty()) {
                result.add(registryComponent(id, false, List.of(), List.of()));
            }
            Component first = result.getFirst();
            result.set(0, first.withRemoveFolder("rm" + id));
            directories.add(new Directory(id, parentId, text(name), result));
        }

        /**
         * On uninstall, directories with the element CreateFolder are removed later than the others. Their parents need
         * it as well, otherwise these are not empty yet when they should be removed, and stay.
         */
        private void createParentDirectories() {
            Set<String> parents = new HashSet<>();
            for (int i = directories.size() - 1; i >= 0; i--) { // parents are listed first
                Directory directory = directories.get(i);
                List<Component> components = new ArrayList<>(directory.components());
                if (parents.contains(directory.id())) {
                    components.set(0, components.getFirst().withCreateFolder());
                    directories.set(i, new Directory(directory.id(), directory.parentId(), directory.name(), components));
                }
                if (components.stream().anyMatch(Component::createFolder)) {
                    parents.add(directory.parentId());
                }
            }
        }

        private List<Component> installDirectoryComponents() {
            List<Component> components = new ArrayList<>(
                    fileComponents(INSTALL_DIRECTORY, "", filesByDirectory().getOrDefault("", List.of())));
            if (!config.environment().isEmpty()) {
                List<Variable> variables = new ArrayList<>();
                for (EnvironmentVariable variable : config.environment()) {
                    variables.add(new Variable(id("env", variable.name()), text(variable.name()),
                            text(FormattedText.escape(variable.value())), part(variable.mode())));
                }
                components.add(registryComponent("Environment", false, List.of(), variables));
            }
            if (config.dialogs().choosesDirectory() || !config.cleanup().isEmpty()) {
                // An upgrade, a repair and an uninstall have to find the directory again.
                Component location = registryComponent("InstallDir", false, List.of(), List.of());
                components.add(new Component(location.id(), location.guid(), null, location.registryRoot(),
                        "[INSTALLDIR]", false, List.of(), List.of(), List.of(), List.of()));
            }
            return components;
        }

        private Map<String, List<PayloadFile>> filesByDirectory() {
            return payload.files().stream().collect(Collectors.groupingBy(file -> lower(file.directory())));
        }

        private List<Component> fileComponents(String directoryId, String path, List<PayloadFile> files) {
            if (files.isEmpty()) {
                return List.of();
            }
            if (!layout.componentPerDirectory()) {
                return files.stream().map(file -> fileComponent(id("cmp", file.path()),
                        "file:" + lower(file.path()), List.of(file(file)), List.of())).toList();
            }
            List<File> stored = new ArrayList<>();
            List<Copy> copies = new ArrayList<>();
            for (PayloadFile file : files) {
                layout.originalOf(file).ifPresentOrElse(
                        original -> copies.add(new Copy(id("cpy", file.path()), fileId(original), directoryId,
                                text(file.name()))),
                        () -> stored.add(file(file)));
            }
            if (stored.isEmpty()) {
                // A copy cannot identify a component.
                return List.of(registryComponent(directoryId, true, copies, List.of(), List.of()));
            }
            return List.of(fileComponent(id("cmp", "directory:" + path), "directory:" + lower(path), stored, copies));
        }

        private Component fileComponent(String id, String guidKey, List<File> files, List<Copy> copies) {
            return new Component(id, guid(guidKey), null, null, null, false, files, copies, List.of(), List.of());
        }

        private File file(PayloadFile file) {
            return new File(fileId(file), text(file.name()), text(PAYLOAD_DIRECTORY + "/" + file.path()),
                    layout.cabinetOf(file));
        }

        private static String fileId(PayloadFile file) {
            return id("fil", file.path());
        }

        private List<Font> fonts() {
            Set<String> titles = new HashSet<>();
            return payload.fonts().stream().map(font -> new Font(id("cmpFont", font.path()),
                    guid("font:" + lower(font.path())),
                    new File(fontId(font), text(font.path()), text(FONTS_DIRECTORY + "/" + font.path()), 1),
                    config.perMachine() ? null : fontTitle(fontNames.get(font.path()), titles))).toList();
        }

        /** The name of the registry value, like Windows creates it. Two fonts can have the same name. */
        private static String fontTitle(String name, Set<String> titles) {
            String title = name + " (TrueType)";
            for (int i = 2; !titles.add(lower(title)); i++) {
                title = name + " " + i + " (TrueType)";
            }
            return text(FormattedText.literal(title));
        }

        private Component emptyDirectoryComponent(String path) {
            return registryComponent(directoryId(path), true, List.of(), List.of());
        }

        /** @param iconIds one for each entry, or null for its default icon */
        private Component menuComponent(List<String> iconIds) {
            List<Shortcut> shortcuts = new ArrayList<>();
            for (int i = 0; i < config.shortcuts().size(); i++) {
                InstallerConfig.Shortcut shortcut = config.shortcuts().get(i);
                boolean url = shortcut.type() == ShortcutType.URL;
                String target = url ? Payload.linkPath(shortcut) : WindowsPath.normalize(shortcut.target());
                shortcuts.add(new Shortcut(id("lnk", shortcut.name()), text(shortcut.name()),
                        text("[INSTALLDIR]" + FormattedText.escape(target.replace('/', '\\'))),
                        url ? "" : text(FormattedText.escape(shortcut.arguments())), text(shortcut.description()),
                        iconIds.get(i)));
            }
            return registryComponent("StartMenu", false, shortcuts, List.of());
        }

        private String iconId(IconField icon) {
            IconChoice choice = icon.choice();
            String source;
            if (choice.iconUpload() != null) {
                source = preparedIcon(icon);
            } else if (!choice.iconPath().isEmpty()) {
                Optional<PayloadFile> file = payload.file(choice.iconPath());
                if (file.isEmpty()) {
                    return null; // wixl would fail, the default icon is better if the ZIP is not known yet
                }
                source = choice.usesIcoFile() ? payloadPath(file.get(), layout) : preparedIcon(icon);
            } else {
                return null;
            }
            return icons.computeIfAbsent(source, s -> new Icon(id("ico", s) + ".ico", text(s))).id();
        }

        private List<Execution> executions() {
            List<Execution> executions = new ArrayList<>();
            for (int i = 0; i < config.executions().size(); i++) {
                InstallerConfig.Execution execution = config.executions().get(i);
                String program = WindowsPath.normalize(execution.program()).replace('/', '\\');
                String command = "\"[INSTALLDIR]" + FormattedText.escape(program) + "\" "
                        + FormattedText.escape(execution.arguments());
                executions.add(new Execution(executionId(i), FIRST_EXECUTION + i, text(command.strip()),
                        execution.onFailure() == FailureMode.CONTINUE ? "ignore" : "check",
                        // The new version is not installed yet during an upgrade. REINSTALL is only set for repairs.
                        execution.repair() ? "NOT Installed OR REINSTALL" : "NOT Installed"));
            }
            return executions;
        }

        private List<Cleanup> cleanup() {
            List<Cleanup> result = new ArrayList<>();
            List<String> paths = config.cleanup().stream().filter(c -> !c.everything())
                    .map(c -> WindowsPath.normalize(c.path())).distinct().toList();
            if (!paths.isEmpty()) {
                // Windows could not remove the folders above these ones, because they were not empty at that time.
                List<String> parents = paths.stream().flatMap(path -> parents(path).stream()).distinct()
                        .sorted(Comparator.comparingInt((String path) -> WindowsPath.segments(path).size()).reversed())
                        .toList();
                result.add(new Cleanup("Cleanup", FIRST_CLEANUP, cleanupCommand(paths, parents), UNINSTALL));
            }
            if (config.cleanup().stream().anyMatch(InstallerConfig.Cleanup::everything)) {
                // Never empties a directory like D:\ that somebody has selected: it must still have the name of the application.
                String name = WindowsPath.segments(config.effectiveSubdirectory()).getLast();
                result.add(new Cleanup("CleanupAll", FIRST_CLEANUP + 2, cleanupCommand(List.of(""), List.of()),
                        UNINSTALL + " AND INSTALLDIR ~>> " + text("\"\\" + name + "\\\"")));
            }
            return result;
        }

        private List<String> parents(String path) {
            List<String> segments = WindowsPath.segments(path);
            return IntStream.range(1, segments.size()).mapToObj(i -> String.join("/", segments.subList(0, i))).toList();
        }

        /** Removes the first directories with their contents, and the others and the installation directory if they are empty. */
        private String cleanupCommand(List<String> paths, List<String> parents) {
            List<String> empty = new ArrayList<>(parents.stream().map(this::installedDirectory).toList());
            empty.add(installedDirectory(""));
            List<String> above = parents(WindowsPath.normalize(config.effectiveSubdirectory()));
            for (String path : above.reversed()) {
                empty.add("\"[" + id("dir", baseDirectory() + "/" + path) + "].\"");
            }
            // The prefix of the second command is for files with long paths, which the first one may not be able to delete.
            return text("/d /s /c \"(for %d in (" + paths.stream().map(this::installedDirectory).collect(Collectors.joining(" "))
                    + ") do rmdir /s /q \"%~fd\" & if exist \"%~fd\" rmdir /s /q \"\\\\?\\%~fd\") & for %d in ("
                    + String.join(" ", empty)
                    + ") do rmdir \"%~fd\"\"");
        }

        private String installedDirectory(String path) {
            // The dot is there because a backslash before the quotation mark can be misunderstood.
            return "\"[INSTALLDIR]" + (path.isEmpty() ? "." : FormattedText.literal(path.replace('/', '\\'))) + "\"";
        }

        private Component registryComponent(String name, boolean createFolder, List<Shortcut> shortcuts,
                List<Variable> variables) {
            return registryComponent(name, createFolder, List.of(), shortcuts, variables);
        }

        private Component registryComponent(String name, boolean createFolder, List<Copy> copies,
                List<Shortcut> shortcuts, List<Variable> variables) {
            // Things in the user profile and the start menu must be identified by a value in the user's part of the
            // registry, everything else belongs to the machine.
            boolean userValue = !config.perMachine() || !shortcuts.isEmpty();
            return new Component("reg" + name, guid("registry:" + name), null, userValue ? "HKCU" : "HKLM", null,
                    createFolder, List.of(), copies, shortcuts, variables);
        }

        private String directoryId(String path) {
            return id("dir", INSTALL_DIRECTORY + "/" + path);
        }

        private String guid(String key) {
            return UUID.nameUUIDFromBytes((guidPrefix + "|" + key).getBytes(StandardCharsets.UTF_8)).toString()
                    .toUpperCase(Locale.ROOT);
        }

        /** Names outside of the usual code page need UTF-8, which works but is not officially supported. */
        private String codepage() {
            var encoder = Charset.forName("windows-1252").newEncoder();
            StringBuilder all = new StringBuilder(config.name()).append(config.manufacturer())
                    .append(config.subdirectory()).append(config.startMenuFolder());
            config.shortcuts().forEach(s -> all.append(s.name()).append(s.description()).append(s.arguments()));
            config.executions().forEach(e -> all.append(e.program()).append(e.arguments()));
            config.cleanup().forEach(c -> all.append(c.directory()));
            config.environment().forEach(v -> all.append(v.name()).append(v.value()));
            payload.files().forEach(f -> all.append(f.path()));
            payload.directories().forEach(all::append);
            payload.fonts().forEach(font -> all.append(font.path()).append(fontNames.get(font.path())));
            return encoder.canEncode(all) ? "1252" : "65001";
        }
    }

    private static <T> List<List<T>> split(List<T> list, int size) {
        return list.stream().gather(Gatherers.windowFixed(size)).toList();
    }

    private static String part(EnvironmentMode mode) {
        return switch (mode) {
            case SET -> "all";
            case APPEND -> "last";
            case PREPEND -> "first";
        };
    }

    private static String id(String prefix, String key) {
        byte[] hash = sha256(lower(key));
        return prefix + HexFormat.of().withUpperCase().formatHex(hash, 0, 12);
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String lower(String path) {
        return path.toLowerCase(Locale.ROOT);
    }

    private static String registryName(String name) {
        return name.replace('\\', '_');
    }

    /** A dollar sign introduces a preprocessor variable, and wixl drops it if it does not. */
    private static String text(String text) {
        return text.replace("$", "$(var.Dollar)");
    }
}
