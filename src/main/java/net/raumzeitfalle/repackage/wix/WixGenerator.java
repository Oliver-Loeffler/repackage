package net.raumzeitfalle.repackage.wix;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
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
import net.raumzeitfalle.repackage.config.Payload.PayloadDirectory;
import net.raumzeitfalle.repackage.config.Payload.PayloadFile;
import net.raumzeitfalle.repackage.config.WindowsPath;
import net.raumzeitfalle.repackage.wix.WixDocument.Cleanup;
import net.raumzeitfalle.repackage.wix.WixDocument.Component;
import net.raumzeitfalle.repackage.wix.WixDocument.Copy;
import net.raumzeitfalle.repackage.wix.WixDocument.Directory;
import net.raumzeitfalle.repackage.wix.WixDocument.Execution;
import net.raumzeitfalle.repackage.wix.WixDocument.Feature;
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

    /**
     * After RegisterFonts (5300), when the files and all settings are in place, but before RegisterUser (6000). Without
     * administrator rights, Windows cannot undo what the actions from there to PublishProduct (6400) have registered. If a
     * program failed after them, the application would stay in the list of installed apps without its files. See
     * https://github.com/wixtoolset/issues/issues/8574
     */
    private static final int FIRST_EXECUTION = 5500;
    /** Between PublishProduct (6400) and InstallFinalize (6600). */
    private static final int FIRST_CLEANUP = 6490;
    /** Not when the old version is removed during an upgrade, because the new one may need the files. */
    private static final String UNINSTALL = "REMOVE=\"ALL\" AND NOT UPGRADINGPRODUCTCODE";
    private static final String INSTALL_DIRECTORY = "INSTALLDIR";
    private static final String MENU_DIRECTORY = "MENUDIR";

    /** The feature with everything that is always installed. */
    private static final String MAIN_FEATURE = "Main";
    /** A feature is only selected by default if its level is not greater than INSTALLLEVEL, which is 1. */
    private static final int NOT_SELECTED = 1000;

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
        /** The components of each feature, with an empty text for the main feature. */
        private final Map<String, List<String>> componentIds = new HashMap<>();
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
            // These directories stay as long as the application is installed, so only the main feature removes them.
            addDirectoryPath(baseDirectory(), config.effectiveSubdirectory(), INSTALL_DIRECTORY,
                    installDirectoryComponents(), Set.of(""));
            addPayloadDirectories();
            if (!config.shortcuts().isEmpty()) {
                addDirectoryPath("ProgramMenuFolder", config.effectiveStartMenuFolder(), MENU_DIRECTORY,
                        menuComponents(iconIds.subList(1, iconIds.size())),
                        byFeature(config.shortcuts(), InstallerConfig.Shortcut::feature).keySet());
            }
            createParentDirectories();
            directories.forEach(directory -> directory.components().forEach(c -> addToFeature(c.feature(), c.id())));
            List<Font> fonts = fonts();
            fonts.forEach(font -> addToFeature(font.feature(), font.componentId()));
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
                    new Feature(MAIN_FEATURE, text(config.name()), "", 1, MAIN_FEATURE, parts("")),
                    config.features().stream().map(feature -> new Feature(feature.id(), text(feature.name()),
                            text(feature.description()), feature.selected() ? 1 : NOT_SELECTED, feature.id() + ".",
                            parts(feature.id()))).toList());
        }

        private void addToFeature(String feature, String componentId) {
            componentIds.computeIfAbsent(feature, f -> new ArrayList<>()).add(componentId);
        }

        private List<List<String>> parts(String feature) {
            return split(componentIds.getOrDefault(feature, List.of()), FEATURE_COMPONENTS);
        }

        private String baseDirectory() {
            if (config.perMachine()) {
                return config.arch() == InstallerConfig.Arch.X64 ? "ProgramFiles64Folder" : "ProgramFilesFolder";
            }
            return config.userLocation() == UserLocation.ROAMING ? "AppDataFolder" : "LocalAppDataFolder";
        }

        /** @param features those that remove the directories */
        private void addDirectoryPath(String parentId, String path, String lastId, List<Component> components,
                Set<String> features) {
            List<String> segments = WindowsPath.segments(path);
            String parent = parentId;
            StringBuilder key = new StringBuilder(parentId);
            for (int i = 0; i < segments.size(); i++) {
                boolean last = i == segments.size() - 1;
                key.append('/').append(segments.get(i));
                String id = last ? lastId : id("dir", key.toString());
                addDirectory(id, parent, segments.get(i), last ? components : List.of(), features);
                parent = id;
            }
        }

        private void addPayloadDirectories() {
            Map<String, List<PayloadFile>> filesByDirectory = filesByDirectory();
            for (PayloadDirectory directory : payload.directories()) {
                String path = directory.path();
                int slash = path.lastIndexOf('/');
                List<Component> components = new ArrayList<>(fileComponents(directoryId(path), path,
                        filesByDirectory.getOrDefault(lower(path), List.of())));
                if (directory.createdBy() != null) {
                    components.add(registryComponent(directoryId(path), directory.createdBy(), true, List.of(), List.of(),
                            List.of()));
                }
                addDirectory(directoryId(path), slash < 0 ? INSTALL_DIRECTORY : directoryId(path.substring(0, slash)),
                        path.substring(slash + 1), components, directory.features());
            }
        }

        /**
         * Windows Installer does not reliably remove directories that it created, in particular in the user profile. So
         * one of the components in each directory gets the task to remove it on uninstall, if it is empty then. Each
         * feature with something in the directory or below it needs one, because the user can remove a single feature.
         */
        private void addDirectory(String id, String parentId, String name, List<Component> components,
                Set<String> features) {
            List<Component> result = new ArrayList<>(components);
            for (String feature : features) {
                int index = indexOf(result, feature);
                if (index < 0) {
                    index = result.size();
                    result.add(registryComponent(id, feature, false, List.of(), List.of(), List.of()));
                }
                result.set(index, result.get(index).withRemoveFolder(inFeature("rm" + id, feature)));
            }
            directories.add(new Directory(id, parentId, text(name), result));
        }

        /** The first component of the feature, or -1. */
        private static int indexOf(List<Component> components, String feature) {
            return IntStream.range(0, components.size()).filter(i -> components.get(i).feature().equals(feature))
                    .findFirst().orElse(-1);
        }

        /**
         * On uninstall, directories with the element CreateFolder are removed later than the others. Their parents need
         * it as well, otherwise these are not empty yet when they should be removed, and stay.
         */
        private void createParentDirectories() {
            Map<String, Set<String>> featuresByParent = new HashMap<>();
            for (int i = directories.size() - 1; i >= 0; i--) { // parents are listed first
                Directory directory = directories.get(i);
                List<Component> components = new ArrayList<>(directory.components());
                for (String feature : featuresByParent.getOrDefault(directory.id(), Set.of())) {
                    // It must not create a directory that only belongs to other features.
                    int index = indexOf(components, "") >= 0 ? indexOf(components, "") : indexOf(components, feature);
                    components.set(index, components.get(index).withCreateFolder());
                }
                directories.set(i, new Directory(directory.id(), directory.parentId(), directory.name(), components));
                components.stream().filter(Component::createFolder).forEach(component -> featuresByParent
                        .computeIfAbsent(directory.parentId(), id -> new HashSet<>()).add(component.feature()));
            }
        }

        private List<Component> installDirectoryComponents() {
            List<Component> components = new ArrayList<>(
                    fileComponents(INSTALL_DIRECTORY, "", filesByDirectory().getOrDefault("", List.of())));
            byFeature(config.environment(), EnvironmentVariable::feature).forEach((feature, variables) -> components
                    .add(registryComponent("Environment", feature, false, List.of(), List.of(),
                            variables.stream().map(variable -> new Variable(
                                    id("env", inFeature(variable.name(), feature)), text(variable.name()),
                                    text(FormattedText.escape(variable.value())), part(variable.mode()))).toList())));
            // Windows only knows whether a feature is installed if it has a component, and this one may only have executions.
            config.features().forEach(feature -> components
                    .add(registryComponent("Feature", feature.id(), false, List.of(), List.of(), List.of())));
            if (config.dialogs().choosesDirectory() || !config.cleanup().isEmpty() || !config.features().isEmpty()) {
                // An upgrade, a change, a repair and an uninstall have to find the directory again.
                Component location = registryComponent("InstallDir", "", false, List.of(), List.of(), List.of());
                components.add(new Component(location.id(), location.guid(), "", null, location.registryRoot(),
                        "[INSTALLDIR]", false, List.of(), List.of(), List.of(), List.of()));
            }
            return components;
        }

        /** Keeps the order of the items. */
        private static <T> Map<String, List<T>> byFeature(List<T> items, Function<T, String> feature) {
            return items.stream().collect(Collectors.groupingBy(feature, LinkedHashMap::new, Collectors.toList()));
        }

        /**
         * The name of something that exists once for each feature. The main feature has the simple names, like all packages
         * without other features, so that upgrades find the same components.
         */
        private static String inFeature(String name, String feature) {
            return feature.isEmpty() ? name : name + "." + feature;
        }

        private Map<String, List<PayloadFile>> filesByDirectory() {
            return payload.files().stream().collect(Collectors.groupingBy(file -> lower(file.directory())));
        }

        private List<Component> fileComponents(String directoryId, String path, List<PayloadFile> files) {
            if (!layout.componentPerDirectory()) {
                return files.stream().map(file -> fileComponent(id("cmp", file.path()), "file:" + lower(file.path()),
                        file.feature(), List.of(file(file)), List.of())).toList();
            }
            return byFeature(files, PayloadFile::feature).entrySet().stream()
                    .map(entry -> directoryComponent(directoryId, path, entry.getKey(), entry.getValue())).toList();
        }

        /** @param files those of the feature in this directory */
        private Component directoryComponent(String directoryId, String path, String feature, List<PayloadFile> files) {
            List<File> stored = new ArrayList<>();
            List<Copy> copies = new ArrayList<>();
            for (PayloadFile file : files) {
                layout.originalOf(file).ifPresentOrElse(
                        original -> copies.add(new Copy(id("cpy", file.path()), fileId(original), directoryId,
                                text(file.name()))),
                        () -> stored.add(file(file)));
            }
            if (stored.isEmpty()) {
                // A copy cannot identify a component. Windows ignores the case of the name, so it must not be INSTALLDIR,
                // because there is another component with the name InstallDir.
                String name = directoryId.equals(INSTALL_DIRECTORY) ? "RootFiles" : directoryId;
                return registryComponent(name, feature, true, copies, List.of(), List.of());
            }
            // Paths cannot contain this character, so this cannot be the key of another directory.
            String key = "directory:" + path + (feature.isEmpty() ? "" : "|" + feature);
            return fileComponent(id("cmp", key), lower(key), feature, stored, copies);
        }

        private Component fileComponent(String id, String guidKey, String feature, List<File> files,
                List<Copy> copies) {
            return new Component(id, guid(guidKey), feature, null, null, null, false, files, copies, List.of(),
                    List.of());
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
                    guid("font:" + lower(font.path())), font.feature(),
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

        /** @param iconIds one for each entry, or null for its default icon */
        private List<Component> menuComponents(List<String> iconIds) {
            Map<String, List<Shortcut>> shortcuts = new LinkedHashMap<>();
            for (int i = 0; i < config.shortcuts().size(); i++) {
                InstallerConfig.Shortcut shortcut = config.shortcuts().get(i);
                boolean url = shortcut.type() == ShortcutType.URL;
                String target = url ? Payload.linkPath(shortcut) : WindowsPath.normalize(shortcut.target());
                shortcuts.computeIfAbsent(shortcut.feature(), feature -> new ArrayList<>())
                        .add(new Shortcut(id("lnk", shortcut.name()), text(shortcut.name()),
                                text("[INSTALLDIR]" + FormattedText.escape(target.replace('/', '\\'))),
                                url ? "" : text(FormattedText.escape(shortcut.arguments())),
                                text(shortcut.description()), iconIds.get(i)));
            }
            return shortcuts.entrySet().stream().map(entry -> registryComponent("StartMenu", entry.getKey(), false,
                    List.of(), entry.getValue(), List.of())).toList();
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
                        execution.onFailure() == FailureMode.CONTINUE ? "ignore" : "check", condition(execution)));
            }
            return executions;
        }

        /** The new version is not installed yet during an upgrade. REINSTALL is only set for repairs. */
        private static String condition(InstallerConfig.Execution execution) {
            String feature = execution.feature();
            if (feature.isEmpty()) {
                return execution.repair() ? "NOT Installed OR REINSTALL" : "NOT Installed";
            }
            // What happens to the feature, and its state before that. It is installed if the number is 3 or greater.
            String installed = "&" + feature + " = 3 AND NOT (!" + feature + " >= 3)";
            return execution.repair() ? "(" + installed + ") OR (REINSTALL AND !" + feature + " >= 3)" : installed;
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

        private Component registryComponent(String name, String feature, boolean createFolder, List<Copy> copies,
                List<Shortcut> shortcuts, List<Variable> variables) {
            String id = inFeature(name, feature);
            // Things in the user profile and the start menu must be identified by a value in the user's part of the
            // registry, everything else belongs to the machine.
            boolean userValue = !config.perMachine() || !shortcuts.isEmpty();
            return new Component("reg" + id, guid("registry:" + id), feature, null, userValue ? "HKCU" : "HKLM",
                    null, createFolder, List.of(), copies, shortcuts, variables);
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
            payload.directories().forEach(d -> all.append(d.path()));
            config.features().forEach(f -> all.append(f.name()).append(f.description()));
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
