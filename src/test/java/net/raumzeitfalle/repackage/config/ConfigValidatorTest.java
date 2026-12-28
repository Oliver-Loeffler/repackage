package net.raumzeitfalle.repackage.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static net.raumzeitfalle.repackage.TestConfigs.config;
import static net.raumzeitfalle.repackage.TestConfigs.zip;

import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import net.raumzeitfalle.repackage.TestConfigs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import net.raumzeitfalle.repackage.config.InstallerConfig.Arch;
import net.raumzeitfalle.repackage.config.InstallerConfig.EnvironmentMode;
import net.raumzeitfalle.repackage.config.InstallerConfig.EnvironmentVariable;
import net.raumzeitfalle.repackage.config.InstallerConfig.Execution;
import net.raumzeitfalle.repackage.config.InstallerConfig.Feature;
import net.raumzeitfalle.repackage.config.InstallerConfig.Font;
import net.raumzeitfalle.repackage.config.InstallerConfig.Scope;
import net.raumzeitfalle.repackage.config.InstallerConfig.Shortcut;
import net.raumzeitfalle.repackage.config.InstallerConfig.ShortcutType;
import net.raumzeitfalle.repackage.config.InstallerConfig.Upload;
import net.raumzeitfalle.repackage.config.Payload.PayloadFile;

class ConfigValidatorTest {

    @Test
    void acceptsCompleteConfiguration() {
        assertEquals(List.of(), fields(config(Scope.PER_MACHINE,
                List.of(shortcut("App", ShortcutType.FILE, "BIN\\app.exe"),
                        shortcut("Help", ShortcutType.URL, "https://example.org/help?a=1")),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET, "")),
                List.of(), null, zip(false, "bin/app.exe"))));
    }

    @Test
    void packagesAre64BitByDefault() {
        assertEquals(Arch.X64, TestConfigs.with(TestConfigs.withZip(false), "arch", null).arch());
    }

    @Test
    void reportsEveryProblemWithItsField() {
        assertEquals(
                List.of("name", "manufacturer", "version", "upgradeCode", "scope", "zip"),
                fields(new InstallerConfig(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null, null)));
        assertEquals(
                List.of("shortcuts[0].target", "shortcuts[1].name", "shortcuts[1].target", "environment[0].name",
                        "environment[0].value"),
                fields(config(Scope.PER_USER,
                        List.of(shortcut("App", ShortcutType.FILE, "missing.exe"),
                                shortcut("app", ShortcutType.URL, "javascript:alert(1)")),
                        List.of(new EnvironmentVariable("A B", "[InstallDir]", EnvironmentMode.SET, "")),
                        List.of(), null, zip(false, "app.exe"))));
    }

    @ParameterizedTest
    @CsvSource({ "1.0,true", "1.2.3,true", "255.255.65535.1,true", "1,false", "256.0,false", "1.0.65536,false",
            "1.0-SNAPSHOT,false" })
    void checksVersion(String version, boolean valid) {
        InstallerConfig config = TestConfigs.with(TestConfigs.withZip(false, "a.txt"), "version", version);

        assertEquals(valid ? List.of() : List.of("version"), fields(config));
    }

    @ParameterizedTest
    @CsvSource({ "'',true", "My App $1 (ü),true", "MyApp-1.0,true", ".NET Tool,true", "a/b,false", "a\\b,false",
            "a:b,false", "..,false", "a..b,false", "App.,false", "aux,false", "-o,false", "'a\nb',false" })
    void checksFileName(String fileName, boolean valid) {
        assertEquals(valid ? List.of() : List.of("fileName"),
                fields(TestConfigs.withFileName(TestConfigs.withZip(false, "a.txt"), fileName)));
    }

    @ParameterizedTest
    @CsvSource({ "a,150,true", "a,151,false", "ü,75,true", "ü,76,false" })
    void limitsTheLengthOfTheFileName(String letter, int count, boolean valid) {
        assertEquals(valid ? List.of() : List.of("fileName"),
                fields(TestConfigs.withFileName(TestConfigs.withZip(false, "a.txt"), letter.repeat(count))));
    }

    @ParameterizedTest
    @CsvSource({ ",true", "IMG\\logo.PNG,true", "img/logo.svg,false", "app.exe,false" })
    void checksIcons(String path, boolean valid) {
        InstallerConfig config = config(Scope.PER_USER,
                List.of(new Shortcut("App", ShortcutType.FILE, "app.exe", "", "", path, null, "")), List.of(), List.of(),
                null, zip(false, "app.exe", "img/logo.png"));

        assertEquals(valid ? List.of() : List.of("iconPath", "shortcuts[0].iconPath"),
                fields(TestConfigs.withIcon(config, path, null)));
        assertEquals(List.of(), fields(TestConfigs.withIcon(config(Scope.PER_USER, List.of(), List.of(), List.of(),
                null, config.zip()), path, new Upload("icon", "logo.png"))), "an upload has precedence");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "bin/App.exe    | -x \"[INSTALLDIR].\" | ",
            "BIN\\app.EXE    |                      | ",
            "               |                      | program",
            "other.exe      |                      | program",
            "bin/run.bat    |                      | program",
            "bin/\"app.exe   |                      | program",
            "../bin/app.exe |                      | program",
            "bin/app.exe    | [INSTALLDR]          | arguments" })
    void checksExecutions(String program, String arguments, String problem) {
        InstallerConfig config = TestConfigs.withExecutions(TestConfigs.withZip(false, "bin/app.exe", "bin/run.bat"),
                new Execution(program, arguments, null, false, ""));

        assertEquals(problem == null ? List.of() : List.of("executions[0]." + problem), fields(config));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "[INSTALLDIR]Lib            | true",
            "[installdir]\\Lib/site [1]\\ | true",
            "Scripts                    | true",
            "[INSTALLDIR]               | true",
            "                           | false",
            "[INSTALLDIR]..\\Other      | false",
            "..                         | false",
            "C:\\Windows                 | false",
            "\\Windows                   | false",
            "[WindowsFolder]Temp        | false",
            "[INSTALLDIR]%TEMP%         | false",
            "Lib*                       | false" })
    void checksFoldersOfTheCleanup(String directory, boolean valid) {
        InstallerConfig config = TestConfigs.withCleanup(TestConfigs.withZip(false, "a.exe"), directory);

        assertEquals(valid ? List.of() : List.of("cleanup[0].directory"), fields(config));
    }

    /** Windows limits the length of a command. */
    @ParameterizedTest
    @CsvSource({ "40,true", "50,false" })
    void limitsTheFoldersOfTheCleanup(int count, boolean valid) {
        String[] directories = IntStream.range(0, count).mapToObj(i -> "directory" + i).toArray(String[]::new);

        assertEquals(valid ? List.of() : List.of("cleanup"),
                fields(TestConfigs.withCleanup(TestConfigs.withZip(false, "a.exe"), directories)));
    }

    /** There are not more sequence numbers in the MSI. */
    @ParameterizedTest
    @CsvSource({ "99,true", "100,false" })
    void limitsTheNumberOfExecutions(int count, boolean valid) {
        Execution[] executions = Collections.nCopies(count, new Execution("a.exe", "", null, false, "")).toArray(new Execution[0]);

        assertEquals(valid ? List.of() : List.of("executions"),
                fields(TestConfigs.withExecutions(TestConfigs.withZip(false, "a.exe"), executions)));
    }

    @Test
    void checksFonts() {
        Upload upload = new Upload("key", "x.ttf");
        InstallerConfig config = TestConfigs.withFonts(TestConfigs.withZip(false, "a.ttf"), new Font("a.ttf", 1, upload, ""),
                new Font("A.TTF", 1, upload, ""), new Font("b.otf", 1, upload, ""), new Font("../b.ttf", 1, upload, ""),
                new Font("b.ttf", 1, null, ""));

        assertEquals(List.of("fonts[4]", "fonts[1]", "fonts[2]", "fonts[3]"), fields(config));
        assertEquals(List.of("a.ttf", "b.ttf"), Payload.of(config).fonts().stream().map(PayloadFile::path).toList());
        // They count for the disk space, and an installer can consist of fonts only.
        assertEquals(3, Payload.of(config).totalSize());
        assertEquals(List.of(), fields(TestConfigs.withFonts(TestConfigs.withZip(false), new Font("a.ttf", 1, upload, ""))));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Docs                            | Documentation |",
            "_docs_2                         | Main          |",
            "Mainly                          | Documentation |",
            "a23456789012345678901234567890  | Documentation |",
            "a234567890123456789012345678901 | Documentation | id",
            "2Docs                           | Documentation | id",
            "My.Docs                         | Documentation | id",
            "ALL                             | Documentation | id",
            "main                            | Documentation | id",
            "Main2                           | Documentation | id",
            "''                              | Documentation | id",
            "Docs                            | ''            | name",
            "''                              | ''            | name" })
    void checksFeatures(String id, String name, String problem) {
        InstallerConfig config = TestConfigs.withFeatureFolders(TestConfigs.withFeatures(
                TestConfigs.withZip(false, "docs/a.txt"), new Feature(id, name, "", true)), "docs", id);

        assertEquals(problem == null ? List.of() : List.of("features[0]." + problem), fields(config));
    }

    @Test
    void featuresMustBeDifferentAndUsed() {
        InstallerConfig config = TestConfigs.withFeatures(TestConfigs.withZip(false, "docs/a.txt", "tools/b.txt"),
                new Feature("Docs", "Documentation", "", true), new Feature("DOCS", "Other", "", true),
                new Feature("Tools", "documentation", "x".repeat(256), true), new Feature("Unused", "Unused", "", false));

        assertEquals(List.of("features[1].id", "features[2].name", "features[2].description", "features[3].name",
                "featureFolders[1].feature"),
                fields(TestConfigs.withFeatureFolders(config, "docs", "Docs", "docs/x/..", "Missing", "tools", "Tools"))
                        .stream().filter(field -> !field.endsWith(".path")).toList());
    }

    @Test
    void checksFoldersOfFeatures() {
        InstallerConfig config = TestConfigs.withFeatures(TestConfigs.withZip(true, "app/docs/a.txt", "app/b/c.txt"),
                new Feature("Docs", "Documentation", "", true));

        assertEquals(List.of(), fields(TestConfigs.withFeatureFolders(config, "DOCS\\", "Docs", "b", "")));
        assertEquals(List.of("featureFolders[1].path", "featureFolders[2].path", "featureFolders[3].path",
                "featureFolders[4].path"),
                fields(TestConfigs.withFeatureFolders(config, "docs", "Docs", "Docs/", "", "app", "", "docs/a.txt", "", "",
                        "")));
    }

    /** Otherwise the user could install a link without its program. */
    @ParameterizedTest
    @CsvSource({ "'','',true", "'',Docs,true", "Docs,Docs,true", "Docs,'',false", "Docs,Tools,false" })
    void programsMustBeInstalledWithTheirLinksAndExecutions(String folder, String selected, boolean valid) {
        InstallerConfig config = TestConfigs.withExecutions(config(Scope.PER_USER,
                List.of(new Shortcut("App", ShortcutType.FILE, "Docs\\app.exe", "", "", "", null, selected)), List.of(),
                List.of(), null, zip(false, "docs/app.exe", "d/a", "t/a")),
                new Execution("docs/app.exe", "", null, false, selected));
        config = TestConfigs.withFeatures(config, new Feature("Docs", "Documentation", "", true),
                new Feature("Tools", "Tools", "", true));

        assertEquals(valid ? List.of() : List.of("shortcuts[0].feature", "executions[0].feature"),
                fields(TestConfigs.withFeatureFolders(config, "docs", folder, "d", "Docs", "t", "Tools")));
    }

    @ParameterizedTest
    @CsvSource({ "APPEND,'',PREPEND,Docs,true", "APPEND,Docs,APPEND,Docs,false", "APPEND,'',APPEND,'',false",
            "SET,'',APPEND,Docs,false", "SET,'',SET,Docs,false" })
    void severalFeaturesCanExtendTheSameVariable(EnvironmentMode mode, String feature, EnvironmentMode otherMode,
            String otherFeature, boolean valid) {
        InstallerConfig config = config(Scope.PER_USER, List.of(),
                List.of(new EnvironmentVariable("PATH", "a", mode, feature),
                        new EnvironmentVariable("Path", "b", otherMode, otherFeature)),
                List.of(), null, zip(false, "docs/a.txt"));

        assertEquals(valid ? List.of() : List.of("environment[1].name"), fields(TestConfigs.withFeatureFolders(
                TestConfigs.withFeatures(config, new Feature("Docs", "Documentation", "", true)), "docs", "Docs")));
    }

    @Test
    void escapesOnlyUnknownBrackets() {
        assertEquals("[INSTALLDIR]bin;[\\[]x y[\\]][\\{]1[\\}]", FormattedText.escape("[INSTALLDIR]bin;[x y]{1}"));
    }

    private static Shortcut shortcut(String name, ShortcutType type, String target) {
        return new Shortcut(name, type, target, "", "", "", null, "");
    }

    private static List<String> fields(InstallerConfig config) {
        return ConfigValidator.validate(config, Payload.of(config)).stream().map(Problem::field).toList();
    }
}
