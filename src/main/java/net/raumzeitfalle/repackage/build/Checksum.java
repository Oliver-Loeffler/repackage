package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** The SHA256 of an MSI in a text file, in the format of {@code sha256sum}, so that {@code sha256sum -c} can check it. */
final class Checksum {

    static final String EXTENSION = ".sha256.txt";

    private Checksum() {
    }

    static String sha256(Path file) throws IOException, InterruptedException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java platform has it
        }
        try (InputStream in = Files.newInputStream(file);
                OutputStream out = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
            Interruptible.copy(in, out);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** @param name of the file that has the checksum */
    static String line(String checksum, String name) {
        return checksum + "  " + name + "\n";
    }

    /** The command that writes the same file in a shell. */
    static String command(String name) {
        return BuildCommands.toShell(List.of("sha256sum", name)) + " > "
                + BuildCommands.toShell(List.of(name + EXTENSION));
    }
}
