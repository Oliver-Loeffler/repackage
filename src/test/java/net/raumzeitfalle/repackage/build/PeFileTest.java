package net.raumzeitfalle.repackage.build;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PeFileTest {

    private static final Path PROGRAMS = Path.of("src/test/resources/programs");

    @TempDir
    Path directory;

    private static byte[] program(String name) throws IOException {
        return Files.readAllBytes(PROGRAMS.resolve(name));
    }

    private PeFile open(byte[] content) throws IOException {
        return PeFile.open(Files.write(Files.createTempFile(directory, "test", null), content)).orElseThrow();
    }

    private static ByteBuffer buffer(byte[] content) {
        return ByteBuffer.wrap(content).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int header(byte[] content) {
        return buffer(content).getInt(60);
    }

    @ParameterizedTest
    @CsvSource({ "x64.exe,false", "x86.dll,false", "signed.exe,true" })
    void recognizesProgramsOfMinGw(String name, boolean signed) throws Exception {
        try (PeFile program = open(program(name))) {
            assertTrue(program.hasDebugInfo());
            assertTrue(program.isLinkedByGnuOrLlvm());
            assertEquals(signed, program.isSigned());
            assertEquals(signed, program.hasAppendedData(), "the signature is after the program");
        }
    }

    @ParameterizedTest
    @CsvSource({ "2,46,false,true", "14,0,false,true", "14,0,true,false", "14,44,false,false", "3,0,false,false" })
    void recognizesLinkers(byte major, byte minor, boolean richHeader, boolean expected) throws Exception {
        byte[] content = program("x64.exe");
        content[header(content) + 26] = major;
        content[header(content) + 27] = minor;
        if (richHeader) {
            System.arraycopy("Rich".getBytes(StandardCharsets.US_ASCII), 0, content, 80, 4);
        }
        try (PeFile program = open(content)) {
            assertEquals(expected, program.isLinkedByGnuOrLlvm());
        }
    }

    @Test
    void onlyZerosArePadding() throws Exception {
        byte[] content = program("x64.exe");
        byte[] longer = Arrays.copyOf(content, content.length + 100);
        try (PeFile padded = open(longer)) {
            assertFalse(padded.hasAppendedData());
        }
        longer[longer.length - 1] = 1;
        try (PeFile extended = open(longer)) {
            assertTrue(extended.hasAppendedData());
        }
    }

    @Test
    void ignoresOtherFiles() throws Exception {
        for (byte[] content : new byte[][] { {}, "#!/bin/sh".getBytes(StandardCharsets.US_ASCII),
                Arrays.copyOf(program("x64.exe"), 200), Arrays.copyOf(new byte[] { 'M', 'Z' }, 500) }) {
            assertTrue(PeFile.open(Files.write(directory.resolve("other.exe"), content)).isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "x64.exe", "x86.dll" })
    void comparesWhatWindowsLoads(String name) throws Exception {
        Path stripped = directory.resolve("stripped");
        strip(PROGRAMS.resolve(name), stripped);
        byte[] result = Files.readAllBytes(stripped);
        int optional = header(result) + 24;

        assertTrue(isSame(name, result));
        assertFalse(isSame(name, program(name)), "still has the debug information");
        for (int position : new int[] { optional + 16 /* entry point */, optional + 70 /* flags like ASLR */,
                buffer(result).getInt(optional + 60) /* first byte of the code */ }) {
            byte[] changed = result.clone();
            changed[position] ^= 1;
            assertFalse(isSame(name, changed), "change at " + position);
        }
    }

    /** Older versions of MinGW create writable import tables, and strip makes them read-only. */
    @Test
    void restoresFlagsOfSections() throws Exception {
        byte[] original = program("x64.exe");
        byte[] name = ".idata".getBytes(StandardCharsets.US_ASCII);
        int section = header(original) + 24 + 240;
        while (!Arrays.equals(Arrays.copyOfRange(original, section, section + name.length), name)) {
            section += 40;
        }
        int flags = section + 36;
        Path input = directory.resolve("input");
        Path stripped = directory.resolve("stripped");
        Files.write(input, original);
        strip(input, stripped);
        byte[] expected = Files.readAllBytes(stripped);

        byte[] changed = expected.clone();
        buffer(changed).putInt(flags, 0xC0000040);
        try (PeFile file = PeFile.openForUpdate(Files.write(stripped, changed)).orElseThrow();
                PeFile source = open(original)) {
            assertFalse(source.isSameWithoutDebugInfo(file));
            file.copySectionFlags(source);
        }

        // Including the checksum that strip has calculated.
        assertArrayEquals(expected, Files.readAllBytes(stripped));
    }

    private static void strip(Path program, Path result) throws Exception {
        assertEquals(0, new ProcessBuilder("strip", "--strip-debug", "-o", result.toString(), program.toString())
                .inheritIO().start().waitFor());
    }

    private boolean isSame(String name, byte[] stripped) throws IOException {
        try (PeFile original = open(program(name)); PeFile other = open(stripped)) {
            return original.isSameWithoutDebugInfo(other);
        }
    }
}
