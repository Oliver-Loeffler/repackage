package net.raumzeitfalle.repackage.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import net.raumzeitfalle.repackage.TestFonts;
import net.raumzeitfalle.repackage.TestFonts.Name;

class FontFileTest {

    private static final int WINDOWS = 3;
    private static final int MACINTOSH = 1;
    private static final int GERMAN = 0x407;
    private static final int ENGLISH = 0x409;
    private static final int FAMILY = 1;
    private static final int FULL_NAME = 4;

    @TempDir
    Path directory;

    @Test
    void prefersTheEnglishFullName() throws Exception {
        Name mac = new Name(MACINTOSH, 0, FULL_NAME, "Mac Bold");
        Name german = new Name(WINDOWS, GERMAN, FULL_NAME, "Prüf Fett");
        Name english = new Name(WINDOWS, ENGLISH, FULL_NAME, " Test\u0000 Bold ");
        Name family = new Name(WINDOWS, ENGLISH, FAMILY, "Test");

        assertEquals(Optional.of("Test Bold"), read(TestFonts.font(mac, german, english, family)));
        assertEquals(Optional.of("Prüf Fett"), read(TestFonts.font(mac, german, family)));
        assertEquals(Optional.of("Mac Bold"), read(TestFonts.font(family, mac)));
        assertEquals(Optional.empty(), read(TestFonts.font(family)));
    }

    /** Web fonts and collections have other signatures, and Windows does not support the one of Apple. */
    @ParameterizedTest
    @ValueSource(strings = { "", "wOF2", "wOFF1234567890", "ttcf1234567890", "true1234567890", "<html>1234567890" })
    void rejectsOtherFiles(String content) {
        assertEquals("\"a.ttf\" is not a TrueType font for Windows", problem(content.getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void rejectsDamagedFonts() {
        byte[] font = TestFonts.font("Test");
        byte[] wrongLength = font.clone();
        wrongLength[TestFonts.NAME_TABLE + 9] = 100; // the length of the name

        // In the header, in the directory of the tables, and in a table.
        for (byte[] damaged : new byte[][] { Arrays.copyOf(font, 14), Arrays.copyOf(font, font.length - 1), wrongLength }) {
            assertEquals("The font \"a.ttf\" is damaged", problem(damaged));
        }
    }

    private String problem(byte[] content) {
        return assertThrows(PackagingException.class, () -> read(content)).getMessage();
    }

    private Optional<String> read(byte[] content) throws IOException, PackagingException {
        return FontFile.fullName(Files.write(directory.resolve("0"), content), "a.ttf");
    }
}
