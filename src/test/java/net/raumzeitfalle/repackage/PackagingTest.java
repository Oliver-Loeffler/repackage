package net.raumzeitfalle.repackage;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static net.raumzeitfalle.repackage.TestConfigs.config;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.inject.Inject;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import net.raumzeitfalle.repackage.build.MsiTools;
import net.raumzeitfalle.repackage.build.PackagingConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.*;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.path.json.JsonPath;
import tools.jackson.databind.json.JsonMapper;

/** Runs the whole application with the real wixl. The tests that need it are skipped if it is not installed. */
@QuarkusTest
@ExtendWith(TestLogin.class)
@TestProfile(PackagingTest.SystemTools.class)
class PackagingTest {

    public static class SystemTools implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("repackage.msitools-home", "target/no-msitools");
        }
    }

    @Inject
    JsonMapper json;

    @Inject
    PackagingConfig settings;

    @Inject
    MsiTools tools;

    @TempDir
    Path directory;

    @Test
    void servesThePage() {
        given().get("/").then().statusCode(200).body(containsString("Installer UUID"), containsString("[INSTALLDIR]"));
    }

    /** Otherwise the page could get scripts that do not belong to it after an update. */
    @ParameterizedTest
    @ValueSource(strings = { "/js/app.js", "/css/app.css" })
    void browsersAskForNewScripts(String path) {
        String modified = given().get(path).then().statusCode(200).header("Cache-Control", "no-cache").extract()
                .header("Last-Modified");
        given().header("If-Modified-Since", modified).get(path).then().statusCode(304);
    }

    @Test
    void savedConfigurationCanBeOpenedAgain() throws Exception {
        InstallerConfig config = TestConfigs.withIcon(config(Scope.PER_USER, List.of(),
                List.of(new EnvironmentVariable("OPTS", "--a -->\"<&$x", EnvironmentMode.SET, "Docs")), List.of(),
                new Dialogs(true, false, new Upload("banner", "b.png"), null, "Line 1\nLine --- 2", null),
                TestConfigs.zip(true, "app/a.txt")), "img/logo.svg", new Upload("icon", "logo.png", "iVBORw=="));
        config = TestConfigs.withFeatureFolders(TestConfigs.withFeatures(config,
                new Feature("Docs", "Documentation", "The user guide", false)), "docs", "Docs", "docs/license", "");

        byte[] saved = given().contentType("application/json").body(json.writeValueAsString(config))
                .post("/api/configuration").then().statusCode(200).contentType("application/json")
                .header("Content-Disposition", endsWith("filename*=UTF-8''My-App-1.2.3.repackage.json")).extract()
                .asByteArray();

        assertEquals(config, json.readValue(saved, InstallerConfig.class));
        assertEquals(1, contents(saved), "only files that are part of the configuration have the field");
    }

    private static long contents(byte[] configuration) {
        return new String(configuration, StandardCharsets.UTF_8).lines().filter(line -> line.contains("\"content\"")).count();
    }

    @Test
    void savesIncompleteConfiguration() {
        given().contentType("application/json").body("{}").post("/api/configuration").then().statusCode(200)
                .header("Content-Disposition", containsString("\"installer.repackage.json\""));
        given().contentType("application/json").body("{}").post("/api/validate").then().statusCode(200)
                .body("problems.field", hasItem("version"));
    }

    @Test
    void buildsInstallerForUser() throws Exception {
        assumeWixl();
        InstallerConfig config = config(Scope.PER_USER,
                List.of(new Shortcut("Möbel", ShortcutType.FILE, "bin/app.exe", "--home \"[INSTALLDIR]\"", "Descr",
                        "", new Upload("icon", "app.ico"), ""),
                        new Shortcut("Help", ShortcutType.URL, "https://example.org/?a=1&b=2", "", "", "", null, "")),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET, ""),
                        new EnvironmentVariable("PATH", "[INSTALLDIR]bin", EnvironmentMode.APPEND, "")),
                List.of(new ExtraItem("conf/app.properties", false, 3, new Upload("extra", "x.properties"), ""),
                        new ExtraItem("logs", true, 0, null, "")),
                new Dialogs(true, false, new Upload("banner", "b.png"), null, "My license", null), null);

        JsonPath job = build(config, Map.of(
                "zip", zip(Map.of("app-1/bin/app.exe", "exe", "app-1/conf/app.properties", "old",
                        "app-1/lib/A$B.class", "", "app-1/Grüße.txt", "hi")),
                "icon", new byte[] { 0, 0, 1, 0, 0, 0 },
                "extra", "new".getBytes(StandardCharsets.UTF_8),
                "banner", png()), true);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        assertEquals(List.of("A$B.class", "Grüße.txt", "Help.url", "app.exe", "app.properties"),
                fileNames(msi));
        Map<String, String> variables = table(msi, "Environment").stream()
                .collect(Collectors.toMap(row -> row[1], row -> row[2]));
        assertEquals(Map.of("=-APP_HOME", "[INSTALLDIR]", "=-PATH", "[~];[INSTALLDIR]bin"), variables);
        assertEquals(List.of("[INSTALLDIR]Links\\Help.url", "[INSTALLDIR]bin\\app.exe"),
                table(msi, "Shortcut").stream().map(row -> row[4]).sorted().toList());
        assertTrue(table(msi, "Property").stream().noneMatch(row -> row[0].equals("ALLUSERS")));
        assertTrue(run("msiinfo", "suminfo", msi.toString()).contains("Template: x64;1033"));
        assertTrue(table(msi, "Component").stream().allMatch(row -> (Integer.parseInt(row[3]) & 256) != 0), "64-bit");
        assertTrue(table(msi, "Control").stream().anyMatch(row -> String.join(" ", row).contains("My license")));
        assertButtonsWork(msi);
        assertTrue(Files.size(download(job, "build.log")) > 0);
        assertTrue(Files.readString(download(job, "main.wxs")).contains("LocalAppDataFolder"));
    }

    @Test
    void buildsInstallerForMachine() throws Exception {
        assumeWixl();
        InstallerConfig config = config(Scope.PER_MACHINE, List.of(),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET, "")), List.of(),
                new Dialogs(true, false, null, null, "", null), null);

        JsonPath job = build(config, Map.of("zip", zip(Map.of("a.txt", "a"))), true);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        assertTrue(table(msi, "Property").stream().anyMatch(row -> row[0].equals("ALLUSERS") && row[1].equals("1")));
        assertTrue(table(msi, "Directory").stream().anyMatch(row -> row[0].equals("ProgramFiles64Folder")));
        assertEquals(table(msi, "Directory").stream().map(row -> row[0])
                .filter(id -> !id.endsWith("Folder") && !id.equals("TARGETDIR")).sorted().toList(),
                table(msi, "RemoveFile").stream().map(row -> row[3]).sorted().toList(), "all directories are removed");
        assertEquals("=-*APP_HOME", table(msi, "Environment").getFirst()[1]);
        assertTrue(run("msiinfo", "suminfo", msi.toString()).contains("Template: x64;1033"));
        assertFalse(table(msi, "Dialog").stream().anyMatch(row -> row[0].equals("WelcomeEulaDlg")));
        assertButtonsWork(msi);
    }

    @ParameterizedTest
    @CsvSource({ "PER_USER,LocalAppDataFolder", "PER_MACHINE,ProgramFilesFolder" })
    void buildsX86InstallerIfDesired(Scope scope, String folder) throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.with(TestConfigs.with(
                config(scope, List.of(), List.of(), List.of(), null, null), "arch", Arch.X86), "subdirectory", "");

        JsonPath job = build(config, Map.of("zip", zip(Map.of("a.txt", "a"))), true);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        assertTrue(run("msiinfo", "suminfo", msi.toString()).contains("Template: Intel;1033"));
        assertTrue(table(msi, "Component").stream().allMatch(row -> (Integer.parseInt(row[3]) & 256) == 0), "32-bit");
        assertTrue(table(msi, "Directory").stream().anyMatch(row -> row[0].equals(folder)));
    }

    @Test
    void bundleBuildsTheInstaller() throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.withExecutions(TestConfigs.withIcon(config(Scope.PER_MACHINE,
                List.of(new Shortcut("App", ShortcutType.FILE, "bin/app.exe", "", "", "", new Upload("icon", "app.ico"), ""),
                        new Shortcut("Help", ShortcutType.URL, "https://example.org/", "", "", "", null, "")),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET, "")),
                List.of(new ExtraItem("cönf/ä.txt", false, 3, new Upload("extra", "x.txt"), "")),
                new Dialogs(true, false, new Upload("banner", "b n.png"), new Upload("background", "bg.png"), "",
                        new Upload("license", "l.txt")),
                null), "", new Upload("logo", "logo.png")), new Execution("bin/app.exe", "--init", FailureMode.CANCEL, true, ""));
        byte[] license = "My license".getBytes(StandardCharsets.UTF_8);
        byte[] icon = { 0, 0, 1, 0, 0, 0 };

        Path bundle = unpackBundle(run("/api/bundles", config, Map.of(
                "zip", zip(Map.of("app/bin/app.exe", "exe", "app/A$B.class", "")),
                "icon", icon, "logo", png(), "extra", "new".getBytes(StandardCharsets.UTF_8),
                "banner", png(), "background", png(), "license", license), true));

        assertEquals("new", Files.readString(bundle.resolve("payload/cönf/ä.txt")));
        assertEquals("My license", Files.readString(bundle.resolve("originals/license-l.txt")));
        assertArrayEquals(png(),
                Files.readAllBytes(bundle.resolve("originals/banner-b_n.png")));
        assertTrue(Files.exists(bundle.resolve("originals/background-bg.png")));
        assertTrue(Files.exists(bundle.resolve("ui/bitmaps/dlgbmp.bmp")));

        // The settings are only in the JSON file, with the files of the uploaded ZIP.
        String configFile = "My-App-1.2.3.repackage.json";
        InstallerConfig saved = json.readValue(bundle.resolve(configFile).toFile(), InstallerConfig.class);
        assertEquals(Set.of("app/bin/app.exe", "app/A$B.class"),
                saved.zip().entries().stream().map(ZipItem::path).collect(Collectors.toSet()));
        assertEquals(config.extras(), saved.extras());
        assertEquals(config.executions(), saved.executions());
        // It contains the icons and images, but no other files.
        String png = Base64.getEncoder().encodeToString(png());
        assertEquals(new Upload("logo", "logo.png", png), saved.iconUpload());
        assertEquals(List.of(new Shortcut("App", ShortcutType.FILE, "bin/app.exe", "", "", "",
                new Upload("icon", "app.ico", "AAABAAAA"), ""), config.shortcuts().get(1)), saved.shortcuts());
        assertEquals(new Dialogs(true, false, new Upload("banner", "b n.png", png), new Upload("background", "bg.png", png),
                "", new Upload("license", "l.txt")), saved.dialogs());
        assertEquals(4, contents(Files.readAllBytes(bundle.resolve(configFile))));
        assertTrue(Files.readString(bundle.resolve("README.txt")).contains("\n  " + configFile + "\n"));
        assertFalse(Files.readString(bundle.resolve("main.wxs")).contains("upgradeCode"));

        // The commands in the README are the same as in the script.
        String script = Files.readString(bundle.resolve("build.sh"));
        List<String> commands = Files.readString(bundle.resolve("README.txt")).lines().map(String::strip)
                .filter(line -> line.startsWith("wixl -") || line.startsWith("msibuild ") && line.contains(" -q ")
                        || line.startsWith("sha256sum ") && !line.contains(" -c ")).toList();
        assertEquals(4, commands.size());
        commands.forEach(command -> assertTrue(script.contains("\n" + command + "\n"), command));

        run("sh", bundle.resolve("build.sh").toString());
        Path msi = bundle.resolve("setup.msi");
        assertEquals(List.of("A$B.class", "Help.url", "app.exe", "ä.txt"),
                fileNames(msi));
        assertEquals("=-*APP_HOME", table(msi, "Environment").getFirst()[1]);
        assertEquals(List.of("Execution1", "3106", "INSTALLDIR", "\"[INSTALLDIR]bin\\app.exe\" --init"),
                executions(msi).getFirst());
        assertTrue(table(msi, "Control").stream().anyMatch(row -> String.join(" ", row).contains("My license")));
    }

    @Test
    void bundleDoesNotNeedZip() throws Exception {
        assumeWixl();
        InstallerConfig config = config(Scope.PER_USER,
                List.of(new Shortcut("App", ShortcutType.FILE, "bin/app.exe", "", "", "app.ico", null, "")), List.of(),
                List.of(), null, null);

        JsonPath job = run("/api/bundles", config, Map.of(), false);
        Path bundle = unpackBundle(job);

        assertEquals(List.of("bundle.zip", "build.log", "main.wxs"), job.getList("artifacts.file"));
        assertTrue(job.getString("lines.text").contains("No ZIP file was selected"));
        assertTrue(Files.readString(bundle.resolve("README.txt")).contains("No ZIP file was selected"));
        run("sh", bundle.resolve("build.sh").toString());
        assertTrue(Files.exists(bundle.resolve("setup.msi")));
    }

    /** The programs need the installation directory as their working directory, which wixl does not support itself. */
    @ParameterizedTest
    @CsvSource({ "PER_USER,1058,1122", "PER_MACHINE,3106,3170" })
    void runsProgramsAfterTheInstallation(Scope scope, String type, String typeIfErrorsAreIgnored) throws Exception {
        assumeWixl();
        String pip = "-m pip install --force-reinstall --no-index --find-links Lib\\ensurepip\\_bundled pip";
        String special = "\"[INSTALLDIR].\" [1] {y} $(z) <ü> %PATH% & " + "l".repeat(1000);
        InstallerConfig config = TestConfigs.withExecutions(
                config(scope, List.of(), List.of(), List.of(), new Dialogs(true, false, null, null, "", null), null),
                new Execution("Python.exe", pip, FailureMode.CANCEL, true, ""),
                new Execution("b\\python [2].exe", special, FailureMode.CONTINUE, false, ""),
                new Execution("b/python [2].exe", "", null, false, ""));

        // The second program has the same content as the first one, so it is a copy that Windows creates.
        JsonPath job = build(config, Map.of("zip", zip(Map.of("python.exe", "p", "b/python [2].exe", "p"))), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        String escaped = "\"[INSTALLDIR].\" [\\[]1[\\]] [\\{]y[\\}] $(z) <ü> %PATH% & " + "l".repeat(1000);
        String copy = "\"[INSTALLDIR]b\\python [\\[]2[\\]].exe\"";
        assertEquals(List.of(
                List.of("Execution1", type, "INSTALLDIR", "\"[INSTALLDIR]Python.exe\" " + pip),
                List.of("Execution2", typeIfErrorsAreIgnored, "INSTALLDIR", copy + " " + escaped),
                List.of("Execution3", type, "INSTALLDIR", copy)), executions(msi));
        Map<String, List<String>> sequence = table(msi, "InstallExecuteSequence").stream()
                .collect(Collectors.toMap(row -> row[0], row -> List.of(row[1], row[2])));
        for (int i = 0; i < 3; i++) {
            assertEquals(List.of(i == 0 ? "NOT Installed OR REINSTALL" : "NOT Installed", "" + (5500 + i)),
                    sequence.get("Execution" + (i + 1)));
        }
        for (String before : List.of("InstallFiles", "DuplicateFiles", "WriteRegistryValues")) {
            assertTrue(Integer.parseInt(sequence.get(before).get(1)) < 5500, before);
        }
        // Windows cannot undo these ones without administrator rights if a program fails. There may be 99 programs.
        for (String after : List.of("RegisterUser", "RegisterProduct", "PublishFeatures", "PublishProduct",
                "InstallFinalize")) {
            assertTrue(Integer.parseInt(sequence.get(after).get(1)) > 5500 + 98, after);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "PER_USER", "PER_MACHINE" })
    void userCanLeaveOutFeatures(Scope scope) throws Exception {
        assumeWixl();
        Map<String, byte[]> files = Map.of("zip", zip(Map.of("app.exe", "exe", "tools/run.exe", "exe", "tools/a.txt", "same",
                "tools/sub/b.txt", "same", "docs/c.txt", "same", "docs/license/l.txt", "license")),
                "extra", new byte[] { 1 }, "font", TestFonts.font("Feature Test"));

        JsonPath job = build(withFeatures(scope, null), files, false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        // Name, the feature above, title, description, position in the tree, level, directory, attributes
        assertEquals(List.of("Docs|Main|Documentation & Möbel||4|1000||8",
                "Main||My App|The application itself. It is always installed.|1|1||24",
                "Tools|Main|Tools|For the console|2|1||8"),
                table(msi, "Feature").stream().map(row -> String.join("|", row)).sorted().toList());

        Map<String, String> features = table(msi, "FeatureComponents").stream()
                .collect(Collectors.toMap(row -> row[1], row -> row[0])); // fails if a component has several
        assertEquals(table(msi, "Component").stream().map(row -> row[0]).collect(Collectors.toSet()), features.keySet());
        assertEquals(Map.of("app.exe", "Main", "l.txt", "Main", "run.exe", "Tools", "a.txt", "Tools", "c.txt", "Docs",
                "x.txt", "Docs", "Web.url", "Docs", "feature.ttf", "Docs"),
                table(msi, "File").stream().collect(Collectors.toMap(row -> row[2].substring(row[2].indexOf('|') + 1),
                        row -> features.get(row[1]))));
        // Windows leaves out a copy if the original is not installed, so both must belong to the same feature.
        assertEquals(List.of("Tools"), table(msi, "DuplicateFile").stream().filter(row -> row[3].contains("b.txt"))
                .map(row -> features.get(row[1])).toList());
        assertEquals(1, table(msi, "DuplicateFile").size());
        assertEquals(List.of("App:Main", "Help:Docs", "Web:Docs"), table(msi, "Shortcut").stream()
                .map(row -> row[2].substring(row[2].indexOf('|') + 1) + ":" + features.get(row[3])).sorted().toList());
        assertEquals(List.of("[~];[INSTALLDIR]:Main", "[~];[INSTALLDIR]tools:Tools"), table(msi, "Environment").stream()
                .map(row -> row[2] + ":" + features.get(row[3])).sorted().toList());

        // Every feature removes the directories that it has created.
        String docs = table(msi, "Directory").stream().filter(row -> row[2].endsWith("docs")).findFirst().orElseThrow()[0];
        assertEquals(List.of("Docs", "Main"), table(msi, "RemoveFile").stream().filter(row -> row[3].equals(docs))
                .map(row -> features.get(row[1])).sorted().toList());

        Map<String, String> conditions = table(msi, "InstallExecuteSequence").stream()
                .collect(Collectors.toMap(row -> row[0], row -> row[1]));
        assertEquals(List.of("NOT Installed", "&Docs = 3 AND NOT (!Docs >= 3)",
                "(&Tools = 3 AND NOT (!Tools >= 3)) OR (REINSTALL AND !Tools >= 3)"),
                List.of(conditions.get("Execution1"), conditions.get("Execution2"), conditions.get("Execution3")));
        assertTrue(table(msi, "Property").stream().noneMatch(row -> row[0].equals("ARPNOMODIFY")));
    }

    /** With everything that can belong to a feature. */
    private InstallerConfig withFeatures(Scope scope, Dialogs dialogs) {
        InstallerConfig config = config(scope,
                List.of(new Shortcut("App", ShortcutType.FILE, "app.exe", "", "", "", null, ""),
                        new Shortcut("Help", ShortcutType.FILE, "docs/c.txt", "", "", "", null, "Docs"),
                        new Shortcut("Web", ShortcutType.URL, "https://example.org/", "", "", "", null, "Docs")),
                List.of(new EnvironmentVariable("PATH", "[INSTALLDIR]", EnvironmentMode.APPEND, ""),
                        new EnvironmentVariable("PATH", "[INSTALLDIR]tools", EnvironmentMode.APPEND, "Tools")),
                List.of(new ExtraItem("x.txt", false, 1, new Upload("extra", "x.txt"), "Docs"),
                        new ExtraItem("tools/data", true, 0, null, "Tools")),
                dialogs, null);
        config = TestConfigs.withExecutions(config, new Execution("app.exe", "", null, false, ""),
                new Execution("app.exe", "docs", null, false, "Docs"),
                new Execution("tools/run.exe", "", null, true, "Tools"));
        config = TestConfigs.withFonts(config,
                new Font("feature.ttf", 1, new Upload("font", "feature.ttf"), "Docs"));
        return TestConfigs.withFeatureFolders(TestConfigs.withFeatures(config,
                new Feature("Tools", "Tools", "For the console", true),
                new Feature("Docs", "Documentation & Möbel", "", false)),
                "tools", "Tools", "docs", "Docs", "docs/license", "");
    }

    /** Windows allows 1600 components for each feature, so large ones are split into parts that the user does not see. */
    @Test
    void featuresCanHaveManyComponents() throws Exception {
        assumeWixl();
        Map<String, String> files = new LinkedHashMap<>(Map.of("a.txt", "a"));
        for (int i = 0; i < 1700; i++) {
            files.put("docs/" + i + "/b.txt", "content " + i);
        }
        InstallerConfig config = TestConfigs.withFeatureFolders(TestConfigs.withFeatures(
                config(Scope.PER_USER, List.of(), List.of(), List.of(), null, null),
                new Feature("Docs", "Documentation", "", false)), "docs", "Docs");

        JsonPath job = build(config, Map.of("zip", zip(files)), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        Map<String, Long> components = table(msi, "FeatureComponents").stream()
                .collect(Collectors.groupingBy(row -> row[0], Collectors.counting()));
        assertEquals(Set.of("Main", "Docs.1", "Docs.2"), components.keySet());
        assertTrue(components.values().stream().allMatch(count -> count <= 1000), components.toString());
        // Display 0 hides them. They have the same level as the feature, attribute 2 lets them follow it, and 16 does not
        // let users leave them out.
        assertEquals(List.of("Docs.1|Docs|0|1000|18", "Docs.2|Docs|0|1000|18"), table(msi, "Feature").stream()
                .filter(row -> row[0].startsWith("Docs."))
                .map(row -> String.join("|", row[0], row[1], row[4], row[5], row[7])).sorted().toList());
    }

    @Test
    void featureChoiceNeedsTheDialog() throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.withFeatureFolders(TestConfigs.withFeatures(
                config(Scope.PER_USER, List.of(), List.of(), List.of(), new Dialogs(true, false, null, null, "", null),
                        TestConfigs.zip(false, "a.txt", "docs/b.txt")),
                new Feature("Docs", "Documentation", "", true)), "docs", "Docs");
        boolean supported = tools.inspectWixl().orElseThrow().featureDialog();

        List<String> fields = given().contentType("application/json").body(json.writeValueAsString(config))
                .post("/api/validate").then().statusCode(200).extract().path("problems.field");

        assertEquals(supported ? List.of() : List.of("features"), fields);
        given().contentType("application/json").body(json.writeValueAsString(config))
                .post("/api/validate?goal=BUNDLE").then().statusCode(200).body("problems.size()", is(0));
        Path bundle = unpackBundle(run("/api/bundles", config,
                Map.of("zip", zip(Map.of("a.txt", "a", "docs/b.txt", "b"))), false));
        assertTrue(Files.isExecutable(bundle.resolve("build-msitools.sh")));
        assertTrue(Files.readString(bundle.resolve("README.txt")).contains("lets the user select features"));
    }

    /** Windows Installer can only register fonts for all users itself. */
    @ParameterizedTest
    @ValueSource(strings = { "PER_USER", "PER_MACHINE" })
    void installsFonts(Scope scope) throws Exception {
        assumeWixl();
        // The first one has the same content as a file in the ZIP. It still has to be in the font folder.
        byte[] font = TestFonts.font("Tëst [1] $x Bold");
        InstallerConfig config = TestConfigs.withFonts(
                config(scope, List.of(), List.of(), List.of(), new Dialogs(true, false, null, null, "", null), null),
                new Font("Tëst$x.ttf", font.length, new Upload("f1", "Tëst$x.ttf"), ""),
                new Font("other.TTF", font.length, new Upload("f2", "other.TTF"), ""),
                new Font("z.ttf", 1, new Upload("f3", "z.ttf"), ""));
        Map<String, byte[]> files = Map.of("zip", zipBytes(Map.of("a.txt", new byte[1], "fonts/x.ttf", font)),
                "f1", font, "f2", font, "f3", TestFonts.font(new TestFonts.Name[0]));

        JsonPath job = build(config, files, false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        assertTrue(job.getString("lines.text").contains("Adding the font Tëst [1] $x Bold (Tëst$x.ttf)"));
        assertTrue(job.getString("lines.text").contains("Note: other.TTF has the same name"));
        assertFonts(download(job, "setup.msi"), scope);

        // The bundle has to contain everything for the same result.
        Path bundle = unpackBundle(run("/api/bundles", config, files, false));
        assertArrayEquals(font, Files.readAllBytes(bundle.resolve("fonts/Tëst$x.ttf")));
        assertEquals(scope == Scope.PER_MACHINE, Files.exists(bundle.resolve("Font.idt")));
        assertEquals(scope == Scope.PER_MACHINE, Files.readString(bundle.resolve("README.txt")).contains("Font.idt"));
        run("sh", bundle.resolve("build.sh").toString());
        assertFonts(bundle.resolve("setup.msi"), scope);
    }

    private void assertFonts(Path msi, Scope scope) throws Exception {
        assertEquals(List.of("Tëst$x.ttf", "a.txt", "other.TTF", "x.ttf", "z.ttf"), fileNames(msi));
        boolean machine = scope == Scope.PER_MACHINE;
        Map<String, String[]> components = table(msi, "Component").stream()
                .filter(row -> row[2].equals(machine ? "FontsFolder" : "UserFonts"))
                .collect(Collectors.toMap(row -> row[0], row -> row));
        assertEquals(3, components.size());
        Map<String, String> ids = table(msi, "File").stream().filter(row -> components.containsKey(row[1]))
                .collect(Collectors.toMap(row -> row[2].substring(row[2].indexOf('|') + 1), row -> row[0]));
        Set<String> features = table(msi, "FeatureComponents").stream().map(row -> row[1]).collect(Collectors.toSet());
        assertTrue(features.containsAll(components.keySet()));
        if (machine) {
            // Windows reads the names from the fonts, and counts how many packages have them.
            assertEquals(ids.values().stream().map(id -> id + "|").collect(Collectors.toSet()),
                    table(msi, "Font").stream().map(row -> String.join("|", row)).collect(Collectors.toSet()));
            assertTrue(components.values().stream().allMatch(row -> row[3].equals("264")));
            Map<String, Integer> sequence = table(msi, "InstallExecuteSequence").stream()
                    .collect(Collectors.toMap(row -> row[0], row -> Integer.parseInt(row[2])));
            assertTrue(sequence.get("UnregisterFonts") < sequence.get("RemoveFiles"));
            assertTrue(sequence.get("RegisterFonts") > sequence.get("InstallFiles"));
            assertTrue(sequence.get("RegisterFonts") < sequence.get("InstallFinalize"));
        } else {
            String key = "Software\\Microsoft\\Windows NT\\CurrentVersion\\Fonts";
            assertEquals(Map.of("other.TTF", "Tëst [\\[]1[\\]] $x Bold (TrueType)",
                    "Tëst$x.ttf", "Tëst [\\[]1[\\]] $x Bold 2 (TrueType)", "z.ttf", "z (TrueType)"),
                    ids.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, file -> registryRows(msi)
                            .filter(row -> row[2].equals(key) && row[1].equals("1")
                                    && row[4].equals("[#" + file.getValue() + "]"))
                            .map(row -> row[3]).findFirst().orElse(""))));
        }
    }

    private java.util.stream.Stream<String[]> registryRows(Path msi) {
        try {
            return table(msi, "Registry").stream();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void installerCanConsistOfFonts() throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.withFonts(
                config(Scope.PER_MACHINE, List.of(), List.of(), List.of(), null, null),
                new Font("a.ttf", 100, new Upload("f", "a.ttf"), ""));

        JsonPath job = build(config, Map.of("f", TestFonts.font("Test")), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        assertEquals(List.of("a.ttf"), fileNames(download(job, "setup.msi")));
    }

    @Test
    void rejectsFilesThatAreNoFonts() throws Exception {
        InstallerConfig config = TestConfigs.withFonts(config(Scope.PER_USER, List.of(), List.of(), List.of(), null, null),
                new Font("page.ttf", 6, new Upload("f", "page.ttf"), ""));

        JsonPath job = run("/api/bundles", config, Map.of("f", "<html>".getBytes(StandardCharsets.UTF_8)), false);

        assertEquals("FAILED", job.getString("status"));
        assertTrue(job.getString("lines.text").contains("\"page.ttf\" is not a TrueType font for Windows"));
    }

    /** The folders must only be deleted by a successful uninstall, and never by an upgrade. */
    @ParameterizedTest
    @CsvSource({ "PER_USER,1650,1138", "PER_MACHINE,3698,3186" })
    void cleansUpAfterAnUninstall(Scope scope, String type, String typeWithoutRollback) throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.withCleanup(
                config(scope, List.of(), List.of(), List.of(), new Dialogs(true, false, null, null, "", null), null),
                "[INSTALLDIR]Lib", "share\\a & b [1]/ü", "[INSTALLDIR]");

        JsonPath job = build(config, Map.of("zip", zip(Map.of("app.exe", "a", "Lib/x.py", "x"))), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        String delete = ") do rmdir /s /q \"%~fd\" & if exist \"%~fd\" rmdir /s /q \"\\\\?\\%~fd\") & for %d in (";
        String share = "\"[INSTALLDIR]share";
        String above = table(msi, "Directory").stream().filter(row -> row[2].endsWith("Acme")).findFirst().orElseThrow()[0];
        String empty = "\"[INSTALLDIR].\" \"[" + above + "].\") do rmdir \"%~fd\"\"";
        String folders = "/d /s /c \"(for %d in (\"[INSTALLDIR]Lib\" " + share + "\\a & b [\\[]1[\\]]\\ü\"" + delete
                + share + "\\a & b [\\[]1[\\]]\" " + share + "\" " + empty;
        String everything = "/d /s /c \"(for %d in (\"[INSTALLDIR].\"" + delete + empty;
        Map<String, List<String>> actions = table(msi, "CustomAction").stream()
                .collect(Collectors.toMap(row -> row[0], row -> List.of(row).subList(1, 4)));
        assertEquals(List.of("51", "CleanupProgram", "[System64Folder]cmd.exe"), actions.get("SetCleanupProgram"));
        assertEquals(List.of(type, "CleanupProgram", folders), actions.get("Cleanup"));
        assertEquals(List.of(typeWithoutRollback, "CleanupProgram", folders), actions.get("CleanupNoRollback"));
        assertEquals(List.of(type, "CleanupProgram", everything), actions.get("CleanupAll"));
        assertEquals(List.of(typeWithoutRollback, "CleanupProgram", everything), actions.get("CleanupAllNoRollback"));

        Map<String, String> conditions = table(msi, "InstallExecuteSequence").stream()
                .collect(Collectors.toMap(row -> row[0], row -> row[1]));
        String uninstall = "REMOVE=\"ALL\" AND NOT UPGRADINGPRODUCTCODE";
        assertEquals(uninstall + " AND NOT RollbackDisabled", conditions.get("Cleanup"));
        assertEquals(uninstall + " AND RollbackDisabled", conditions.get("CleanupNoRollback"));
        // Not if somebody has installed the application into D:\, for example.
        assertEquals(uninstall + " AND INSTALLDIR ~>> \"\\My App\\\" AND NOT RollbackDisabled", conditions.get("CleanupAll"));
        // The uninstall has to know the directory.
        assertEquals("PREVIOUSDIR AND NOT INSTALLDIR AND Installed", conditions.get("UsePreviousDir"));
        assertTrue(table(msi, "Registry").stream()
                .anyMatch(row -> row[3].equals("regInstallDir") && row[4].equals("[INSTALLDIR]")));
    }

    private List<List<String>> executions(Path msi) throws Exception {
        return table(msi, "CustomAction").stream().filter(row -> row[0].startsWith("Execution"))
                .map(row -> List.of(row).subList(0, 4)).toList();
    }

    @Test
    void usesTheFileNameOfTheUser() throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.withFileName(config(Scope.PER_USER, List.of(),
                List.of(new EnvironmentVariable("APP_HOME", "x", EnvironmentMode.SET, "")), List.of(), null, null),
                "Möbel $HOME `x`.msi");
        String name = "Möbel $HOME `x`";
        Map<String, byte[]> files = Map.of("zip", zip(Map.of("a.txt", "a")));

        JsonPath installer = build(config, files, false);
        JsonPath bundle = run("/api/bundles", config, files, false);

        assertEquals(List.of(name + ".msi", name + ".msi.sha256.txt", name + ".log", "main.wxs"),
                installer.getList("artifacts.downloadName"));
        assertChecksum(installer, download(installer, "setup.msi"), download(installer, "setup.msi.sha256.txt"),
                name + ".msi");
        given().get("/api/jobs/" + installer.getString("id") + "/files/setup.msi.sha256.txt").then()
                .header("Content-Disposition", endsWith("filename*=UTF-8''M%C3%B6bel%20%24HOME%20%60x%60.msi.sha256.txt"));
        given().get("/api/jobs/" + installer.getString("id") + "/files/setup.msi").then().statusCode(200)
                .header("Content-Disposition", endsWith("filename*=UTF-8''M%C3%B6bel%20%24HOME%20%60x%60.msi"));
        assertEquals(name + "-bundle.zip", bundle.getString("artifacts[0].downloadName"));
        run("unzip", "-q", download(bundle, "bundle.zip").toString(), "-d", directory.toString());
        Path sources = directory.resolve(name);
        assertFalse(Files.exists(sources.resolve(name + ".msi.sha256.txt")), "it would never match");
        String output = run("sh", sources.resolve("build.sh").toString());
        String checksum = Files.readString(sources.resolve(name + ".msi.sha256.txt"));
        assertTrue(output.endsWith("\n" + checksum + "Created " + name + ".msi\n"), output);
        assertTrue(run("sh", "-c", "cd \"$1\" && sha256sum -c \"$2\"", "sh", sources.toString(),
                name + ".msi.sha256.txt").endsWith(": OK\n"));
        assertEquals("=-APP_HOME", table(sources.resolve(name + ".msi"), "Environment").getFirst()[1]);
        assertTrue(Files.readString(sources.resolve("README.txt")).contains("The result is " + name + ".msi."));
        assertTrue(Files.readString(sources.resolve("README.txt"))
                .contains("sha256sum -c \"Möbel \\$HOME \\`x\\`.msi.sha256.txt\""));
        assertEquals(name, json.readValue(sources.resolve("My-App-1.2.3.repackage.json").toFile(),
                InstallerConfig.class).fileName());
    }

    @Test
    void createsIconsFromImages() throws Exception {
        assumeWixl();
        InstallerConfig config = config(Scope.PER_USER,
                List.of(new Shortcut("Upload", ShortcutType.FILE, "app.exe", "", "", "", new Upload("icon", "Lo go.png"), ""),
                        new Shortcut("Package", ShortcutType.FILE, "app.exe", "", "", "z/Copy.PNG", null, ""),
                        new Shortcut("Icon", ShortcutType.FILE, "app.exe", "", "", "", new Upload("ico", "i.ico"), "")),
                List.of(), List.of(), null, null);
        byte[] ico = { 0, 0, 1, 0, 0, 0 };
        // The second image is only stored under the name of the first one.
        Map<String, byte[]> files = Map.of("zip", zipBytes(Map.of("app.exe", new byte[1], "a/image.png", png(),
                "z/Copy.PNG", png())), "icon", png(), "ico", ico);

        JsonPath job = run("/api/bundles", config, files, false);
        Path bundle = unpackBundle(job);

        assertTrue(job.getString("lines.text").contains("Converting Lo go.png to an icon with 48, 32, 24, 16 pixels"));
        assertFalse(Files.exists(bundle.resolve("payload/z/Copy.PNG")));
        byte[] converted = Files.readAllBytes(bundle.resolve("assets/shortcut-0.ico"));
        assertEquals(4, converted[4]);
        assertArrayEquals(converted, Files.readAllBytes(bundle.resolve("assets/shortcut-1.ico")));
        assertArrayEquals(ico, Files.readAllBytes(bundle.resolve("assets/shortcut-2.ico")));
        assertArrayEquals(png(), Files.readAllBytes(bundle.resolve("originals/shortcut-0-Lo_go.png")));
        assertFalse(Files.exists(bundle.resolve("originals/shortcut-2-i.ico")));
        run("sh", bundle.resolve("build.sh").toString());
        // Not with table(), because msiinfo would write the icons into the current directory.
        assertEquals(3, run("msiinfo", "streams", bundle.resolve("setup.msi").toString()).lines()
                .filter(name -> name.startsWith("Icon.")).count());
        assertTrue(table(bundle.resolve("setup.msi"), "Shortcut").stream().noneMatch(row -> row[9].isEmpty()));
    }

    /** Without an own icon, the application gets the first one of the start menu. */
    @ParameterizedTest
    @CsvSource({ "Lo go.png,,assets/application.ico", ",img/logo.png,assets/application.ico",
            ",img/app.ico,payload/img/app.ico", ",,assets/shortcut-1.ico" })
    void applicationHasAnIcon(String upload, String path, String source) throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.withIcon(config(Scope.PER_USER,
                List.of(new Shortcut("Default", ShortcutType.FILE, "app.exe", "", "", "", null, ""),
                        new Shortcut("Icon", ShortcutType.FILE, "app.exe", "", "", "", new Upload("ico", "i.ico"), "")),
                List.of(), List.of(), null, null), path, upload == null ? null : new Upload("icon", upload));
        byte[] ico = { 0, 0, 1, 0, 0, 0 };

        Path bundle = unpackBundle(run("/api/bundles", config, Map.of("zip", zipBytes(Map.of("app.exe", new byte[1],
                "img/logo.png", png(), "img/app.ico", ico)), "icon", png(), "ico", ico), false));

        run("sh", bundle.resolve("build.sh").toString());
        String icon = table(bundle.resolve("setup.msi"), "Property").stream()
                .filter(row -> row[0].equals("ARPPRODUCTICON")).map(row -> row[1]).findFirst().orElseThrow();
        assertTrue(Files.readString(bundle.resolve("main.wxs"))
                .contains("<Icon Id=\"" + icon + "\" SourceFile=\"" + source + "\"/>"));
        assertTrue(run("msiinfo", "streams", bundle.resolve("setup.msi").toString()).contains("Icon." + icon));
        // Converted icons have several sizes.
        assertEquals(source.equals("assets/application.ico") ? 4 : 0, Files.readAllBytes(bundle.resolve(source))[4]);
        assertEquals(upload != null, Files.exists(bundle.resolve("originals/application-Lo_go.png")));
        // The entries of the start menu keep their own icons.
        assertEquals(List.of(true, false), table(bundle.resolve("setup.msi"), "Shortcut").stream()
                .sorted(java.util.Comparator.comparing(row -> row[2])).map(row -> row[9].isEmpty()).toList());
    }

    @Test
    void storesIdenticalFilesOnce() throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.with(config(Scope.PER_USER,
                List.of(new Shortcut("App", ShortcutType.FILE, "b/copy.exe", "", "", "z/copy.ico", null, "")), List.of(),
                List.of(new ExtraItem("extra/x.txt", false, 4, new Upload("extra", "x.txt"), "")), null, null),
                new Packaging(Duplicates.ONCE, null, false, false));
        byte[] zip = zip(Map.of("a/app.exe", "same", "b/copy.exe", "same", "b/other.txt", "other", "empty1", "",
                "empty2", "", "a/app.ico", "icon", "z/copy.ico", "icon"));

        JsonPath job = build(config, Map.of("zip", zip, "extra", "same".getBytes(StandardCharsets.UTF_8)), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        assertEquals(List.of("app.exe", "app.ico", "empty1", "empty2", "other.txt"), fileNames(msi));
        Map<String, String> files = table(msi, "File").stream().collect(Collectors.toMap(
                row -> row[2].substring(row[2].indexOf('|') + 1), row -> row[0]));
        List<String[]> copies = table(msi, "DuplicateFile");
        assertEquals(List.of("copy.exe", "copy.ico", "x.txt"), copies.stream().map(row -> row[3]).sorted().toList());
        copies.forEach(row -> assertEquals(files.get(row[3].equals("copy.ico") ? "app.ico" : "app.exe"), row[2]));
        List<String> directories = table(msi, "Directory").stream().map(row -> row[0]).toList();
        List<String> components = table(msi, "Component").stream().map(row -> row[0]).toList();
        copies.forEach(row -> assertTrue(directories.contains(row[4]) && components.contains(row[1])));
        // The directory "z" only has a copy and has to be created. Its parents are only removed together with it.
        assertEquals(List.of("Acme", "My App", "extra", "z"), createdDirectories(msi));
        // The original has to be there before the copy is created or deleted.
        Map<String, Integer> sequence = table(msi, "InstallExecuteSequence").stream()
                .collect(Collectors.toMap(row -> row[0], row -> Integer.parseInt(row[2])));
        assertTrue(sequence.get("InstallFiles") < sequence.get("DuplicateFiles"));
        assertTrue(sequence.get("RemoveDuplicateFiles") < sequence.get("RemoveFiles"));

        Path bundle = unpackBundle(run("/api/bundles", config,
                Map.of("zip", zip, "extra", "same".getBytes(StandardCharsets.UTF_8)), false));
        assertTrue(Files.exists(bundle.resolve("payload/a/app.exe")));
        assertFalse(Files.exists(bundle.resolve("payload/b/copy.exe")));
        run("sh", bundle.resolve("build.sh").toString());
        assertEquals(3, table(bundle.resolve("setup.msi"), "DuplicateFile").size());
    }

    @Test
    void removesDebugSymbols() throws Exception {
        assumeWixl();
        byte[] x64 = program("x64.exe");
        byte[] x86 = program("x86.dll");
        byte[] signed = program("signed.exe");
        byte[] installer = java.util.Arrays.copyOf(x64, x64.length + 10);
        installer[installer.length - 1] = 1;
        byte[] catalog = { 0x30, 0x20, 0x06, 0x09, 0x2B, 0x06, 0x01, 0x04, 0x01, (byte) 0x82, 0x37, 0x0A, 0x01 };
        byte[] pdb = "Microsoft C/C++ MSF 7.00\r\n".getBytes(StandardCharsets.US_ASCII);
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("bin/x64.exe", x64);
        files.put("bin/copy.exe", x64);
        files.put("bin/older.exe", withWritableImports(x64));
        files.put("bin/X86.DLL", x86);
        files.put("bin/signed.exe", signed);
        files.put("bin/installer.exe", installer);
        files.put("bin/script.exe", "#!/bin/sh".getBytes(StandardCharsets.US_ASCII));
        files.put("bin/app.pdb", pdb);
        files.put("bin/protein.pdb", "HEADER    PLANT PROTEIN".getBytes(StandardCharsets.US_ASCII));
        files.put("bin/other.x64", x86);
        files.put("driver/app.cat", catalog);
        files.put("driver/amd64/x64.exe", x64);
        InstallerConfig config = TestConfigs.with(config(Scope.PER_USER, List.of(), List.of(), List.of(), null, null),
                new Packaging(Duplicates.EACH, null, false, false));
        InstallerConfig enabled = TestConfigs.with(config, new Packaging(Duplicates.EACH, null, true, true));

        JsonPath job = run("/api/bundles", enabled, Map.of("zip", zipBytes(files)), false);

        Path payload = unpackBundle(job).resolve("payload");
        for (String changed : List.of("bin/x64.exe", "bin/copy.exe", "bin/older.exe", "bin/X86.DLL")) {
            assertTrue(Files.size(payload.resolve(changed)) < files.get(changed).length * 3 / 4, changed);
        }
        assertArrayEquals(Files.readAllBytes(payload.resolve("bin/x64.exe")),
                Files.readAllBytes(payload.resolve("bin/copy.exe")), "reproducible");
        assertFalse(Files.exists(payload.resolve("bin/app.pdb")));
        for (String same : List.of("bin/signed.exe", "bin/installer.exe", "bin/script.exe", "bin/protein.pdb",
                "bin/other.x64", "driver/app.cat", "driver/amd64/x64.exe")) {
            assertArrayEquals(files.get(same), Files.readAllBytes(payload.resolve(same)), same);
        }
        String log = job.getString("lines.text");
        assertTrue(log.contains("Left out 1 files with MSVC debug symbols"), log);
        assertTrue(log.contains("Not changed: bin/signed.exe is signed"), log);
        assertTrue(log.contains("Not changed: bin/installer.exe contains additional data"), log);
        assertTrue(log.contains("Not changed: driver/amd64/x64.exe because it may be signed by a security catalog"), log);
        assertTrue(log.contains("Removed debug information from 4 programs"), log);

        // Without the options nothing changes.
        Files.move(payload.getParent(), directory.resolve("first"));
        Path unchanged = unpackBundle(run("/api/bundles", config, Map.of("zip", zipBytes(files)), false));
        for (var file : files.entrySet()) {
            assertArrayEquals(file.getValue(), Files.readAllBytes(unchanged.resolve("payload/" + file.getKey())));
        }
    }

    /** The other files are created from the stored one, so it must not be changed if one of them must not. */
    @Test
    void keepsDebugSymbolsOfFileWithProtectedCopy() throws Exception {
        assumeWixl();
        byte[] x64 = program("x64.exe");
        byte[] x86 = program("x86.dll");
        InstallerConfig config = TestConfigs.with(config(Scope.PER_USER, List.of(), List.of(), List.of(), null, null),
                new Packaging(Duplicates.ONCE, null, true, true));
        Map<String, byte[]> files = Map.of("a.exe", x64, "b.bin", x64, "c.dll", x86, "d.dll", x86, "e.pdb",
                "Microsoft C/C++ MSF 7.00\r\n".getBytes(StandardCharsets.US_ASCII));

        JsonPath job = build(config, Map.of("zip", zipBytes(files)), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        assertTrue(job.getString("lines.text").contains("Not changed: a.exe because the identical file b.bin is not"));
        Path msi = download(job, "setup.msi");
        Map<String, Integer> sizes = table(msi, "File").stream()
                .collect(Collectors.toMap(row -> row[2], row -> Integer.parseInt(row[3])));
        assertEquals(Set.of("a.exe", "c.dll"), sizes.keySet());
        assertEquals(x64.length, sizes.get("a.exe"));
        assertTrue(sizes.get("c.dll") < x86.length);
    }

    @Test
    void packageCannotConsistOfDebugSymbols() throws Exception {
        InstallerConfig config = TestConfigs.with(config(Scope.PER_USER, List.of(), List.of(), List.of(), null, null),
                new Packaging(null, null, true, false));

        JsonPath job = build(config, Map.of("zip", zip(Map.of("a.pdb", "Microsoft C/C++ MSF 7.00\r\n"))), false);

        assertEquals("FAILED", job.getString("status"));
        assertTrue(job.getString("lines.text").contains("there are no files to install"));
    }

    @Test
    void acceptsConfigurationsWithoutNewSettings() {
        given().contentType("application/json").body("{\"packaging\":{\"cabinets\":\"AUTO\"}}")
                .post("/api/configuration").then().statusCode(200).body("packaging.stripDebug", is(false))
                .body("packaging.duplicates", is("ONCE")).body("features.size()", is(0))
                .body("featureFolders.size()", is(0));
    }

    @Test
    void separateCabinetsNeedPatchedWixl() throws Exception {
        assumeWixl();
        InstallerConfig config = TestConfigs.with(config(Scope.PER_USER, List.of(), List.of(), List.of(), null,
                TestConfigs.zip(false, "a.txt")), new Packaging(null, Cabinets.SEPARATE, false, false));
        boolean supported = tools.inspectWixl().orElseThrow().severalCabinets();

        List<String> fields = given().contentType("application/json").body(json.writeValueAsString(config))
                .post("/api/validate").then().statusCode(200).extract().path("problems.field");

        assertEquals(supported ? List.of() : List.of("packaging.cabinets"), fields);
        Path bundle = unpackBundle(run("/api/bundles", config, Map.of("zip", zip(Map.of("a.txt", "a"))), false));
        assertTrue(Files.isExecutable(bundle.resolve("build-msitools.sh")));
        assertTrue(Files.readString(bundle.resolve("README.txt")).contains("keep all of them in the same directory"));
    }

    @Test
    void directoryChoiceNeedsTheDialog() throws Exception {
        assumeWixl();
        InstallerConfig config = config(Scope.PER_USER, List.of(), List.of(), List.of(),
                new Dialogs(true, true, null, null, "", null), TestConfigs.zip(false, "a.txt"));
        boolean supported = tools.inspectWixl().orElseThrow().directoryDialog();

        List<String> fields = given().contentType("application/json").body(json.writeValueAsString(config))
                .post("/api/validate").then().statusCode(200).extract().path("problems.field");
        JsonPath job = build(config, Map.of("zip", zip(Map.of("a.txt", "a"))), false);

        assertEquals(supported ? List.of() : List.of("dialogs.directoryChoice"), fields);
        assertEquals(supported ? "SUCCEEDED" : "FAILED", job.getString("status"));
        // The bundle may be built somewhere else.
        given().contentType("application/json").body(json.writeValueAsString(config))
                .post("/api/validate?goal=BUNDLE").then().statusCode(200).body("problems.size()", is(0));
        Path bundle = unpackBundle(run("/api/bundles", config, Map.of("zip", zip(Map.of("a.txt", "a"))), false));
        assertTrue(Files.isExecutable(bundle.resolve("build-msitools.sh")));
        assertTrue(Files.readString(bundle.resolve("README.txt")).contains("sh build-msitools.sh"));
    }

    /** The file has to be right for a file with this name, and the log has to contain the same checksum. */
    protected static void assertChecksum(JsonPath job, Path msi, Path checksumFile, String name) throws Exception {
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(msi)));
        assertEquals(checksum + "  " + name + "\n", Files.readString(checksumFile));
        assertTrue(job.getList("lines.text").contains("SHA256 of " + name + ": " + checksum));
    }

    protected Path unpackBundle(JsonPath job) throws Exception {
        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        // Not with Java, because unzip is what users have, and it is less tolerant with the encoding of names.
        run("unzip", "-q", download(job, "bundle.zip").toString(), "-d", directory.toString());
        assertTrue(Files.isExecutable(directory.resolve("My-App-1.2.3-" + job.getString("arch") + "/build.sh")));
        return directory.resolve("My-App-1.2.3-" + job.getString("arch"));
    }

    @Test
    void failedBuildOnlyOffersLogs() throws Exception {
        InstallerConfig config = config(Scope.PER_USER,
                List.of(new Shortcut("App", ShortcutType.FILE, "missing.exe", "", "", "", null, "")), List.of(), List.of(),
                null, null);

        JsonPath job = build(config, Map.of("zip", zip(Map.of("a.txt", "a"))), false);

        assertEquals("FAILED", job.getString("status"));
        assertTrue(job.getList("lines.findAll { it.stream == 'STDERR' }.text").toString().contains("missing.exe"));
        assertEquals(List.of("build.log"), job.getList("artifacts.file"));
        assertTrue(Files.readString(download(job, "build.log")).contains("missing.exe"));
        given().get("/api/jobs/" + job.getString("id") + "/files/setup.msi").then().statusCode(404);
    }

    @Test
    void acceptsManyFiles() throws Exception {
        List<ExtraItem> extras = new java.util.ArrayList<>();
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int i = 0; i < 1500; i++) {
            extras.add(new ExtraItem("d/" + i + ".txt", false, 1, new Upload("u" + i, i + ".txt"), ""));
            files.put("u" + i, new byte[] { 1 });
        }

        JsonPath job = build(config(Scope.PER_USER, List.of(), List.of(), extras, null, null), files, true);

        assertTrue(job.getString("lines.text").contains("Unpacking 1500 files"));
    }

    /** An enabled button without an event does nothing when it is clicked, see MSITOOLS.md. */
    protected void assertButtonsWork(Path msi) throws Exception {
        Set<String> withEvent = table(msi, "ControlEvent").stream().map(row -> row[0] + "." + row[1])
                .collect(Collectors.toSet());
        Set<String> enabledLater = table(msi, "ControlCondition").stream().filter(row -> row[2].equals("Enable"))
                .map(row -> row[0] + "." + row[1]).collect(Collectors.toSet());
        List<String> buttons = table(msi, "Control").stream().filter(row -> row[2].equals("PushButton"))
                .filter(row -> !row[7].isEmpty() && (Integer.parseInt(row[7]) & 2) != 0
                        || enabledLater.contains(row[0] + "." + row[1]))
                .map(row -> row[0] + "." + row[1]).toList();
        assertFalse(buttons.isEmpty());
        assertEquals(List.of(), buttons.stream().filter(button -> !withEvent.contains(button)).toList());
    }

    protected static void assumeWixl() {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/wixl")), "wixl is not installed");
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/unzip")), "unzip is not installed");
    }

    protected JsonPath build(InstallerConfig config, Map<String, byte[]> files, boolean stripRoot) throws Exception {
        return run("/api/jobs", config, files, stripRoot);
    }

    protected JsonPath run(String url, InstallerConfig config, Map<String, byte[]> files, boolean stripRoot)
            throws Exception {
        InstallerConfig complete = TestConfigs.with(config, "zip", new Zip("app.zip", stripRoot, List.of()));
        var request = given().multiPart("config", "config.json", json.writeValueAsBytes(complete), "application/json");
        files.forEach((key, content) -> request.multiPart(key, key, content));
        String id = request.post(url).then().statusCode(200).extract().path("id");
        for (int i = 0; i < 1200; i++) {
            JsonPath state = given().get("/api/jobs/" + id).then().statusCode(200).extract().jsonPath();
            if (state.getBoolean("finished")) {
                Map<String, Object> result = new LinkedHashMap<>(state.getMap("$"));
                result.put("id", id);
                result.put("arch", config.arch().name().toLowerCase());
                return JsonPath.from(json.writeValueAsString(result));
            }
            Thread.sleep(100);
        }
        throw new AssertionError("The build does not finish");
    }

    protected Path download(JsonPath job, String file) throws IOException {
        byte[] content = given().get("/api/jobs/" + job.getString("id") + "/files/" + file).then().statusCode(200)
                .extract().asByteArray();
        return Files.write(directory.resolve(file), content);
    }

    private List<String> createdDirectories(Path msi) throws Exception {
        List<String> ids = table(msi, "CreateFolder").stream().map(row -> row[0]).toList();
        return table(msi, "Directory").stream().filter(row -> ids.contains(row[0]))
                .map(row -> row[2].substring(row[2].indexOf('|') + 1)).sorted().toList();
    }

    /** Newer versions of wixl also write short names: abcdefgh.txt|long name.txt */
    protected List<String> fileNames(Path msi) throws Exception {
        return table(msi, "File").stream().map(row -> row[2].substring(row[2].indexOf('|') + 1)).sorted().toList();
    }

    protected List<String[]> table(Path msi, String name) throws Exception {
        return run("msiinfo", "export", msi.toString(), name).lines().skip(3).map(line -> line.split("\t", -1))
                .toList();
    }

    protected String run(String... command) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command);
        // For the script of the bundle, so that it uses the same tools.
        builder.environment().put("REPACKAGE_MSITOOLS_HOME", settings.msitoolsHome().toAbsolutePath().toString());
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor());
        return output;
    }

    protected static byte[] zip(Map<String, String> files) throws IOException {
        Map<String, byte[]> contents = new LinkedHashMap<>();
        files.forEach((name, content) -> contents.put(name, content.getBytes(StandardCharsets.UTF_8)));
        return zipBytes(contents);
    }

    private static byte[] zipBytes(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(result)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
            }
        }
        return result.toByteArray();
    }

    /** As older versions of MinGW create them. */
    private static byte[] withWritableImports(byte[] program) {
        byte[] result = program.clone();
        int name = new String(result, StandardCharsets.ISO_8859_1).indexOf(".idata");
        result[name + 39] = (byte) 0xC0;
        return result;
    }

    private static byte[] program(String name) throws IOException {
        return Files.readAllBytes(Path.of("src/test/resources/programs", name));
    }

    private static byte[] png() throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(50, 6, BufferedImage.TYPE_INT_RGB), "png", result);
        return result.toByteArray();
    }
}
