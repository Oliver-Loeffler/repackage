package net.raumzeitfalle.repackage.build;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.raumzeitfalle.repackage.config.Payload;
import net.raumzeitfalle.repackage.config.Payload.PayloadFile;
import net.raumzeitfalle.repackage.config.Payload.Source;
import net.raumzeitfalle.repackage.wix.FileLayout.StoredFile;

/** Writes the payload to a directory. */
final class Unpacker {

    /**
     * @param stored the files in the directory
     * @param originals for the path of each file that is the same as another one the stored one with this content
     * @param savedBytes the size of these files
     * @param symbolFiles the files with debug symbols that were left out
     */
    record Result(List<StoredFile> stored, Map<String, PayloadFile> originals, long savedBytes,
            List<PayloadFile> symbolFiles) {
    }

    /** All versions of the format start with this. Other programs use the same extension, for example for proteins. */
    private static final byte[] PDB_SIGNATURE = "Microsoft C/C++ ".getBytes(StandardCharsets.US_ASCII);

    private final ZipSource zip;
    private final Map<String, Path> uploads;
    private final Path target;

    /** @param zip null if there is none */
    Unpacker(ZipSource zip, Map<String, Path> uploads, Path target) {
        this.zip = zip;
        this.uploads = uploads;
        this.target = target;
    }

    /**
     * @param once leaves out files if there is another one with the same content in the same feature
     * @param removePdb leaves out the debug symbols of MSVC
     */
    Result unpack(Payload payload, boolean once, boolean removePdb, JobLog log)
            throws IOException, PackagingException, InterruptedException {
        List<StoredFile> stored = new ArrayList<>();
        Map<String, PayloadFile> originals = new HashMap<>();
        Map<String, PayloadFile> byContent = new HashMap<>();
        List<PayloadFile> symbolFiles = new ArrayList<>();
        long saved = 0;
        for (PayloadFile file : payload.files()) {
            Interruptible.check();
            if (file.source() instanceof Source.FromUpload) {
                log.info("Adding " + file.path());
            }
            Path path = resolve(file);
            Files.createDirectories(path.getParent());
            String hash = write(file, path, once);
            if (removePdb && isPdb(path)) {
                Files.delete(path);
                symbolFiles.add(file);
                continue;
            }
            long size = Files.size(path);
            // There is nothing to save for empty files. Windows can only copy files that it installs at the same time, so
            // both have to belong to the same feature.
            PayloadFile original = once && size > 0 ? byContent.putIfAbsent(file.feature() + "|" + hash, file) : null;
            if (original == null) {
                stored.add(new StoredFile(file, size, packedSize(file, size)));
            } else {
                Files.delete(path);
                originals.put(file.path(), original);
                saved += size;
            }
        }
        return new Result(stored, originals, saved, symbolFiles);
    }

    /** Writes a single file, and returns where it is. */
    Path add(PayloadFile file) throws IOException, PackagingException, InterruptedException {
        Path path = resolve(file);
        Files.createDirectories(path.getParent());
        write(file, path, false);
        return path;
    }

    private static boolean isPdb(Path path) throws IOException {
        if (!path.toString().toLowerCase(Locale.ROOT).endsWith(".pdb")) {
            return false;
        }
        try (InputStream in = Files.newInputStream(path)) {
            return Arrays.equals(in.readNBytes(PDB_SIGNATURE.length), PDB_SIGNATURE);
        }
    }

    private Path resolve(PayloadFile file) throws PackagingException {
        Path path;
        try {
            path = target.resolve(file.path()).normalize();
        } catch (InvalidPathException e) {
            throw new PackagingException("Cannot store \"" + file.path()
                    + "\". The application must run with a UTF-8 locale, for example LC_ALL=C.UTF-8", e);
        }
        if (!path.startsWith(target)) {
            throw new PackagingException("\"" + file.path() + "\" is outside of the installation directory");
        }
        return path;
    }

    /** @return the hash of the content if it is needed */
    private String write(PayloadFile file, Path path, boolean hash)
            throws IOException, PackagingException, InterruptedException {
        MessageDigest digest = sha256();
        if (file.source() instanceof Source.FromUpload(String key)) {
            link(upload(uploads, key, file.path()), path);
            if (!hash) {
                return null;
            }
            try (InputStream in = Files.newInputStream(path);
                    OutputStream out = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
                Interruptible.copy(in, out);
            }
        } else {
            try (InputStream in = open(file.source());
                    OutputStream out = hash ? new DigestOutputStream(Files.newOutputStream(path), digest)
                            : Files.newOutputStream(path)) {
                copy(file, in, out);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * The uploaded file has to stay where it is, because the user can start a cancelled job again. A link needs no space,
     * but not every file system supports it. The payload is never changed in place, only replaced, so both are the same.
     */
    private static void link(Path upload, Path path) throws IOException, InterruptedException {
        try {
            Files.createLink(path, upload);
        } catch (UnsupportedOperationException | FileSystemException e) {
            try (InputStream in = Files.newInputStream(upload);
                    OutputStream out = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                Interruptible.copy(in, out);
            }
        }
    }

    private InputStream open(Source source) throws IOException {
        return switch (source) {
            case Source.FromZip(String entryName) -> zip.content(entryName);
            case Source.Generated(byte[] content) -> new ByteArrayInputStream(content);
            case Source.FromUpload upload -> throw new IllegalArgumentException(upload.key());
        };
    }

    /** The disk space was checked with the sizes that the ZIP file claims, so a file must not be larger. */
    private static void copy(PayloadFile file, InputStream in, OutputStream out)
            throws IOException, PackagingException, InterruptedException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int count;
        while ((count = in.read(buffer)) > 0) {
            Interruptible.check();
            total += count;
            if (total > file.size()) {
                throw new PackagingException("The ZIP file is damaged: \"" + file.path() + "\" is larger than expected");
            }
            out.write(buffer, 0, count);
        }
    }

    /** ZIP files and cabinets use the same compression, but the files in a ZIP can also be stored without it. */
    private long packedSize(PayloadFile file, long size) {
        return file.source() instanceof Source.FromZip(String entryName) ? Math.min(size, zip.packedSize(entryName))
                : size;
    }

    static Path upload(Map<String, Path> uploads, String key, String description) throws PackagingException {
        Path file = uploads.get(key);
        if (file == null) {
            throw new PackagingException("The file for \"" + description + "\" was not uploaded");
        }
        return file;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
