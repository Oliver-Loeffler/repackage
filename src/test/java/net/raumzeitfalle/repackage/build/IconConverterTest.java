package net.raumzeitfalle.repackage.build;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import net.raumzeitfalle.repackage.TestConfigs;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.Scope;
import net.raumzeitfalle.repackage.config.InstallerConfig.Shortcut;
import net.raumzeitfalle.repackage.config.InstallerConfig.ShortcutType;
import net.raumzeitfalle.repackage.config.InstallerConfig.Upload;
import net.raumzeitfalle.repackage.config.Problem;

class IconConverterTest {

    private static final String SVG_START = "<svg xmlns=\"http://www.w3.org/2000/svg\""
            + " xmlns:xlink=\"http://www.w3.org/1999/xlink\" ";

    @TempDir
    Path directory;

    /** The pixels of all images in an icon by their size, as Windows reads them. */
    static Map<Integer, int[]> read(byte[] icon) {
        ByteBuffer file = ByteBuffer.wrap(icon).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x10000, file.getInt(0));
        Map<Integer, int[]> result = new LinkedHashMap<>();
        for (int i = 0; i < file.getShort(4); i++) {
            int entry = 6 + 16 * i;
            int size = Byte.toUnsignedInt(file.get(entry));
            int offset = file.getInt(entry + 12);
            assertEquals(List.of(size, 1, 32), List.of(Byte.toUnsignedInt(file.get(entry + 1)), (int) file.getShort(entry + 4),
                    (int) file.getShort(entry + 6)));
            assertEquals(List.of(40, size, 2 * size, 0x200001, 0), List.of(file.getInt(offset), file.getInt(offset + 4),
                    file.getInt(offset + 8), file.getInt(offset + 12), file.getInt(offset + 16)));
            int stride = (size + 31) / 32 * 4;
            int mask = offset + 40 + 4 * size * size;
            assertEquals(40 + 4 * size * size + stride * size, file.getInt(entry + 8));
            int[] pixels = new int[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    int row = size - 1 - y;
                    int pixel = file.getInt(offset + 40 + 4 * (row * size + x));
                    boolean masked = (file.get(mask + row * stride + x / 8) & 0x80 >> x % 8) != 0;
                    assertEquals(pixel >>> 24 == 0, masked);
                    pixels[y * size + x] = pixel;
                }
            }
            result.put(size, pixels);
        }
        return result;
    }

    private static BufferedImage image(int width, int height, int type, java.util.function.IntBinaryOperator color) {
        BufferedImage image = new BufferedImage(width, height, type);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, color.applyAsInt(x, y));
            }
        }
        return image;
    }

    private byte[] convert(BufferedImage image, String format) throws Exception {
        Path source = directory.resolve("image." + format);
        assertTrue(ImageIO.write(image, format, source.toFile()));
        return convert(source, Optional.empty());
    }

    private byte[] convert(Path source, Optional<String> svgTool) throws Exception {
        Path target = directory.resolve("assets/shortcut-0.ico");
        try (JobLog log = new JobLog(directory.resolve("log"))) {
            converter(svgTool).convert(source, source.getFileName().toString(), target, directory.resolve("temporary"),
                    log);
        }
        return Files.readAllBytes(target);
    }

    private static IconConverter converter(Optional<String> svgTool) {
        return new IconConverter((PackagingConfig) Proxy.newProxyInstance(PackagingConfig.class.getClassLoader(),
                new Class<?>[] { PackagingConfig.class }, (proxy, method, arguments) -> switch (method.getName()) {
                    case "rsvgConvert" -> svgTool;
                    case "toolTimeout" -> Duration.ofSeconds(20);
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
    }

    @Test
    void keepsTransparencyInAllSizes() throws Exception {
        // The transparent pixels are white, which must not be visible at the edge.
        Map<Integer, int[]> icon = read(convert(
                image(300, 300, BufferedImage.TYPE_INT_ARGB, (x, y) -> x < 100 ? 0x80FF0000 : 0x00FFFFFF), "png"));

        assertEquals(List.of(128, 96, 64, 48, 32, 24, 16), List.copyOf(icon.keySet()));
        icon.forEach((size, pixels) -> {
            assertEquals(0x80FF0000, pixels[0]);
            assertEquals(0, pixels[size - 1]);
            for (int pixel : pixels) {
                assertTrue(pixel == 0 || (pixel & 0xFFFFFF) == 0xFF0000, () -> Integer.toHexString(pixel));
            }
        });
        // A third of 128 pixels is 42.67.
        assertEquals(List.of(0x80, 0x55, 0), java.util.stream.IntStream.rangeClosed(41, 43)
                .mapToObj(x -> icon.get(128)[x] >>> 24).toList());
    }

    @Test
    void centersOtherShapes() throws Exception {
        int[] pixels = read(convert(image(64, 32, BufferedImage.TYPE_INT_RGB, (x, y) -> y == 0 ? 0xFF : 0xFF00), "png"))
                .get(64);

        assertEquals(List.of(0, 0xFF0000FF, 0xFF00FF00, 0xFF00FF00, 0), java.util.stream.Stream.of(15, 16, 17, 47, 48)
                .map(y -> pixels[y * 64 + 5]).toList());
    }

    @ParameterizedTest
    @CsvSource({ "128,7", "100,6", "40,3", "16,1", "5,1" })
    void doesNotEnlargeImages(int size, int count) throws Exception {
        byte[] icon = convert(image(size, size, BufferedImage.TYPE_INT_RGB, (x, y) -> 0x123456), "png");

        assertEquals(count, read(icon).size());
        read(icon).values().forEach(pixels -> assertEquals(0xFF123456, pixels[pixels.length / 2]));
    }

    @Test
    void readsJpegAndGrayImages() throws Exception {
        int[] jpeg = read(convert(image(64, 64, BufferedImage.TYPE_INT_RGB, (x, y) -> 0x808080), "jpg")).get(16);
        assertEquals(0xFF808080, jpeg[100]);

        for (int type : List.of(BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_USHORT_GRAY)) {
            BufferedImage gray = new BufferedImage(20, 20, type);
            for (int i = 0; i < 400; i++) {
                gray.getRaster().setSample(i % 20, i / 20, 0, type == BufferedImage.TYPE_BYTE_GRAY ? 100 : 100 << 8);
            }
            assertEquals(0xFF646464, read(convert(gray, "png")).get(16)[100]);
        }
    }

    @Test
    void doesNotChangeIcons() throws Exception {
        byte[] content = { 0, 0, 1, 0, 0, 0, 42 };

        assertArrayEquals(content, convert(Files.write(directory.resolve("wrong-name.png"), content), Optional.empty()));
    }

    @ParameterizedTest
    @ValueSource(strings = { "no image", "", "\u0089PNG\r\n\u001A\n" })
    void rejectsOtherFiles(String content) throws Exception {
        Path source = Files.writeString(directory.resolve("x.png"), content, java.nio.charset.StandardCharsets.ISO_8859_1);

        String message = assertThrows(PackagingException.class, () -> convert(source, Optional.empty())).getMessage();

        assertTrue(message.contains("\"x.png\""), message);
    }

    @Test
    void reportsMissingSvgTool() {
        InstallerConfig config = TestConfigs.withIcon(TestConfigs.config(Scope.PER_USER, List.of(
                new Shortcut("A", ShortcutType.FILE, "a.exe", "", "", "", new Upload("k", "a.png"), ""),
                new Shortcut("B", ShortcutType.FILE, "a.exe", "", "", "", new Upload("k", "a.SVG"), ""),
                new Shortcut("C", ShortcutType.FILE, "a.exe", "", "", "img/c.svg", null, "")), List.of(), List.of(), null, null), "logo.svg", null);
        boolean installed = MsiTools.locate("rsvg-convert").isPresent();

        assertEquals(installed ? List.of() : List.of("iconPath", "shortcuts[1].iconPath", "shortcuts[2].iconPath"),
                converter(Optional.empty()).problems(config).stream().map(Problem::field).toList());
        assertEquals(List.of(), converter(Optional.of("rsvg")).problems(config));
    }

    private static Optional<String> svgTool() {
        Optional<String> tool = Optional.ofNullable(System.getenv("REPACKAGE_RSVG_CONVERT"))
                .or(() -> MsiTools.locate("rsvg-convert").map(Path::toString));
        assumeTrue(tool.isPresent(), "rsvg-convert is not installed");
        return tool;
    }

    private Path svg(String content) throws IOException {
        return Files.writeString(directory.resolve("image.svg"), content);
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "<?xml version=\"1.0\"?>\n<!-- Comment -->\n", "\uFEFF" })
    void convertsSvg(String start) throws Exception {
        Optional<String> tool = svgTool();
        Map<Integer, int[]> icon = read(convert(svg(start + SVG_START + "viewBox=\"0 0 2 1\">"
                + "<rect width=\"1\" height=\"1\" fill=\"#ff0000\" fill-opacity=\"0.5\"/></svg>"), tool));

        assertEquals(7, icon.size());
        icon.forEach((size, pixels) -> {
            int middle = size / 2 * size;
            assertEquals(0x80FF0000, pixels[middle + 1]);
            assertEquals(0, pixels[middle + size - 2]);
            assertEquals(0, pixels[1], "centered");
        });
    }

    @Test
    void svgCannotReadOtherFiles() throws Exception {
        Optional<String> tool = svgTool();
        ImageIO.write(image(8, 8, BufferedImage.TYPE_INT_RGB, (x, y) -> 0xFF0000), "png",
                directory.resolve("secret.png").toFile());
        String images = "";
        for (String address : List.of("secret.png", "../secret.png", directory.resolve("secret.png").toUri().toString())) {
            images += "<image width=\"64\" height=\"64\" xlink:href=\"" + address + "\"/>";
        }

        Map<Integer, int[]> icon = read(
                convert(svg(SVG_START + "width=\"64\" height=\"64\">" + images + "</svg>"), tool));

        icon.values().forEach(pixels -> assertTrue(java.util.Arrays.stream(pixels).allMatch(pixel -> pixel == 0)));
    }

    @Test
    void rejectsBrokenSvg() throws Exception {
        Optional<String> tool = svgTool();

        assertThrows(PackagingException.class, () -> convert(svg("<html><body>x</body></html>"), tool));
        assertFalse(Files.exists(directory.resolve("assets/shortcut-0.ico")));
    }
}
