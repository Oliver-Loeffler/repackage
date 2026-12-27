package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A Windows program or library (format "Portable Executable"), as far as it matters for the removal of debug information.
 */
final class PeFile implements AutoCloseable {

    private static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT_UNALIGNED
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    private static final int DOS_SIGNATURE = 0x5A4D; // MZ
    private static final int PE_SIGNATURE = 0x00004550;
    private static final int PE32_PLUS = 0x20B;
    private static final int DOS_HEADER_SIZE = 64;
    private static final int SECTION_HEADER_SIZE = 40;
    private static final int SECTION_FLAGS = 36;
    private static final int SYMBOL_SIZE = 18;

    private static final int CHECKSUM = 64;
    private static final int CERTIFICATES = 4;
    private static final int DEBUG = 6;

    /** Flags that only tell which debug information is missing. */
    private static final int STRIPPED_FLAGS = 0x0004 | 0x0008 | 0x0200;

    /** @param header the position of its header in the file */
    private record Section(String name, long header, long address, long virtualSize, int flags, long offset,
            long size) {

        /** The formats DWARF and stabs, which the GNU tools and LLVM use. MSVC has separate files instead. */
        boolean isDebugInfo() {
            return name.startsWith(".debug_") || name.startsWith(".zdebug_") || name.startsWith(".stab");
        }

        /** What is loaded from the file; the rest is padding. */
        long loadedSize() {
            return Math.min(virtualSize, size);
        }
    }

    private final Arena arena;
    private final MemorySegment data;
    private final long header;
    private final long optional;
    private final long directories;
    private final long symbols;
    private final long symbolNames;
    private final List<Section> sections = new ArrayList<>();

    private PeFile(Arena arena, MemorySegment data) throws IOException {
        this.arena = arena;
        this.data = data;
        this.header = u32(60);
        if (u32(header) != PE_SIGNATURE) {
            throw new IOException("not a Windows program");
        }
        this.symbols = u32(header + 12);
        this.symbolNames = symbols + SYMBOL_SIZE * u32(header + 16);
        this.optional = header + 24;
        this.directories = optional + (u16(optional) == PE32_PLUS ? 112 : 96);
        long table = optional + u16(header + 20);
        for (int i = 0; i < u16(header + 6); i++) {
            long section = table + i * SECTION_HEADER_SIZE;
            sections.add(new Section(sectionName(section), section, u32(section + 12), u32(section + 8),
                    data.get(INT, section + SECTION_FLAGS), u32(section + 20), u32(section + 16)));
        }
    }

    /** Empty if this is something else, like a DOS program or a script with a wrong extension. */
    static Optional<PeFile> open(Path file) throws IOException {
        return open(file, FileChannel.MapMode.READ_ONLY, StandardOpenOption.READ);
    }

    static Optional<PeFile> openForUpdate(Path file) throws IOException {
        return open(file, FileChannel.MapMode.READ_WRITE, StandardOpenOption.READ, StandardOpenOption.WRITE);
    }

    private static Optional<PeFile> open(Path file, FileChannel.MapMode mode, OpenOption... options)
            throws IOException {
        Arena arena = Arena.ofConfined();
        try (FileChannel channel = FileChannel.open(file, options)) {
            MemorySegment data = channel.map(mode, 0, channel.size(), arena);
            if (data.byteSize() > DOS_HEADER_SIZE && Short.toUnsignedInt(data.get(SHORT, 0)) == DOS_SIGNATURE) {
                return Optional.of(new PeFile(arena, data));
            }
        } catch (IOException | IndexOutOfBoundsException e) {
            // The headers are invalid, or point to something outside of the file.
        } catch (RuntimeException | Error e) {
            arena.close();
            throw e;
        }
        arena.close();
        return Optional.empty();
    }

    boolean hasDebugInfo() {
        return sections.stream().anyMatch(Section::isDebugInfo);
    }

    /**
     * GNU ld writes the version of binutils (2.x) as the version of the linker. LLD always claims to be 14.0, but unlike
     * the linker of Microsoft it does not write the "Rich" header. Others, like the one of Go, have different versions.
     */
    boolean isLinkedByGnuOrLlvm() {
        int major = Byte.toUnsignedInt(data.get(ValueLayout.JAVA_BYTE, optional + 2));
        int minor = Byte.toUnsignedInt(data.get(ValueLayout.JAVA_BYTE, optional + 3));
        String stub = new String(data.asSlice(DOS_HEADER_SIZE, Math.max(0, header - DOS_HEADER_SIZE))
                .toArray(ValueLayout.JAVA_BYTE), StandardCharsets.ISO_8859_1);
        return (major == 2 || major == 14 && minor == 0) && !stub.contains("Rich");
    }

    boolean isSigned() {
        return directoryCount() > CERTIFICATES
                && (directoryAddress(CERTIFICATES) != 0 || directorySize(CERTIFICATES) != 0);
    }

    /** Installers and self-extracting archives have their contents after the program. strip would remove them. */
    boolean hasAppendedData() {
        long end = u32(optional + 60);
        for (Section section : sections) {
            end = Math.max(end, section.offset() + section.size());
        }
        if (symbols != 0) {
            end = Math.max(end, symbolNames + u32(symbolNames));
        }
        for (long i = end; i < data.byteSize(); i++) {
            if (data.get(ValueLayout.JAVA_BYTE, i) != 0) {
                return true; // zeros are only padding
            }
        }
        return false;
    }

    /** The time when it was linked, in seconds since 1970. */
    long timestamp() {
        return u32(header + 8);
    }

    /**
     * strip also sets the flags of the sections with well-known names to those that the current tools use. For example, it
     * makes import tables read-only that were writable before. This restores them, so that Windows protects the memory in
     * the same way as for the original.
     */
    void copySectionFlags(PeFile original) {
        for (Section section : sections) {
            original.sections.stream()
                    .filter(other -> other.name().equals(section.name()) && other.address() == section.address())
                    .forEach(other -> data.set(INT, section.header() + SECTION_FLAGS, other.flags()));
        }
        data.set(INT, optional + CHECKSUM, checksum());
    }

    /** The sum of all 16 bit values with the carry added again, and the size of the file. */
    private int checksum() {
        long sum = 0;
        for (long i = 0; i < data.byteSize(); i += 2) {
            boolean last = i + 1 == data.byteSize();
            sum += last ? Byte.toUnsignedInt(data.get(ValueLayout.JAVA_BYTE, i)) : u16(i);
        }
        // The checksum itself does not count.
        sum -= u16(optional + CHECKSUM) + u16(optional + CHECKSUM + 2);
        while (sum > 0xFFFF) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        return (int) (sum + data.byteSize());
    }

    /** Checks whether another file is the same program without debug information: Windows must load exactly the same. */
    boolean isSameWithoutDebugInfo(PeFile other) {
        List<Section> expected = sections.stream().filter(section -> !section.isDebugInfo()).toList();
        if (expected.size() != other.sections.size() || !hasSameHeaders(other) || !other.isContiguous()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            Section mine = expected.get(i);
            Section its = other.sections.get(i);
            if (!mine.name().equals(its.name()) || mine.address() != its.address()
                    || mine.virtualSize() != its.virtualSize() || mine.flags() != its.flags()
                    || mine.loadedSize() != its.loadedSize() || !hasSameContents(mine, other, its)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasSameHeaders(PeFile other) {
        int fields = u16(optional) == PE32_PLUS ? 24 : 28; // PE32 has the unused address of the data before that
        long end = directories + 8 * directoryCount();
        return u16(header + 4) == other.u16(other.header + 4)
                && (u16(header + 22) | STRIPPED_FLAGS) == (other.u16(other.header + 22) | STRIPPED_FLAGS)
                && u16(optional) == other.u16(other.optional)
                && u32(optional + 16) == other.u32(other.optional + 16) // the entry point
                // From the base address to the required version of Windows,
                && isSame(optional + fields, optional + 56, other, other.optional + fields)
                // and from the subsystem to the directories. Between them are sizes and the checksum.
                && isSame(optional + 68, end, other, other.optional + 68);
    }

    /** Windows does not start a program with gaps between the sections. */
    private boolean isContiguous() {
        long alignment = u32(optional + 32);
        for (int i = 1; i < sections.size(); i++) {
            Section previous = sections.get(i - 1);
            long end = previous.address() + Math.max(previous.virtualSize(), 1);
            if (Math.ceilDiv(end, alignment) * alignment != sections.get(i).address()) {
                return false;
            }
        }
        return true;
    }

    private boolean hasSameContents(Section section, PeFile other, Section otherSection) {
        long debugStart = directoryCount() > DEBUG ? directoryAddress(DEBUG) : 0;
        long debugEnd = directoryCount() > DEBUG ? debugStart + directorySize(DEBUG) : 0;
        long size = section.loadedSize();
        long position = 0;
        while (position < size) {
            long difference = MemorySegment.mismatch(data, section.offset() + position, section.offset() + size,
                    other.data, otherSection.offset() + position, otherSection.offset() + size);
            if (difference < 0) {
                return true;
            }
            position += difference;
            long address = section.address() + position;
            if (address < debugStart || address >= debugEnd) {
                return false;
            }
            position++; // This directory contains positions in the file, which are different after the removal.
        }
        return true;
    }

    private boolean isSame(long from, long to, PeFile other, long otherFrom) {
        return MemorySegment.mismatch(data, from, to, other.data, otherFrom, otherFrom + to - from) < 0;
    }

    /** A slash and a number refer to the names of the symbols, for names with more than eight characters. */
    private String sectionName(long position) {
        String name = text(position, 8);
        boolean reference = symbols != 0 && name.matches("/\\d+");
        return reference ? text(symbolNames + Long.parseLong(name.substring(1)), 256) : name;
    }

    private String text(long position, int maxLength) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < maxLength; i++) {
            byte character = data.get(ValueLayout.JAVA_BYTE, position + i);
            if (character == 0) {
                break;
            }
            result.append((char) Byte.toUnsignedInt(character));
        }
        return result.toString();
    }

    private long directoryCount() {
        return u32(directories - 4);
    }

    private long directoryAddress(int directory) {
        return u32(directories + 8L * directory);
    }

    private long directorySize(int directory) {
        return u32(directories + 8L * directory + 4);
    }

    private int u16(long position) {
        return Short.toUnsignedInt(data.get(SHORT, position));
    }

    private long u32(long position) {
        return Integer.toUnsignedLong(data.get(INT, position));
    }

    @Override
    public void close() {
        arena.close();
    }
}
