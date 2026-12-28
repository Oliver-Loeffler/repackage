package net.raumzeitfalle.repackage.wix;

import java.util.List;

import net.raumzeitfalle.repackage.config.InstallerConfig;

/** The data for the template wix/main.xml. All texts are prepared for WiX, the template only adds the XML escaping. */
public record WixDocument(
        InstallerConfig config,
        String productName,
        String manufacturer,
        String codepage,
        String win64,
        String baseDirectory,
        String registryKey,
        List<Directory> directories,
        List<Icon> icons,
        List<Media> media,
        List<Execution> executions,
        List<Cleanup> cleanup,
        List<Font> fonts,
        List<List<String>> features) {

    /** A directory and its components; the parent is either listed before or one of the predefined folders. */
    public record Directory(String id, String parentId, String name, List<Component> components) {
    }

    /**
     * @param removeFolderId set if this component has to remove its directory on uninstall
     * @param registryRoot set if a registry value identifies the component; otherwise that is its first file
     * @param registryText the text to store in this registry value; it is a number without a meaning if not set
     */
    public record Component(String id, String guid, String removeFolderId, String registryRoot, String registryText,
            boolean createFolder, List<File> files, List<Copy> copies, List<Shortcut> shortcuts,
            List<Variable> variables) {

        Component withCreateFolder() {
            return new Component(id, guid, removeFolderId, registryRoot, registryText, true, files, copies, shortcuts,
                    variables);
        }

        Component withRemoveFolder(String removeFolderId) {
            return new Component(id, guid, removeFolderId, registryRoot, registryText, createFolder, files, copies,
                    shortcuts, variables);
        }
    }

    /** @param disk the number of the cabinet */
    public record File(String id, String name, String source, int disk) {
    }

    /** A file that Windows creates from another one that was installed before. */
    public record Copy(String id, String fileId, String directoryId, String name) {
    }

    /**
     * A font and its component.
     *
     * @param title the name for the registry, or null if Windows Installer registers the font
     */
    public record Font(String componentId, String guid, File file, String title) {
    }

    public record Media(int id, String cabinet, String embedded) {
    }

    public record Shortcut(String id, String name, String target, String arguments, String description, String iconId) {
    }

    public record Variable(String id, String name, String value, String part) {
    }

    public record Icon(String id, String source) {
    }

    /**
     * @param command the whole command line
     * @param result what to do with the exit code
     * @param condition when it runs
     */
    public record Execution(String id, int sequence, String command, String result, String condition) {
    }

    /**
     * A command that removes directories after an uninstall.
     *
     * @param arguments those of cmd.exe
     * @param condition when it runs
     */
    public record Cleanup(String id, int sequence, String arguments, String condition) {
    }

    /** The default is a single cabinet in the MSI. */
    public boolean specialMedia() {
        return media.size() > 1 || !media.getFirst().embedded().equals("yes");
    }

    public boolean copies() {
        return directories.stream().flatMap(d -> d.components().stream()).anyMatch(c -> !c.copies().isEmpty());
    }

    /** The predefined folder with the fonts of all users, or the one that contains those of the current user. */
    public String fontsFolder() {
        return config.perMachine() ? WixGenerator.FONT_DIRECTORY : "LocalAppDataFolder";
    }

    public String fontDirectoryId() {
        return config.perMachine() ? WixGenerator.FONT_DIRECTORY : "UserFonts";
    }

    public String scope() {
        return config.perMachine() ? "perMachine" : "perUser";
    }

    /** Where the settings of the application itself belong. */
    public String registryRoot() {
        return config.perMachine() ? "HKLM" : "HKCU";
    }

    public String systemVariables() {
        return config.perMachine() ? "yes" : "no";
    }

    public boolean wizard() {
        return config.dialogs().wizard();
    }

    public boolean directoryChoice() {
        return config.dialogs().choosesDirectory();
    }

    /** Whether the MSI has to find the installation directory of an earlier installation again. */
    public boolean rememberDirectory() {
        return directoryChoice() || !cleanup.isEmpty();
    }

    public boolean license() {
        return config.dialogs().hasLicense();
    }
}
