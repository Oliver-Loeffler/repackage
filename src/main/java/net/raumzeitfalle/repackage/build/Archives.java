package net.raumzeitfalle.repackage.build;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.Deflater;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;

/** Writes ZIP files and inspects cabinets. */
final class Archives {

    private static final int CABINET_SIGNATURE = 0x4D534346; // MSCF

    private Archives() {
    }

    /**
     * With Unix permissions the ZIP is marked as created on Unix. Otherwise unzip does not decode the file names as UTF-8,
     * and the main.wxs of a bundle would not match the files any more. The classes of the JDK do not support this.
     *
     * @param root the name of the top-level directory in the ZIP
     * @param executables the paths of the files that can be executed
     */
    static void zip(Path directory, String root, Path target, boolean compress, Set<String> executables)
            throws IOException, InterruptedException {
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(target);
                Stream<Path> files = Files.walk(directory)) {
            zip.setLevel(compress ? Deflater.DEFAULT_COMPRESSION : Deflater.NO_COMPRESSION);
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile).sorted()::iterator) {
                Interruptible.check();
                String name = directory.relativize(file).toString();
                ZipArchiveEntry entry = new ZipArchiveEntry(file, root + "/" + name);
                entry.setUnixMode(executables.contains(name) ? 0100755 : 0100644);
                zip.putArchiveEntry(entry);
                try (InputStream in = Files.newInputStream(file)) {
                    Interruptible.copy(in, zip);
                }
                zip.closeArchiveEntry();
            }
        }
    }

    /** The number of files from the header of a cabinet. */
    static int cabinetFileCount(Path cabinet) throws IOException, PackagingException {
        try (DataInputStream in = new DataInputStream(Files.newInputStream(cabinet))) {
            if (in.readInt() != CABINET_SIGNATURE) {
                throw new PackagingException(cabinet.getFileName() + " is not a cabinet");
            }
            in.skipNBytes(24);
            return Short.toUnsignedInt(Short.reverseBytes(in.readShort()));
        }
    }
}
