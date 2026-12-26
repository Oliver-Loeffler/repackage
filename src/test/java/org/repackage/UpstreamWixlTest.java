package org.repackage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.repackage.TestConfigs.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.*;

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
