package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

import net.raumzeitfalle.repackage.config.InstallerConfig.ZipItem;

/** The uploaded ZIP file. */
final class ZipSource implements AutoCloseable {

    private final ZipFile zip;

    private ZipSource(ZipFile zip) {
        this.zip = zip;
    }

    /** Old tools store names in the DOS code page instead of UTF-8 (the front end does the same in zip.js). */
    static ZipSource open(Path file) throws PackagingException {
        try {
            try {
                return new ZipSource(new ZipFile(file.toFile(), StandardCharsets.UTF_8));
            } catch (ZipException e) {
                return new ZipSource(new ZipFile(file.toFile(), Charset.forName("IBM437")));
            }
        } catch (IOException e) {
            throw new PackagingException("The ZIP file cannot be read: " + e.getMessage(), e);
        }
    }

    List<ZipItem> items() {
        return zip.stream().map(entry -> new ZipItem(entry.getName(), Math.max(entry.getSize(), 0))).toList();
    }

    /** The compressed size. */
    long packedSize(String entryName) {
        return zip.getEntry(entryName).getCompressedSize();
    }

    InputStream content(String entryName) throws IOException {
        InputStream stream = zip.getInputStream(zip.getEntry(entryName));
        if (stream == null) {
            throw new IOException("\"" + entryName + "\" is missing in the ZIP file");
        }
        return stream;
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }
}
