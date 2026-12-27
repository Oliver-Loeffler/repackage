package net.raumzeitfalle.repackage.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static net.raumzeitfalle.repackage.TestConfigs.config;
import static net.raumzeitfalle.repackage.TestConfigs.withZip;
import static net.raumzeitfalle.repackage.TestConfigs.zip;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import net.raumzeitfalle.repackage.config.InstallerConfig.ExtraItem;
import net.raumzeitfalle.repackage.config.InstallerConfig.Scope;
import net.raumzeitfalle.repackage.config.InstallerConfig.Upload;
import net.raumzeitfalle.repackage.config.Payload.PayloadFile;
import net.raumzeitfalle.repackage.config.Payload.Source;

class PayloadTest {

    @Test
    void listsFilesAndImplicitDirectories() {
        Payload payload = Payload.of(withZip(false, "a/b/c.txt", "a b/", "root.txt"));

        assertEquals(List.of("a/b/c.txt", "root.txt"), paths(payload));
        assertEquals(List.of("a", "a b", "a/b"), List.copyOf(payload.directories()));
        assertEquals(List.of(), payload.problems());
    }

    @Test
    void leavesOutTheTopLevelDirectory() {
        Payload payload = Payload.of(withZip(true, "app-1.0/", "app-1.0/bin/app.exe", "app-1.0/readme.txt"));

        assertEquals(List.of("bin/app.exe", "readme.txt"), paths(payload));
        assertEquals(List.of("bin"), List.copyOf(payload.directories()));
    }

    @Test
    void keepsDirectoriesIfThereIsNoCommonOne() {
        assertEquals(List.of("a/x.txt", "b/y.txt"), paths(Payload.of(withZip(true, "a/x.txt", "b/y.txt"))));
        assertEquals(List.of("a/x.txt", "y.txt"), paths(Payload.of(withZip(true, "a/x.txt", "y.txt"))));
    }

    @Test
    void extraFileReplacesFileOfZipIgnoringCase() {
        ExtraItem extra = new ExtraItem("CONF\\App.properties", false, 5, new Upload("u1", "App.properties"));
        Payload payload = Payload.of(config(Scope.PER_USER, List.of(), List.of(), List.of(extra), null,
                zip(false, "conf/app.properties", "app.exe")));

        assertEquals(2, payload.files().size());
        PayloadFile file = payload.file("conf/app.properties").orElseThrow();
        assertEquals("u1", assertInstanceOf(Source.FromUpload.class, file.source()).key());
        assertEquals(List.of(), payload.problems());
    }

    @ParameterizedTest
    @ValueSource(strings = { "../evil.exe", "a/../../evil.exe", "C:\\evil.exe", "a/con.txt", "a/b?.txt",
            "a/dot." })
    void rejectsPathsThatWindowsCannotStore(String path) {
        Payload payload = Payload.of(withZip(false, path, "good.txt"));

        assertEquals(List.of("good.txt"), paths(payload));
        assertEquals("zip", payload.problems().getFirst().field());
    }

    @Test
    void treatsAbsolutePathsInZipAsRelative() {
        assertEquals(List.of("etc/hosts"), paths(Payload.of(withZip(false, "/etc/hosts"))));
    }

    @Test
    void reportsConflicts() {
        assertTrue(message(withZip(false, "A.txt", "a.txt")).contains("same file"));
        assertTrue(message(withZip(false, "bin", "bin/app.exe")).contains("both a file and a directory"));
    }

    private static String message(InstallerConfig config) {
        return Payload.of(config).problems().getFirst().message();
    }

    private static List<String> paths(Payload payload) {
        return payload.files().stream().map(PayloadFile::path).toList();
    }
}
