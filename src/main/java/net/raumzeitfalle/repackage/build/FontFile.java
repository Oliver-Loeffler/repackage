package net.raumzeitfalle.repackage.build;

import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Reads the name of a TrueType font, which Windows uses to register it.
 *
 * @see <a href="https://learn.microsoft.com/en-us/typography/opentype/spec/otff">OpenType font file</a>
 */
final class FontFile {

    private static final int TRUE_TYPE = 0x00010000;
    /** Has another kind of outlines, but some of these files are called .ttf as well. */
    private static final int OPEN_TYPE = 0x4F54544F;
    private static final int NAME_TABLE = 0x6E616D65;
    private static final int MAX_NAME_TABLE = 1 << 24;

    private static final int FULL_NAME = 4;
    private static final int UNICODE = 0;
    private static final int MACINTOSH = 1;
    private static final int WINDOWS = 3;
    private static final int ENGLISH = 0x409;
    /** A registry value cannot have a longer name than 16383 characters, and the names of real fonts are short. */
    private static final int MAX_LENGTH = 200;

    private FontFile() {
    }

    /**
     * @param fileName the name for messages
     * @return the full name, for example "DejaVu Sans Bold", or nothing if the font does not have one
     * @throws PackagingException if Windows could not use this file as a font
     */
    static Optional<String> fullName(Path file, String fileName) throws IOException, PackagingException {
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            int type = in.length() < 12 ? 0 : in.readInt();
            if (type != TRUE_TYPE && type != OPEN_TYPE) {
                throw new PackagingException("\"" + fileName + "\" is not a TrueType font for Windows");
            }
            int tables = in.readUnsignedShort();
            in.skipBytes(6);
            ByteBuffer directory = read(in, 16 * tables);
            Optional<String> name = Optional.empty();
            for (int i = 0; i < tables; i++) {
                int tag = directory.getInt();
                directory.getInt(); // checksum
                long offset = Integer.toUnsignedLong(directory.getInt());
                long length = Integer.toUnsignedLong(directory.getInt());
                if (offset + length > in.length() || tag == NAME_TABLE && length > MAX_NAME_TABLE) {
                    throw damaged(fileName, null);
                }
                if (tag == NAME_TABLE) {
                    in.seek(offset);
                    name = fullName(read(in, (int) length));
                }
            }
            return name;
        } catch (EOFException | IndexOutOfBoundsException | java.nio.BufferUnderflowException e) {
            throw damaged(fileName, e);
        }
    }

    private static PackagingException damaged(String fileName, Exception cause) {
        return new PackagingException("The font \"" + fileName + "\" is damaged", cause);
    }

    private static ByteBuffer read(RandomAccessFile in, int length) throws IOException {
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return ByteBuffer.wrap(bytes);
    }

    private static Optional<String> fullName(ByteBuffer table) {
        int count = Short.toUnsignedInt(table.getShort(2));
        int strings = Short.toUnsignedInt(table.getShort(4));
        String best = null;
        int bestRank = 0;
        for (int i = 0; i < count; i++) {
            int record = 6 + 12 * i;
            int platform = Short.toUnsignedInt(table.getShort(record));
            int language = Short.toUnsignedInt(table.getShort(record + 4));
            int rank = switch (platform) {
                case WINDOWS -> language == ENGLISH ? 4 : 3;
                case UNICODE -> 2;
                case MACINTOSH -> 1;
                default -> 0;
            };
            if (Short.toUnsignedInt(table.getShort(record + 6)) != FULL_NAME || rank <= bestRank) {
                continue;
            }
            byte[] text = new byte[Short.toUnsignedInt(table.getShort(record + 8))];
            table.get(strings + Short.toUnsignedInt(table.getShort(record + 10)), text);
            Charset charset = platform == MACINTOSH ? StandardCharsets.US_ASCII : StandardCharsets.UTF_16BE;
            String name = new String(text, charset).replaceAll("[\\p{Cc}\\p{Cs}\\x{FFFD}-\\x{FFFF}]", "").strip();
            if (!name.isEmpty()) {
                best = name.substring(0, Math.min(name.length(), MAX_LENGTH));
                bestRank = rank;
            }
        }
        return Optional.ofNullable(best);
    }
}
