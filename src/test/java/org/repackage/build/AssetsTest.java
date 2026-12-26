package org.repackage.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AssetsTest {

    @TempDir
    Path directory;

    @Test
    void convertsTextToRtf() {
        String rtf = Assets.toRtf("a {b} \\c\r\nÜ€\n");

        assertTrue(rtf.endsWith("a \\{b\\} \\\\c\\par\n\\u220?\\u8364?\\par\n}"), rtf);
    }

    @Test
    void readsLicenseInLegacyEncoding() throws Exception {
        Path source = Files.write(directory.resolve("l.txt"), "für".getBytes(Charset.forName("windows-1252")));
        Path target = directory.resolve("License.rtf");

        Assets.convertLicense(source, target);

        assertTrue(Files.readString(target).contains("f\\u252?r"));
    }

    @Test
    void scalesTransparentPngToBmp() throws Exception {
        Path source = directory.resolve("image.png");
        ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_ARGB), "png", source.toFile());
        Path target = directory.resolve("ui/bitmaps/bannrbmp.bmp");

        Assets.convertImage(source, "image.png", target, Assets.BANNER_WIDTH, Assets.BANNER_HEIGHT);

        BufferedImage result = ImageIO.read(target.toFile());
        assertEquals(493, result.getWidth());
        assertEquals(58, result.getHeight());
        assertEquals(0xFFFFFFFF, result.getRGB(100, 30));
    }

    @Test
    void rejectsOtherFiles() throws Exception {
        Path source = Files.writeString(directory.resolve("text.png"), "no image");

        assertThrows(PackagingException.class,
                () -> Assets.convertImage(source, "text.png", directory.resolve("x.bmp"), 1, 1));
        assertThrows(PackagingException.class,
                () -> Assets.copyIcon(source, "text.png", directory.resolve("x.ico")));
    }
}
