package net.raumzeitfalle.repackage.config;

import java.util.Locale;

import net.raumzeitfalle.repackage.config.InstallerConfig.Upload;

/** What the user selected as an icon, for the application itself or for an entry in the start menu. */
public interface IconChoice {

    /** The path of an icon or image inside the installation directory. */
    String iconPath();

    /** An uploaded icon or image, takes precedence over {@link #iconPath}. */
    Upload iconUpload();

    /** Whether the file at {@link #iconPath} can be used directly. Images have to be converted. */
    default boolean usesIcoFile() {
        return iconPath().toLowerCase(Locale.ROOT).endsWith(".ico");
    }
}
