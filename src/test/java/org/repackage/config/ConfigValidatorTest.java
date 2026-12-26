package org.repackage.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.repackage.TestConfigs.config;
import static org.repackage.TestConfigs.zip;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.repackage.config.InstallerConfig.Arch;
import org.repackage.config.InstallerConfig.EnvironmentMode;
import org.repackage.config.InstallerConfig.EnvironmentVariable;
import org.repackage.config.InstallerConfig.Scope;
import org.repackage.config.InstallerConfig.Shortcut;
import org.repackage.config.InstallerConfig.ShortcutType;
import org.repackage.config.InstallerConfig.UserLocation;

class ConfigValidatorTest {

    @Test
    void acceptsCompleteConfiguration() {
        assertEquals(List.of(), fields(config(Scope.PER_MACHINE,
                List.of(shortcut("App", ShortcutType.FILE, "BIN\\app.exe"),
                        shortcut("Help", ShortcutType.URL, "https://example.org/help?a=1")),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET)),
                List.of(), null, zip(false, "bin/app.exe"))));
    }

    @Test
    void packagesAre64BitByDefault() {
        assertEquals(Arch.X64, new InstallerConfig(null, null, null, null, Scope.PER_USER, null, null, null, null, null,
                null, null, null, null, null).arch());
    }

    @Test
    void reportsEveryProblemWithItsField() {
        assertEquals(
                List.of("name", "manufacturer", "version", "upgradeCode", "scope", "zip"),
                fields(new InstallerConfig(null, null, null, null, null, null, null, null, null, null, null, null, null,
                        null, null)));
        assertEquals(
                List.of("shortcuts[0].target", "shortcuts[1].name", "shortcuts[1].target", "environment[0].name",
                        "environment[0].value"),
                fields(config(Scope.PER_USER,
                        List.of(shortcut("App", ShortcutType.FILE, "missing.exe"),
                                shortcut("app", ShortcutType.URL, "javascript:alert(1)")),
                        List.of(new EnvironmentVariable("A B", "[InstallDir]", EnvironmentMode.SET)),
                        List.of(), null, zip(false, "app.exe"))));
    }

    @ParameterizedTest
    @CsvSource({ "1.0,true", "1.2.3,true", "255.255.65535.1,true", "1,false", "256.0,false", "1.0.65536,false",
            "1.0-SNAPSHOT,false" })
    void checksVersion(String version, boolean valid) {
        InstallerConfig config = new InstallerConfig("App", "Acme", version, org.repackage.TestConfigs.UPGRADE_CODE,
                Scope.PER_MACHINE, Arch.X86, UserLocation.LOCAL, "", "", null, null, null, null, null,
                zip(false, "a.txt"));

        assertEquals(valid ? List.of() : List.of("version"), fields(config));
    }

    @Test
    void escapesOnlyUnknownBrackets() {
        assertEquals("[INSTALLDIR]bin;[\\[]x y[\\]][\\{]1[\\}]", FormattedText.escape("[INSTALLDIR]bin;[x y]{1}"));
    }

    private static Shortcut shortcut(String name, ShortcutType type, String target) {
        return new Shortcut(name, type, target, "", "", "", null);
    }

    private static List<String> fields(InstallerConfig config) {
        return ConfigValidator.validate(config, Payload.of(config)).stream().map(Problem::field).toList();
    }
}
