package org.repackage.build;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.repackage.config.Payload;
import org.repackage.config.Payload.PayloadFile;
import org.repackage.config.Payload.Source;
import org.repackage.wix.FileLayout.StoredFile;

/** Writes the payload to a directory. */
final class Unpacker {

    /**
     * @param stored the files in the directory
     * @param originals for the path of each file that was left out the stored one with the same content
     */
    record Result(List<StoredFile> stored, Map<String, PayloadFile> originals, long savedBytes) {
    }

    private final ZipSource zip;
    private final Map<String, Path> uploads;
    private final Path target;

    /** @param zip null if there is none */
    Unpacker(ZipSource zip, Map<String, Path> uploads, Path target) {
        this.zip = zip;
        this.uploads = uploads;
        this.target = target;
    }

    /** @param once leaves out files if there is another one with the same content */
    Result unpack(Payload payload, boolean once, JobLog log)
            throws IOException, PackagingException, InterruptedException {
        List<StoredFile> stored = new ArrayList<>();
        Map<String, PayloadFile> originals = new HashMap<>();
        Map<String, PayloadFile> byContent = new HashMap<>();
        long saved = 0;
        for (PayloadFile file : payload.files()) {
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            if (file.source() instanceof Source.FromUpload) {
                log.info("Adding " + file.path());
            }
            Path path = resolve(file);
            Files.createDirectories(path.getParent());
            String hash = write(file, path, once);
            long size = Files.size(path);
            // There is nothing to save for empty files.
            PayloadFile original = once && size > 0 ? byContent.putIfAbsent(hash, file) : null;
            if (original == null) {
                stored.add(new StoredFile(file, size, packedSize(file, size)));
            } else {
                Files.delete(path);
                originals.put(file.path(), original);
                saved += size;
            }
        }
        return new Result(stored, originals, saved);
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
    private String write(PayloadFile file, Path path, boolean hash) throws IOException, PackagingException {
        MessageDigest digest = sha256();
        if (file.source() instanceof Source.FromUpload(String key)) {
            Files.move(upload(uploads, key, file.path()), path);
            if (!hash) {
                return null;
            }
            try (InputStream in = Files.newInputStream(path);
                    OutputStream out = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
                in.transferTo(out);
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

    private InputStream open(Source source) throws IOException {
        return switch (source) {
            case Source.FromZip(String entryName) -> zip.content(entryName);
            case Source.Generated(byte[] content) -> new ByteArrayInputStream(content);
            case Source.FromUpload upload -> throw new IllegalArgumentException(upload.key());
        };
    }

    /** The disk space was checked with the sizes that the ZIP file claims, so a file must not be larger. */
    private static void copy(PayloadFile file, InputStream in, OutputStream out)
            throws IOException, PackagingException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int count;
        while ((count = in.read(buffer)) > 0) {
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
