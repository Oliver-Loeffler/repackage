package org.repackage;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.repackage.TestConfigs.config;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.inject.Inject;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.*;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import tools.jackson.databind.json.JsonMapper;

/** Runs the whole application with the real wixl. The tests that need it are skipped if it is not installed. */
@QuarkusTest
class PackagingTest {

    @Inject
    JsonMapper json;

    @TempDir
    Path directory;

    @Test
    void servesThePage() {
        given().get("/").then().statusCode(200).body(containsString("Installer UUID"), containsString("[INSTALLDIR]"));
    }

    @Test
    void savedConfigurationCanBeOpenedAgain() throws Exception {
        InstallerConfig config = config(Scope.PER_USER, List.of(),
                List.of(new EnvironmentVariable("OPTS", "--a -->\"<&$x", EnvironmentMode.SET)), List.of(),
                new Dialogs(true, null, null, "Line 1\nLine --- 2", null), TestConfigs.zip(true, "app/a.txt"));

        String wxs = given().contentType("application/json").body(json.writeValueAsString(config)).post("/api/wxs")
                .then().statusCode(200).header("Content-Disposition", containsString("main.wxs")).extract().asString();

        // The same expression as in app.js.
        Matcher matcher = Pattern.compile("<!--repackage-config\\r?\\n([\\s\\S]*?)\\r?\\n-->").matcher(wxs);
        assertTrue(matcher.find(), wxs);
        assertEquals(config, json.readValue(matcher.group(1), InstallerConfig.class));
        javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new org.xml.sax.InputSource(new java.io.StringReader(wxs)));
    }

    @Test
    void savesIncompleteConfiguration() {
        given().contentType("application/json").body("{}").post("/api/wxs").then().statusCode(200);
        given().contentType("application/json").body("{}").post("/api/validate").then().statusCode(200)
                .body("problems.field", hasItem("version"));
    }

    @Test
    void buildsInstallerForUser() throws Exception {
        assumeWixl();
        InstallerConfig config = config(Scope.PER_USER,
                List.of(new Shortcut("Möbel", ShortcutType.FILE, "bin/app.exe", "--home \"[INSTALLDIR]\"", "Descr",
                        "", new Upload("icon", "app.ico")),
                        new Shortcut("Help", ShortcutType.URL, "https://example.org/?a=1&b=2", "", "", "", null)),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET),
                        new EnvironmentVariable("PATH", "[INSTALLDIR]bin", EnvironmentMode.APPEND)),
                List.of(new ExtraItem("conf/app.properties", false, 3, new Upload("extra", "x.properties")),
                        new ExtraItem("logs", true, 0, null)),
                new Dialogs(true, new Upload("banner", "b.png"), null, "My license", null), null);

        JsonPath job = build(config, Map.of(
                "zip", zip(Map.of("app-1/bin/app.exe", "exe", "app-1/conf/app.properties", "old",
                        "app-1/lib/A$B.class", "", "app-1/Grüße.txt", "hi")),
                "icon", new byte[] { 0, 0, 1, 0, 0, 0 },
                "extra", "new".getBytes(StandardCharsets.UTF_8),
                "banner", png()), true);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        Path msi = download(job, "setup.msi");
        assertEquals(List.of("A$B.class", "Grüße.txt", "Help.url", "app.exe", "app.properties"),
                table(msi, "File").stream().map(row -> row[2]).sorted().toList());
        Map<String, String> variables = table(msi, "Environment").stream()
                .collect(Collectors.toMap(row -> row[1], row -> row[2]));
        assertEquals(Map.of("=-APP_HOME", "[INSTALLDIR]", "=-PATH", "[~];[INSTALLDIR]bin"), variables);
        assertEquals(List.of("[INSTALLDIR]Links\\Help.url", "[INSTALLDIR]bin\\app.exe"),
                table(msi, "Shortcut").stream().map(row -> row[4]).sorted().toList());
        assertTrue(table(msi, "Property").stream().noneMatch(row -> row[0].equals("ALLUSERS")));
        assertTrue(run("msiinfo", "suminfo", msi.toString()).contains("Template: x64;1033"));
        assertTrue(table(msi, "Component").stream().allMatch(row -> (Integer.parseInt(row[3]) & 256) != 0), "64-bit");
        assertTrue(table(msi, "Control").stream().anyMatch(row -> String.join(" ", row).contains("My license")));
        assertTrue(Files.size(download(job, "build.log")) > 0);
        assertTrue(Files.readString(download(job, "main.wxs")).contains("LocalAppDataFolder"));
    }

    @Test
    void buildsInstallerForMachine() throws Exception {
        assumeWixl();
        InstallerConfig config = config(Scope.PER_MACHINE, List.of(),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET)), List.of(),
                new Dialogs(true, null, null, "", null), null);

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
    }

    @ParameterizedTest
    @CsvSource({ "PER_USER,LocalAppDataFolder", "PER_MACHINE,ProgramFilesFolder" })
    void buildsX86InstallerIfDesired(Scope scope, String folder) throws Exception {
        assumeWixl();
        InstallerConfig config = new InstallerConfig("My App", "Acme", "1.2.3", TestConfigs.UPGRADE_CODE, scope,
                Arch.X86, UserLocation.LOCAL, "", "", null, null, null, null, null);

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
        InstallerConfig config = config(Scope.PER_MACHINE,
                List.of(new Shortcut("App", ShortcutType.FILE, "bin/app.exe", "", "", "", new Upload("icon", "app.ico")),
                        new Shortcut("Help", ShortcutType.URL, "https://example.org/", "", "", "", null)),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET)),
                List.of(new ExtraItem("cönf/ä.txt", false, 3, new Upload("extra", "x.txt"))),
                new Dialogs(true, new Upload("banner", "b n.png"), new Upload("background", "bg.png"), "",
                        new Upload("license", "l.txt")),
                null);
        byte[] license = "My license".getBytes(StandardCharsets.UTF_8);

        Path bundle = unpackBundle(run("/api/bundles", config, Map.of(
                "zip", zip(Map.of("app/bin/app.exe", "exe", "app/A$B.class", "")),
                "icon", new byte[] { 0, 0, 1, 0, 0, 0 }, "extra", "new".getBytes(StandardCharsets.UTF_8),
                "banner", png(), "background", png(), "license", license), true));

        assertEquals("new", Files.readString(bundle.resolve("payload/cönf/ä.txt")));
        assertEquals("My license", Files.readString(bundle.resolve("originals/license-l.txt")));
        assertArrayEquals(png(),
                Files.readAllBytes(bundle.resolve("originals/banner-b_n.png")));
        assertTrue(Files.exists(bundle.resolve("originals/background-bg.png")));
        assertTrue(Files.exists(bundle.resolve("ui/bitmaps/dlgbmp.bmp")));

        // The commands in the README are the same as in the script.
        String script = Files.readString(bundle.resolve("build.sh"));
        List<String> commands = Files.readString(bundle.resolve("README.txt")).lines().map(String::strip)
                .filter(line -> line.startsWith("wixl -") || line.startsWith("msibuild ") && line.contains(" -q ")).toList();
        assertEquals(2, commands.size());
        commands.forEach(command -> assertTrue(script.contains("\n" + command + "\n"), command));

        run("sh", bundle.resolve("build.sh").toString());
        Path msi = bundle.resolve("setup.msi");
        assertEquals(List.of("A$B.class", "Help.url", "app.exe", "ä.txt"),
                table(msi, "File").stream().map(row -> row[2]).sorted().toList());
        assertEquals("=-*APP_HOME", table(msi, "Environment").getFirst()[1]);
        assertTrue(table(msi, "Control").stream().anyMatch(row -> String.join(" ", row).contains("My license")));
    }

    @Test
    void bundleDoesNotNeedZip() throws Exception {
        assumeWixl();
        InstallerConfig config = config(Scope.PER_USER,
                List.of(new Shortcut("App", ShortcutType.FILE, "bin/app.exe", "", "", "app.ico", null)), List.of(),
                List.of(), null, null);

        Path bundle = unpackBundle(run("/api/bundles", config, Map.of(), false));

        assertTrue(Files.readString(bundle.resolve("README.txt")).contains("No ZIP file was selected"));
        run("sh", bundle.resolve("build.sh").toString());
        assertTrue(Files.exists(bundle.resolve("setup.msi")));
    }

    private Path unpackBundle(JsonPath job) throws Exception {
        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        // Not with Java, because unzip is what users have, and it is less tolerant with the encoding of names.
        run("unzip", "-q", download(job, "bundle.zip").toString(), "-d", directory.toString());
        assertTrue(Files.isExecutable(directory.resolve("My-App-1.2.3-" + job.getString("arch") + "/build.sh")));
        return directory.resolve("My-App-1.2.3-" + job.getString("arch"));
    }

    @Test
    void failedBuildOnlyOffersLogs() throws Exception {
        InstallerConfig config = config(Scope.PER_USER,
                List.of(new Shortcut("App", ShortcutType.FILE, "missing.exe", "", "", "", null)), List.of(), List.of(),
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
            extras.add(new ExtraItem("d/" + i + ".txt", false, 1, new Upload("u" + i, i + ".txt")));
            files.put("u" + i, new byte[] { 1 });
        }

        JsonPath job = build(config(Scope.PER_USER, List.of(), List.of(), extras, null, null), files, true);

        assertTrue(job.getString("lines.text").contains("Unpacking 1500 files"));
    }

    private static void assumeWixl() {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/wixl")), "wixl is not installed");
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/unzip")), "unzip is not installed");
    }

    private JsonPath build(InstallerConfig config, Map<String, byte[]> files, boolean stripRoot) throws Exception {
        return run("/api/jobs", config, files, stripRoot);
    }

    private JsonPath run(String url, InstallerConfig config, Map<String, byte[]> files, boolean stripRoot)
            throws Exception {
        InstallerConfig complete = new InstallerConfig(config.name(), config.manufacturer(), config.version(),
                config.upgradeCode(), config.scope(), config.arch(), config.userLocation(), config.subdirectory(),
                config.startMenuFolder(), config.shortcuts(), config.environment(), config.extras(), config.dialogs(),
                new Zip("app.zip", stripRoot, List.of()));
        var request = given().multiPart("config", "config.json", json.writeValueAsBytes(complete), "application/json");
        files.forEach((key, content) -> request.multiPart(key, key, content));
        String id = request.post(url).then().statusCode(200).extract().path("id");
        for (int i = 0; i < 300; i++) {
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

    private Path download(JsonPath job, String file) throws IOException {
        byte[] content = given().get("/api/jobs/" + job.getString("id") + "/files/" + file).then().statusCode(200)
                .extract().asByteArray();
        return Files.write(directory.resolve(file), content);
    }

    private static List<String[]> table(Path msi, String name) throws Exception {
        return run("msiinfo", "export", msi.toString(), name).lines().skip(3).map(line -> line.split("\t", -1))
                .toList();
    }

    private static String run(String... command) throws Exception {
        Process process = new ProcessBuilder(command).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor());
        return output;
    }

    private static byte[] zip(Map<String, String> files) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(result)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return result.toByteArray();
    }

    private static byte[] png() throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(50, 6, BufferedImage.TYPE_INT_RGB), "png", result);
        return result.toByteArray();
    }
}
