package net.raumzeitfalle.repackage.wix;

import java.util.ArrayList;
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
        Feature mainFeature,
        List<Feature> features) {

    /**
     * A part of the package that the user can select, or the main feature with everything that is always installed.
     *
     * @param level Windows selects those with the level 1 by default
     * @param partPrefix with a number after it, this is the ID for one of its parts
     * @param parts the IDs of its components. There are several lists if it has more than Windows allows for one feature
     */
    public record Feature(String id, String title, String description, int level, String partPrefix,
            List<List<String>> parts) {
    }

    /** A directory and its components; the parent is either listed before or one of the predefined folders. */
    public record Directory(String id, String parentId, String name, List<Component> components) {
    }

    /**
     * @param feature the ID of the feature that it belongs to, or an empty text for the main feature
     * @param removeFolderId set if this component has to remove its directory on uninstall
     * @param registryRoot set if a registry value identifies the component; otherwise that is its first file
     * @param registryText the text to store in this registry value; it is a number without a meaning if not set
     */
    public record Component(String id, String guid, String feature, String removeFolderId, String registryRoot,
            String registryText, boolean createFolder, List<File> files, List<Copy> copies, List<Shortcut> shortcuts,
            List<Variable> variables) {

        Component withCreateFolder() {
            return new Component(id, guid, feature, removeFolderId, registryRoot, registryText, true, files, copies,
                    shortcuts, variables);
        }

        Component withRemoveFolder(String removeFolderId) {
            return new Component(id, guid, feature, removeFolderId, registryRoot, registryText, createFolder, files,
                    copies, shortcuts, variables);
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
    public record Font(String componentId, String guid, String feature, File file, String title) {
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

    public boolean featureChoice() {
        return config.choosesFeatures();
    }

    /** Whether the MSI has to find the installation directory of an earlier installation again. */
    public boolean rememberDirectory() {
        return directoryChoice() || !cleanup.isEmpty() || !features.isEmpty();
    }

    public boolean license() {
        return config.dialogs().hasLicense();
    }

    /** Whether the main.wxs defines the order of the dialogs. Otherwise it uses one of those that wixl has. */
    public boolean ownWizard() {
        return wizard() && (featureChoice() || !license());
    }

    /** The dialogs before an installation starts, in their order. */
    private List<String> pages() {
        List<String> pages = new ArrayList<>(List.of("WelcomeDlg"));
        if (license()) {
            pages.add("LicenseAgreementDlg");
        }
        if (directoryChoice()) {
            pages.add("InstallDirDlg");
        }
        if (featureChoice()) {
            pages.add("CustomizeDlg");
        }
        pages.add("VerifyReadyDlg");
        return pages;
    }

    public String pageAfter(String page) {
        return pages().get(pages().indexOf(page) + 1);
    }

    public String pageBefore(String page) {
        return pages().get(pages().indexOf(page) - 1);
    }
}
