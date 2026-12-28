package net.raumzeitfalle.repackage.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import net.raumzeitfalle.repackage.TestConfigs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class FileNamesTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "My App            | 1.2.3    | My-App-1.2.3",
            "Müller & Söhne    | 1.0      | Müller-Söhne-1.0",
            "A - B_c           | 1.0      | A-B_c-1.0",
            "a/b\\c:d*e?f\"g<h>i|1.0      | a-b-c-d-e-f-g-h-i-1.0",
            "Ünï: App/..\\T <1> | 1.0      | Ünï-App-T-1-1.0",
            "../../etc/passwd  | 1.0      | etc-passwd-1.0",
            "a..b...c          | 1..0     | a.b.c-1.0",
            "App.              | .1.      | App-1",
            ".NET Tool         | 1.0      | NET-Tool-1.0",
            "-rf               | 1.0      | rf-1.0",
            "日本語 ソフト       | 1.0      | 日本語-ソフト-1.0",
            "हिन्दी               | 1.0      | हिन्दी-1.0",
            "🎉                | 1.0      | installer-1.0",
            "''                | ''       | installer",
            "aux               | ''       | _aux",
            "Con.x             | 1.0      | _Con.x-1.0",
            "com1              | 1.0      | com1-1.0" })
    void createsSafeNames(String name, String version, String expected) {
        assertEquals(expected + ".repackage.json", FileNames.configuration(config(name, version)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "''              | My-App-1.2.3-x64",
            ".msi            | My-App-1.2.3-x64",
            "My App          | My App",
            "' Setup.MSI '   | Setup",
            "Setup 1.0.msi.x | Setup 1.0.msi.x",
            "u\u0308          | \u00FC" })
    void userCanChooseTheNameOfTheInstaller(String fileName, String expected) {
        InstallerConfig config = TestConfigs.withFileName(config("My App", "1.2.3"), fileName);

        assertEquals(expected, FileNames.installer(config));
        assertEquals("My-App-1.2.3.repackage.json", FileNames.configuration(config));
    }

    @Test
    void replacesInvisibleCharacters() {
        assertEquals("a-b-c-d-1.0", FileNames.base("a\u0000b\u202Ec\r\nd\uD83D", "1.0"));
        assertEquals("\u00FC-1.0", FileNames.base("u\u0308", "1.0"), "composed, as on Windows and Linux");
    }

    @ParameterizedTest
    @ValueSource(strings = { "a", "ü", "語", "𠀀", "a.", "é-" })
    void fitsIntoTheLimitOfTheFileSystem(String text) {
        InstallerConfig config = config(text.repeat(1000), "1".repeat(1000));

        String name = FileNames.configuration(config);

        assertTrue(name.getBytes(StandardCharsets.UTF_8).length <= 230, name);
        assertTrue(name.endsWith("1.repackage.json"), name);
        assertTrue(StandardCharsets.UTF_8.newEncoder().canEncode(name), "no half characters");
        assertEquals(java.util.Optional.empty(), WindowsPath.problemWithName(name));
    }

    private static InstallerConfig config(String name, String version) {
        return new InstallerConfig(name, null, version, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null);
    }
}
