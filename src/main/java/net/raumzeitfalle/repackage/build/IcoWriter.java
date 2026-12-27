package net.raumzeitfalle.repackage.build;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.Raster;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * Creates Windows icons with several sizes and transparency.
 * <p>
 * Each size is a bitmap with 32 bits per pixel, which all versions of Windows can read. (PNG data is an alternative, but
 * it is only meant for 256 pixels.)
 */
final class IcoWriter {

    private static final List<Integer> SIZES = List.of(128, 96, 64, 48, 32, 24, 16);

    private static final int FILE_HEADER = 6;
    private static final int DIRECTORY_ENTRY = 16;
    private static final int BITMAP_HEADER = 40;

    private IcoWriter() {
    }

    /** The sizes that the icon gets. Larger ones than the image would only be blurred, Windows can do that itself. */
    static List<Integer> sizes(BufferedImage image) {
        int largest = Math.max(image.getWidth(), image.getHeight());
        return SIZES.stream().filter(size -> size <= Math.max(largest, SIZES.getLast())).toList();
    }

    static byte[] write(BufferedImage image) {
        List<Scaled> images = sizes(image).stream().map(size -> new Scaled(image, size)).toList();
        int[] argb = new int[image.getWidth()];
        double[] row = new double[4 * image.getWidth()];
        for (int y = 0; y < image.getHeight(); y++) {
            readRow(image, y, argb);
            premultiply(argb, row);
            for (Scaled scaled : images) {
                scaled.add(row, y);
            }
        }
        return write(images);
    }

    private static byte[] write(List<Scaled> images) {
        int offset = FILE_HEADER + images.size() * DIRECTORY_ENTRY;
        ByteBuffer file = ByteBuffer.allocate(offset + images.stream().mapToInt(i -> bitmapLength(i.size)).sum())
                .order(ByteOrder.LITTLE_ENDIAN);
        file.putShort((short) 0).putShort((short) 1).putShort((short) images.size());
        for (Scaled image : images) {
            file.put((byte) image.size).put((byte) image.size).put((byte) 0).put((byte) 0);
            file.putShort((short) 1).putShort((short) 32).putInt(bitmapLength(image.size)).putInt(offset);
            offset += bitmapLength(image.size);
        }
        images.forEach(image -> putBitmap(file, image.pixels(), image.size));
        return file.array();
    }

    private static int bitmapLength(int size) {
        return BITMAP_HEADER + 4 * size * size + maskStride(size) * size;
    }

    /** One bit for each pixel, the rows are filled up to four bytes. */
    private static int maskStride(int size) {
        return (size + 31) / 32 * 4;
    }

    private static void putBitmap(ByteBuffer file, int[] argb, int size) {
        // The height is that of the image and the mask together.
        file.putInt(BITMAP_HEADER).putInt(size).putInt(2 * size).putShort((short) 1).putShort((short) 32);
        file.putInt(0).putInt(bitmapLength(size) - BITMAP_HEADER).putInt(0).putInt(0).putInt(0).putInt(0);
        for (int y = size - 1; y >= 0; y--) {
            for (int x = 0; x < size; x++) {
                file.putInt(argb[y * size + x]);
            }
        }
        // Only used where transparency is not supported.
        for (int y = size - 1; y >= 0; y--) {
            byte[] mask = new byte[maskStride(size)];
            for (int x = 0; x < size; x++) {
                if (argb[y * size + x] >>> 24 == 0) {
                    mask[x / 8] |= (byte) (0x80 >> x % 8);
                }
            }
            file.put(mask);
        }
    }

    private static void readRow(BufferedImage image, int y, int[] argb) {
        ColorModel colors = image.getColorModel();
        if (colors.getColorSpace().getType() != ColorSpace.TYPE_GRAY) {
            image.getRGB(0, y, argb.length, 1, argb, 0, argb.length);
            return;
        }
        // Java treats gray values as linear and would make them brighter.
        Raster raster = image.getRaster();
        for (int x = 0; x < argb.length; x++) {
            int gray = raster.getSample(x, y, 0) >>> colors.getComponentSize(0) - 8;
            int alpha = colors.hasAlpha() ? raster.getSample(x, y, 1) >>> colors.getComponentSize(1) - 8 : 0xFF;
            argb[x] = alpha << 24 | gray << 16 | gray << 8 | gray;
        }
    }

    /** Otherwise the invisible color of transparent pixels would be visible at the edges of the scaled image. */
    private static void premultiply(int[] argb, double[] result) {
        for (int x = 0; x < argb.length; x++) {
            double alpha = (argb[x] >>> 24) / 255.0;
            result[4 * x] = alpha;
            result[4 * x + 1] = alpha * (argb[x] >> 16 & 0xFF);
            result[4 * x + 2] = alpha * (argb[x] >> 8 & 0xFF);
            result[4 * x + 3] = alpha * (argb[x] & 0xFF);
        }
    }

    /**
     * Scales an image row by row to fit into a square, and centers it there. Each pixel becomes the average of the area
     * that it covers in the original.
     */
    private static final class Scaled {

        private final int size;
        private final int width;
        private final int height;
        private final double scaleX;
        private final double scaleY;
        private final double[] sums;

        Scaled(BufferedImage image, int size) {
            double scale = (double) size / Math.max(image.getWidth(), image.getHeight());
            this.size = size;
            this.width = Math.max(1, (int) Math.round(image.getWidth() * scale));
            this.height = Math.max(1, (int) Math.round(image.getHeight() * scale));
            this.scaleX = (double) width / image.getWidth();
            this.scaleY = (double) height / image.getHeight();
            this.sums = new double[4 * width * height];
        }

        void add(double[] row, int y) {
            double[] line = new double[4 * width];
            for (int x = 0; x < row.length / 4; x++) {
                for (int i = (int) (x * scaleX); i < width && i < (x + 1) * scaleX; i++) {
                    double weight = overlap(i, x * scaleX, (x + 1) * scaleX);
                    for (int c = 0; c < 4; c++) {
                        line[4 * i + c] += weight * row[4 * x + c];
                    }
                }
            }
            for (int j = (int) (y * scaleY); j < height && j < (y + 1) * scaleY; j++) {
                double weight = overlap(j, y * scaleY, (y + 1) * scaleY);
                for (int i = 0; i < line.length; i++) {
                    sums[j * line.length + i] += weight * line[i];
                }
            }
        }

        /** The part of the pixel at this position that is between start and end. */
        private static double overlap(int position, double start, double end) {
            return Math.max(0, Math.min(position + 1, end) - Math.max(position, start));
        }

        int[] pixels() {
            int[] argb = new int[size * size];
            int left = (size - width) / 2;
            int top = (size - height) / 2;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    argb[(top + y) * size + left + x] = pixel(4 * (y * width + x));
                }
            }
            return argb;
        }

        private int pixel(int index) {
            double alpha = sums[index];
            int result = toByte(alpha * 255);
            if (result == 0) {
                return 0;
            }
            for (int c = 1; c < 4; c++) {
                result = result << 8 | toByte(sums[index + c] / alpha);
            }
            return result;
        }

        private static int toByte(double value) {
            return (int) Math.clamp(Math.round(value), 0, 255);
        }
    }
}
