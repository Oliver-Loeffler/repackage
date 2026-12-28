package net.raumzeitfalle.repackage;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Creates TrueType fonts that only consist of names. */
public final class TestFonts {

    /** Where the first entry of the table with the names is, after the headers of the file and the table. */
    public static final int NAME_TABLE = 12 + 16 + 6;

    /** @param id 1 for the family, 4 for the full name */
    public record Name(int platform, int language, int id, String text) {
        byte[] bytes() {
            return text.getBytes(platform == 1 ? StandardCharsets.US_ASCII : StandardCharsets.UTF_16BE);
        }
    }

    private TestFonts() {
    }

    public static byte[] font(String fullName) {
        return font(new Name(3, 0x409, 4, fullName));
    }

    public static byte[] font(Name... names) {
        int strings = 6 + 12 * names.length;
        int length = strings;
        for (Name name : names) {
            length += name.bytes().length;
        }
        ByteBuffer font = ByteBuffer.allocate(28 + length);
        font.putInt(0x00010000).putShort((short) 1).putShort((short) 16).putShort((short) 0).putShort((short) 0);
        font.put("name".getBytes(StandardCharsets.US_ASCII)).putInt(0).putInt(28).putInt(length);
        font.putShort((short) 0).putShort((short) names.length).putShort((short) strings);
        int offset = 0;
        for (Name name : names) {
            int size = name.bytes().length;
            font.putShort((short) name.platform()).putShort((short) 1).putShort((short) name.language())
                    .putShort((short) name.id()).putShort((short) size).putShort((short) offset);
            offset += size;
        }
        for (Name name : names) {
            font.put(name.bytes());
        }
        return font.array();
    }
}
