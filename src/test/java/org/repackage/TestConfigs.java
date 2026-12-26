package org.repackage;

import java.util.List;

import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.*;

public final class TestConfigs {

    public static final String UPGRADE_CODE = "12345678-90AB-CDEF-1234-567890ABCDEF";

    private TestConfigs() {
    }

    public static InstallerConfig config(Scope scope, List<Shortcut> shortcuts, List<EnvironmentVariable> environment,
            List<ExtraItem> extras, Dialogs dialogs, Zip zip) {
        return new InstallerConfig("My App", "Acme", "1.2.3", UPGRADE_CODE, scope, Arch.X64, UserLocation.LOCAL,
                "Acme/My App", "", shortcuts, environment, extras, dialogs, zip);
    }

    public static InstallerConfig withZip(boolean stripRoot, String... paths) {
        return config(Scope.PER_USER, List.of(), List.of(), List.of(), null, zip(stripRoot, paths));
    }

    public static Zip zip(boolean stripRoot, String... paths) {
        return new Zip("app.zip", stripRoot, java.util.Arrays.stream(paths).map(p -> new ZipItem(p, 1)).toList());
    }
}
