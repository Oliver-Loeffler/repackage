package net.raumzeitfalle.repackage;

import java.util.List;

import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.*;

public final class TestConfigs {

    public static final String UPGRADE_CODE = "12345678-90AB-CDEF-1234-567890ABCDEF";

    private TestConfigs() {
    }

    public static InstallerConfig config(Scope scope, List<Shortcut> shortcuts, List<EnvironmentVariable> environment,
            List<ExtraItem> extras, Dialogs dialogs, Zip zip) {
        return new InstallerConfig("My App", "Acme", "1.2.3", UPGRADE_CODE, scope, Arch.X64, UserLocation.LOCAL,
                "Acme/My App", "", "", "", null, shortcuts, environment, extras, null, null, null, dialogs, null, zip);
    }

    public static InstallerConfig with(InstallerConfig config, Packaging packaging) {
        return new InstallerConfig(config.name(), config.manufacturer(), config.version(), config.upgradeCode(),
                config.scope(), config.arch(), config.userLocation(), config.subdirectory(), config.startMenuFolder(),
                config.fileName(), config.iconPath(), config.iconUpload(), config.shortcuts(), config.environment(),
                config.extras(), config.fonts(), config.executions(), config.cleanup(), config.dialogs(), packaging, config.zip());
    }

    public static InstallerConfig withIcon(InstallerConfig config, String path, Upload upload) {
        return new InstallerConfig(config.name(), config.manufacturer(), config.version(), config.upgradeCode(),
                config.scope(), config.arch(), config.userLocation(), config.subdirectory(), config.startMenuFolder(),
                config.fileName(), path, upload, config.shortcuts(), config.environment(), config.extras(), config.fonts(),
                config.executions(), config.cleanup(), config.dialogs(), config.packaging(), config.zip());
    }

    public static InstallerConfig withFileName(InstallerConfig config, String fileName) {
        return new InstallerConfig(config.name(), config.manufacturer(), config.version(), config.upgradeCode(),
                config.scope(), config.arch(), config.userLocation(), config.subdirectory(), config.startMenuFolder(),
                fileName, config.iconPath(), config.iconUpload(), config.shortcuts(), config.environment(),
                config.extras(), config.fonts(), config.executions(), config.cleanup(), config.dialogs(), config.packaging(), config.zip());
    }

    public static InstallerConfig withExecutions(InstallerConfig config, Execution... executions) {
        return new InstallerConfig(config.name(), config.manufacturer(), config.version(), config.upgradeCode(),
                config.scope(), config.arch(), config.userLocation(), config.subdirectory(), config.startMenuFolder(),
                config.fileName(), config.iconPath(), config.iconUpload(), config.shortcuts(), config.environment(),
                config.extras(), config.fonts(), List.of(executions), config.cleanup(), config.dialogs(), config.packaging(), config.zip());
    }

    public static InstallerConfig withFonts(InstallerConfig config, Font... fonts) {
        return new InstallerConfig(config.name(), config.manufacturer(), config.version(), config.upgradeCode(),
                config.scope(), config.arch(), config.userLocation(), config.subdirectory(), config.startMenuFolder(),
                config.fileName(), config.iconPath(), config.iconUpload(), config.shortcuts(), config.environment(),
                config.extras(), List.of(fonts), config.executions(), config.cleanup(), config.dialogs(), config.packaging(),
                config.zip());
    }

    public static InstallerConfig withCleanup(InstallerConfig config, String... directories) {
        return new InstallerConfig(config.name(), config.manufacturer(), config.version(), config.upgradeCode(),
                config.scope(), config.arch(), config.userLocation(), config.subdirectory(), config.startMenuFolder(),
                config.fileName(), config.iconPath(), config.iconUpload(), config.shortcuts(), config.environment(),
                config.extras(), config.fonts(), config.executions(), java.util.Arrays.stream(directories).map(Cleanup::new).toList(),
                config.dialogs(), config.packaging(), config.zip());
    }

    public static InstallerConfig withZip(boolean stripRoot, String... paths) {
        return config(Scope.PER_USER, List.of(), List.of(), List.of(), null, zip(stripRoot, paths));
    }

    public static Zip zip(boolean stripRoot, String... paths) {
        return new Zip("app.zip", stripRoot, java.util.Arrays.stream(paths).map(p -> new ZipItem(p, 1)).toList());
    }
}
