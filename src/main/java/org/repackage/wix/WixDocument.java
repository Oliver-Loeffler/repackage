package org.repackage.wix;

import java.util.List;

import org.repackage.config.InstallerConfig;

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
        List<String> componentIds,
        String configJson) {

    /** A directory and its components; the parent is either listed before or one of the predefined folders. */
    public record Directory(String id, String parentId, String name, List<Component> components) {
    }

    /**
     * @param removeFolderId set if this component has to remove its directory on uninstall
     * @param registryRoot set if a registry value identifies the component; otherwise that is its file
     * @param registryText the text to store in this registry value; it is a number without a meaning if not set
     */
    public record Component(String id, String guid, String removeFolderId, String registryRoot, String registryText,
            boolean createFolder, File file, List<Shortcut> shortcuts, List<Variable> variables) {
    }

    public record File(String id, String name, String source) {
    }

    public record Shortcut(String id, String name, String target, String arguments, String description, String iconId) {
    }

    public record Variable(String id, String name, String value, String part) {
    }

    public record Icon(String id, String source) {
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

    public boolean license() {
        return config.dialogs().hasLicense();
    }
}
