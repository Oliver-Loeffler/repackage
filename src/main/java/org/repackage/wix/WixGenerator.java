package org.repackage.wix;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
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

import org.repackage.config.FormattedText;
import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.EnvironmentMode;
import org.repackage.config.InstallerConfig.EnvironmentVariable;
import org.repackage.config.InstallerConfig.ShortcutType;
import org.repackage.config.InstallerConfig.UserLocation;
import org.repackage.config.Payload;
import org.repackage.config.Payload.PayloadFile;
import org.repackage.config.WindowsPath;
import org.repackage.wix.WixDocument.Component;
import org.repackage.wix.WixDocument.Copy;
import org.repackage.wix.WixDocument.Directory;
import org.repackage.wix.WixDocument.File;
import org.repackage.wix.WixDocument.Icon;
import org.repackage.wix.WixDocument.Media;
import org.repackage.wix.WixDocument.Shortcut;
import org.repackage.wix.WixDocument.Variable;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import tools.jackson.databind.json.JsonMapper;

/** Creates the main.wxs. File names in it are relative to the directory of the main.wxs. */
@ApplicationScoped
public class WixGenerator {

    public static final String PAYLOAD_DIRECTORY = "payload";

    /** Windows allows 1600 components for each feature. */
    private static final int FEATURE_COMPONENTS = 1000;
    /** libxml2, which wixl uses, does not accept comments with more than 10 million bytes. */
    private static final int COMMENT_LENGTH = 1_000_000;

    private static final String INSTALL_DIRECTORY = "INSTALLDIR";
    private static final String MENU_DIRECTORY = "MENUDIR";

    private final Template template;
    private final JsonMapper json;

    public WixGenerator(@Location("wix/main.xml") Template template, JsonMapper json) {
        this.template = template;
        this.json = json;
    }

    public String generate(InstallerConfig config, Payload payload, FileLayout layout) {
        return template.data("wix", new Builder(config, payload, layout).build()).render();
    }

    /** Where the uploaded icon of a start menu entry is expected. */
    public static String uploadedIcon(int shortcutIndex) {
        return "assets/shortcut-" + shortcutIndex + ".ico";
    }

    private final class Builder {

        private final InstallerConfig config;
        private final Payload payload;
        private final FileLayout layout;
        private final Map<String, Icon> icons = new LinkedHashMap<>();
        private final List<Directory> directories = new ArrayList<>();
        private final List<String> componentIds = new ArrayList<>();
        /** Makes the component GUIDs unique for the application and its location, but the same for each version. */
        private final String guidPrefix;

        Builder(InstallerConfig config, Payload payload, FileLayout layout) {
            this.config = config;
            this.payload = payload;
            this.layout = layout;
            this.guidPrefix = String.join("|", config.upgradeCode(), baseDirectory(),
                    WindowsPath.normalize(config.effectiveSubdirectory()).toLowerCase(Locale.ROOT));
        }

        WixDocument build() {
            addDirectoryPath(baseDirectory(), config.effectiveSubdirectory(), INSTALL_DIRECTORY,
                    installDirectoryComponents());
            addPayloadDirectories();
            if (!config.shortcuts().isEmpty()) {
                addDirectoryPath("ProgramMenuFolder", config.effectiveStartMenuFolder(), MENU_DIRECTORY,
                        List.of(menuComponent()));
            }
            createParentDirectories();
            directories.forEach(directory -> directory.components().forEach(c -> componentIds.add(c.id())));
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
                    split(componentIds, FEATURE_COMPONENTS),
                    splitComment(commentSafe(json.writeValueAsString(config)), COMMENT_LENGTH));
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
            if (config.dialogs().choosesDirectory()) {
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

        private Component emptyDirectoryComponent(String path) {
            return registryComponent(directoryId(path), true, List.of(), List.of());
        }

        private Component menuComponent() {
            List<Shortcut> shortcuts = new ArrayList<>();
            for (int i = 0; i < config.shortcuts().size(); i++) {
                InstallerConfig.Shortcut shortcut = config.shortcuts().get(i);
                boolean url = shortcut.type() == ShortcutType.URL;
                String target = url ? Payload.linkPath(shortcut) : WindowsPath.normalize(shortcut.target());
                shortcuts.add(new Shortcut(id("lnk", shortcut.name()), text(shortcut.name()),
                        text("[INSTALLDIR]" + FormattedText.escape(target.replace('/', '\\'))),
                        url ? "" : text(FormattedText.escape(shortcut.arguments())), text(shortcut.description()),
                        iconId(shortcut, i)));
            }
            return registryComponent("StartMenu", false, shortcuts, List.of());
        }

        private String iconId(InstallerConfig.Shortcut shortcut, int index) {
            String source;
            if (shortcut.iconUpload() != null) {
                source = uploadedIcon(index);
            } else if (!shortcut.iconPath().isEmpty()) {
                Optional<PayloadFile> file = payload.file(shortcut.iconPath());
                if (file.isEmpty()) {
                    return null; // wixl would fail, the default icon is better if the ZIP is not known yet
                }
                source = PAYLOAD_DIRECTORY + "/" + layout.originalOf(file.get()).orElse(file.get()).path();
            } else {
                return null;
            }
            return icons.computeIfAbsent(source, s -> new Icon(id("ico", s) + ".ico", text(s))).id();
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
            config.environment().forEach(v -> all.append(v.name()).append(v.value()));
            payload.files().forEach(f -> all.append(f.path()));
            payload.directories().forEach(all::append);
            return encoder.canEncode(all) ? "1252" : "65001";
        }
    }

    private static <T> List<List<T>> split(List<T> list, int size) {
        return list.stream().gather(Gatherers.windowFixed(size)).toList();
    }

    /** The parts are joined again when the file is opened. */
    static List<String> splitComment(String text, int length) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (text.length() - start > length) {
            int end = start + length;
            if (Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            parts.add(text.substring(start, end));
            start = end;
        }
        parts.add(text.substring(start));
        return parts;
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

    /** The JSON is stored in an XML comment, which must not contain two dashes or characters that XML does not allow. */
    static String commentSafe(String json) {
        StringBuilder result = new StringBuilder(json.length());
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            boolean pair = Character.isHighSurrogate(c) && i + 1 < json.length()
                    && Character.isLowSurrogate(json.charAt(i + 1));
            if (pair) {
                result.append(c).append(json.charAt(++i));
            } else if (c == '-' && i + 1 < json.length() && json.charAt(i + 1) == '-' || Character.isSurrogate(c)
                    || c == '\uFFFE' || c == '\uFFFF') {
                result.append(String.format("\\u%04x", (int) c));
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }
}
