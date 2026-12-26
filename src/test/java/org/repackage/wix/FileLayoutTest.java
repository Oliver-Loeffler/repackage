package org.repackage.wix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.repackage.TestConfigs;
import org.repackage.config.InstallerConfig;
import org.repackage.config.InstallerConfig.*;
import org.repackage.config.Payload;
import org.repackage.wix.FileLayout.StoredFile;

class FileLayoutTest {

    private static final long GB = 1_000_000_000;

    private static InstallerConfig config(Packaging packaging, long... sizes) {
        List<ZipItem> items = IntStream.range(0, sizes.length)
                .mapToObj(i -> new ZipItem(String.format("%06d", i), sizes[i])).toList();
        return TestConfigs.with(TestConfigs.config(Scope.PER_USER, List.of(), List.of(), List.of(), null,
                new Zip("a.zip", false, items)), packaging);
    }

    private static FileLayout layout(InstallerConfig config, long packedSize, boolean severalCabinets) {
        Payload payload = Payload.of(config);
        List<StoredFile> files = payload.files().stream()
                .map(file -> new StoredFile(file, file.size(), packedSize)).toList();
        return FileLayout.of(config, payload, files, Map.of(), severalCabinets);
    }

    @Test
    void smallPackageIsNotSplit() {
        FileLayout layout = layout(config(null, 5, 6), 1, true);

        assertEquals(1, layout.cabinetCount());
        assertTrue(layout.embedded());
        assertFalse(layout.componentPerDirectory());
    }

    @Test
    void startsNewCabinetBeforeTheLimits() {
        InstallerConfig bySize = config(null, FileLayout.CABINET_BYTES, 1, FileLayout.CABINET_BYTES + 5, 1, 1);
        FileLayout layout = layout(bySize, 1, true);

        assertEquals(List.of(1, 2, 3, 4, 4), Payload.of(bySize).files().stream().map(layout::cabinetOf).toList());
        assertTrue(layout.componentPerDirectory());
        assertEquals(1, layout(config(null, new long[FileLayout.CABINET_FILES]), 1, true).cabinetCount());
        assertEquals(2, layout(config(null, new long[FileLayout.CABINET_FILES + 1]), 1, true).cabinetCount());
        assertEquals(1, layout(config(null, new long[FileLayout.CABINET_FILES + 1]), 1, false).cabinetCount());
    }

    @ParameterizedTest
    @CsvSource({ "AUTO,1,true,false", "AUTO,2,false,false", "EMBEDDED,1,true,false", "EMBEDDED,2,true,true",
            "SEPARATE,0,false,false" })
    void separatesLargeCabinets(Cabinets cabinets, long gigabytes, boolean embedded, boolean tooLarge) {
        FileLayout layout = layout(config(new Packaging(null, cabinets, false, false), 5), gigabytes * GB, true);

        assertEquals(embedded, layout.embedded());
        assertEquals(tooLarge, layout.tooLargeToEmbed());
    }

    @ParameterizedTest
    @CsvSource({ ",1,true", "AUTO,10000,false", "AUTO,10001,true", "ONCE,1,true", "EACH,10001,false" })
    void findsDuplicates(Duplicates duplicates, int files, boolean once) {
        InstallerConfig config = config(new Packaging(duplicates, null, false, false), new long[files]);

        assertEquals(once, FileLayout.storesOnce(config, Payload.of(config)));
    }

    @Test
    void splitsCommentsBetweenCharacters() {
        assertEquals(List.of("ab", "c", "\uD83D\uDE00", "d"), WixGenerator.splitComment("abc\uD83D\uDE00d", 2));
        assertEquals(List.of(""), WixGenerator.splitComment("", 2));
    }
}
