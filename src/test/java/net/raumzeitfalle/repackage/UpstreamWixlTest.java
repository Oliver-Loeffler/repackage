package net.raumzeitfalle.repackage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static net.raumzeitfalle.repackage.TestConfigs.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.*;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.path.json.JsonPath;

/** The same tests with the result of scripts/build-msitools.sh, and those for the features that only this has. */
@QuarkusTest
@TestProfile(UpstreamWixlTest.UpstreamTools.class)
class UpstreamWixlTest extends PackagingTest {

    private static final String HOME = Optional.ofNullable(System.getenv("REPACKAGE_MSITOOLS_HOME"))
            .orElse(System.getProperty("user.home") + "/.local/share/repackage/msitools");

    public static class UpstreamTools implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("repackage.msitools-home", HOME);
        }
    }

    @BeforeAll
    static void assumeUpstreamTools() {
        assumeTrue(Files.isExecutable(Path.of(HOME, "bin/wixl")), "scripts/build-msitools.sh was not run");
    }

    @ParameterizedTest
    @CsvSource({ "'',My-App-1.2.3-x64", "Möbel & Co,Möbel & Co" })
    void separateCabinetsAreDownloadedTogether(String fileName, String expected) throws Exception {
        InstallerConfig config = TestConfigs.with(config(Scope.PER_USER, List.of(),
                List.of(new EnvironmentVariable("APP_HOME", "x", EnvironmentMode.SET)), List.of(), null, null),
                new Packaging(null, Cabinets.SEPARATE, false, false));

        JsonPath job = build(TestConfigs.withFileName(config, fileName),
                Map.of("zip", zip(Map.of("a.txt", "a", "b/ü.txt", "b"))), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        assertEquals(List.of("installer.zip", "setup.msi.sha256.txt", "build.log", "main.wxs"),
                job.getList("artifacts.file"));
        assertEquals(expected + "-installer.zip", job.getString("artifacts[0].downloadName"));
        run("unzip", "-q", download(job, "installer.zip").toString(), "-d", directory.toString());
        Path installer = directory.resolve(expected);
        assertEquals("cab1.cab", table(installer.resolve(expected + ".msi"), "Media").getFirst()[3]);
        assertEquals("=-APP_HOME", table(installer.resolve(expected + ".msi"), "Environment").getFirst()[1]);
        assertEquals(2, cabinetFiles(installer.resolve("cab1.cab")));
        assertEquals(expected + ".msi.sha256.txt", job.getString("artifacts[1].downloadName"));
        for (Path checksum : List.of(installer.resolve(expected + ".msi.sha256.txt"),
                download(job, "setup.msi.sha256.txt"))) {
            assertChecksum(job, installer.resolve(expected + ".msi"), checksum, expected + ".msi");
        }
    }

    /** More files than one cabinet is used for, and more components than a feature can have. */
    @Test
    void largePackageHasSeveralCabinetsAndFeatures() throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < 31_500; i++) {
            files.put("directory " + i / 25 + "/file with a long name " + i + ".txt", "content " + (i < 100 ? 0 : i));
        }

        JsonPath job = build(TestConfigs.with(config(Scope.PER_USER, List.of(), List.of(), List.of(), null, null),
                new Packaging(null, Cabinets.SEPARATE, false, false)), Map.of("zip", zip(files)), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        run("unzip", "-q", download(job, "installer.zip").toString(), "-d", directory.toString());
        Path installer = directory.resolve("My-App-1.2.3-x64");
        Path msi = installer.resolve("My-App-1.2.3-x64.msi");
        assertEquals(99, table(msi, "DuplicateFile").size());
        List<Integer> sequences = table(msi, "File").stream().map(row -> Integer.parseInt(row[7])).sorted().toList();
        assertEquals(java.util.stream.IntStream.rangeClosed(1, 31_401).boxed().toList(), sequences);
        assertEquals(List.of("30000", "31401"), table(msi, "Media").stream().map(row -> row[1]).toList());
        assertEquals(30_000, cabinetFiles(installer.resolve("cab1.cab")));
        assertEquals(1_401, cabinetFiles(installer.resolve("cab2.cab")));
        Map<String, Long> components = table(msi, "FeatureComponents").stream()
                .collect(Collectors.groupingBy(row -> row[0], Collectors.counting()));
        assertEquals(table(msi, "Component").size(), components.values().stream().mapToLong(n -> n).sum());
        assertTrue(components.values().stream().allMatch(n -> n <= 1600), components.toString());
    }

    private static int cabinetFiles(Path cabinet) throws Exception {
        java.nio.ByteBuffer header = java.nio.ByteBuffer.wrap(Files.readAllBytes(cabinet))
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        return Short.toUnsignedInt(header.getShort(28));
    }

    @ParameterizedTest
    @CsvSource({ "PER_USER,1,''", "PER_MACHINE,2,''", "PER_USER,1,My license" })
    void userCanChooseTheDirectory(Scope scope, String registryRoot, String license) throws Exception {
        InstallerConfig config = config(scope, List.of(),
                List.of(new EnvironmentVariable("APP_HOME", "[INSTALLDIR]", EnvironmentMode.SET)), List.of(),
                new Dialogs(true, true, null, null, license, null), null);

        JsonPath job = build(config, Map.of("zip", zip(Map.of("a.txt", "a"))), false);

        assertEquals("SUCCEEDED", job.getString("status"), () -> job.getString("lines.text"));
        assertEquals(List.of(), job.getList("lines.findAll { it.stream == 'STDERR' }.text"));
        assertTrue(job.getString("lines.text").contains(HOME + "/bin/wixl"));
        Path msi = download(job, "setup.msi");
        List<String> dialogs = table(msi, "Dialog").stream().map(row -> row[0]).toList();
        assertTrue(dialogs.containsAll(List.of("InstallDirDlg", "BrowseDlg")), dialogs.toString());
        assertEquals(!license.isEmpty(), dialogs.contains("LicenseAgreementDlg"));
        assertButtonsWork(msi);
        assertEquals(List.of("SetTargetPath", "EndDialog"), table(msi, "ControlEvent").stream()
                .filter(row -> row[0].equals("BrowseDlg") && row[1].equals("OK"))
                .sorted(java.util.Comparator.comparing(row -> Integer.parseInt(row[5]))).map(row -> row[2]).toList());
        // The directory is stored and found again, in the 64-bit part (16) of the registry.
        String[] stored = table(msi, "Registry").stream().filter(row -> row[4].equals("[INSTALLDIR]")).findFirst()
                .orElseThrow();
        String[] searched = table(msi, "RegLocator").getFirst();
        assertEquals(List.of(registryRoot, stored[2], stored[3], "18"),
                List.of(searched[1], searched[2], searched[3], searched[4]));
        assertEquals(registryRoot, stored[1]);
        for (String sequence : List.of("InstallUISequence", "InstallExecuteSequence")) {
            List<String> actions = table(msi, sequence).stream()
                    .sorted(java.util.Comparator.comparing(row -> Integer.parseInt(row[2]))).map(row -> row[0]).toList();
            assertEquals(actions.indexOf("AppSearch") + 1, actions.indexOf("UsePreviousDir"), actions.toString());
        }
    }
}
