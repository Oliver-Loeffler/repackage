package org.repackage.wix;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.Cabinets;
import org.repackage.config.InstallerConfig.Duplicates;
import org.repackage.config.Payload;
import org.repackage.config.Payload.PayloadFile;

/**
 * How the files are stored in the installer.
 * <p>
 * A small package without copies has one component for each file and a single cabinet, which is the most robust way. That
 * does not work for large ones: a cabinet has limits, and the time that Windows and wixl need grows with the number of components.
 */
public final class FileLayout {

    /** From here on, a package is large. */
    static final int LARGE_FILES = 10_000;
    static final long LARGE_BYTES = 1L << 30;

    /**
     * What we put into one cabinet if we can have several. The format allows 65535 files and 65535 blocks of 32 KiB, this
     * stays well below.
     */
    static final int CABINET_FILES = 30_000;
    static final long CABINET_BYTES = 1L << 30;

    /**
     * An MSI cannot be larger than 2 GB. Windows also keeps a copy of each installed MSI including the cabinets in it, so
     * large ones are kept outside much earlier.
     */
    static final long EMBEDDED_BYTES = 1_000_000_000L;
    static final long MAX_EMBEDDED_BYTES = 1_900_000_000L;

    /**
     * A file whose content is in a cabinet.
     *
     * @param packedSize an estimate of the compressed size
     */
    public record StoredFile(PayloadFile file, long size, long packedSize) {
    }

    private final boolean large;
    private final boolean embedded;
    private final int cabinetCount;
    private final long packedSize;
    private final Map<String, Integer> cabinets;
    private final Map<String, PayloadFile> originals;

    private FileLayout(boolean large, boolean embedded, int cabinetCount, long packedSize,
            Map<String, Integer> cabinets, Map<String, PayloadFile> originals) {
        this.large = large;
        this.embedded = embedded;
        this.cabinetCount = cabinetCount;
        this.packedSize = packedSize;
        this.cabinets = cabinets;
        this.originals = originals;
    }

    /** The layout for a payload whose contents are not known yet. */
    public static FileLayout preview(InstallerConfig config, Payload payload) {
        return of(config, payload, payload.files().stream().map(f -> new StoredFile(f, f.size(), f.size())).toList(),
                Map.of(), true);
    }

    /**
     * @param stored the files with different contents
     * @param originals for the path of each other file the stored one with the same content
     * @param severalCabinets whether wixl can write more than one cabinet, and store it outside of the MSI
     */
    public static FileLayout of(InstallerConfig config, Payload payload, List<StoredFile> stored,
            Map<String, PayloadFile> originals, boolean severalCabinets) {
        Map<String, Integer> cabinets = new HashMap<>();
        int cabinet = 1;
        int files = 0;
        long bytes = 0;
        long packed = 0;
        for (StoredFile file : stored) {
            boolean full = files >= CABINET_FILES || files > 0 && bytes + file.size() > CABINET_BYTES;
            if (severalCabinets && full) {
                cabinet++;
                files = 0;
                bytes = 0;
            }
            files++;
            bytes += file.size();
            packed += file.packedSize();
            cabinets.put(file.file().path(), cabinet);
        }
        boolean embedded = switch (config.packaging().cabinets()) {
            case EMBEDDED -> true;
            case SEPARATE -> !severalCabinets;
            case AUTO -> !severalCabinets || packed <= EMBEDDED_BYTES;
        };
        return new FileLayout(isLarge(payload), embedded, cabinet, packed, cabinets, Map.copyOf(originals));
    }

    static boolean isLarge(Payload payload) {
        return payload.files().size() > LARGE_FILES || payload.totalSize() > LARGE_BYTES;
    }

    /** Whether files with the same content have to be found and stored only once. */
    public static boolean storesOnce(InstallerConfig config, Payload payload) {
        Duplicates duplicates = config.packaging().duplicates();
        return duplicates == Duplicates.ONCE || duplicates == Duplicates.AUTO && isLarge(payload);
    }

    /** Whether the files of a directory are one component. Copies need that, because they cannot identify a component. */
    boolean componentPerDirectory() {
        return large || !originals.isEmpty();
    }

    public boolean hasCopies() {
        return !originals.isEmpty();
    }

    /** Whether the cabinets are part of the MSI. */
    public boolean embedded() {
        return embedded;
    }

    /** Whether the cabinets make the MSI larger than Windows supports. */
    public boolean tooLargeToEmbed() {
        return embedded && packedSize > MAX_EMBEDDED_BYTES;
    }

    public int cabinetCount() {
        return cabinetCount;
    }

    public static String cabinetName(int number) {
        return "cab" + number + ".cab";
    }

    int cabinetOf(PayloadFile file) {
        return cabinets.getOrDefault(file.path(), 1);
    }

    /** The stored file with the same content, if this one is a copy. */
    Optional<PayloadFile> originalOf(PayloadFile file) {
        return Optional.ofNullable(originals.get(file.path()));
    }
}
