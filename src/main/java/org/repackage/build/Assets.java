package org.repackage.build;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/** Converts uploaded images and texts to the formats that Windows Installer needs. */
final class Assets {

    static final int BANNER_WIDTH = 493;
    static final int BANNER_HEIGHT = 58;
    static final int BACKGROUND_WIDTH = 493;
    static final int BACKGROUND_HEIGHT = 312;

    private static final int MAX_IMAGE_SIDE = 10_000;

    private Assets() {
    }

    /** Scales an image to the size of the dialog element and saves it as BMP. */
    static void convertImage(Path source, String name, Path target, int width, int height)
            throws IOException, PackagingException {
        BufferedImage image = readImage(source, name);
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
        Graphics2D graphics = result.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        graphics.drawImage(image, 0, 0, width, height, null);
        graphics.dispose();
        Files.createDirectories(target.getParent());
        if (!ImageIO.write(result, "bmp", target.toFile())) {
            throw new IOException("No writer for BMP images");
        }
    }

    private static BufferedImage readImage(Path source, String name) throws IOException, PackagingException {
        try (ImageInputStream stream = ImageIO.createImageInputStream(source.toFile())) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                throw new PackagingException("\"" + name + "\" is not a supported image, use PNG, JPEG, GIF or BMP");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream);
                if (reader.getWidth(0) > MAX_IMAGE_SIDE || reader.getHeight(0) > MAX_IMAGE_SIDE) {
                    throw new PackagingException("The image \"" + name + "\" is too large");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    static void copyIcon(Path source, String name, Path target) throws IOException, PackagingException {
        byte[] header;
        try (var stream = Files.newInputStream(source)) {
            header = stream.readNBytes(4);
        }
        if (header.length < 4 || header[0] != 0 || header[1] != 0 || header[2] != 1 || header[3] != 0) {
            throw new PackagingException("\"" + name + "\" is not an icon in the ICO format");
        }
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /** RTF files are used as they are, other files are treated as plain text. */
    static void convertLicense(Path source, Path target) throws IOException {
        byte[] content = Files.readAllBytes(source);
        if (new String(content, 0, Math.min(content.length, 5), StandardCharsets.ISO_8859_1).equals("{\\rtf")) {
            Files.write(target, content);
        } else {
            writeLicense(decode(content), target);
        }
    }

    static void writeLicense(String text, Path target) throws IOException {
        Files.writeString(target, toRtf(text), StandardCharsets.US_ASCII);
    }

    private static String decode(byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            return new String(content, Charset.forName("windows-1252"));
        }
    }

    static String toRtf(String text) {
        StringBuilder rtf = new StringBuilder("{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0\\fswiss Tahoma;}}\\f0\\fs16\n");
        String normalized = text.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
        for (char c : normalized.toCharArray()) {
            switch (c) {
                case '\\', '{', '}' -> rtf.append('\\').append(c);
                case '\n' -> rtf.append("\\par\n");
                case '\t' -> rtf.append("\\tab ");
                default -> {
                    if (c > 126) {
                        rtf.append("\\u").append((short) c).append('?');
                    } else if (c >= ' ') {
                        rtf.append(c);
                    }
                }
            }
        }
        return rtf.append("}").toString();
    }
}
