package net.raumzeitfalle.repackage.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static net.raumzeitfalle.repackage.TestConfigs.config;
import static net.raumzeitfalle.repackage.TestConfigs.withFeatureFolders;
import static net.raumzeitfalle.repackage.TestConfigs.withZip;
import static net.raumzeitfalle.repackage.TestConfigs.zip;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import net.raumzeitfalle.repackage.config.InstallerConfig.ExtraItem;
import net.raumzeitfalle.repackage.config.InstallerConfig.Scope;
import net.raumzeitfalle.repackage.config.InstallerConfig.Shortcut;
import net.raumzeitfalle.repackage.config.InstallerConfig.ShortcutType;
import net.raumzeitfalle.repackage.config.InstallerConfig.Upload;
import net.raumzeitfalle.repackage.config.Payload.PayloadDirectory;
import net.raumzeitfalle.repackage.config.Payload.PayloadFile;
import net.raumzeitfalle.repackage.config.Payload.Source;

class PayloadTest {

    @Test
    void listsFilesAndImplicitDirectories() {
        Payload payload = Payload.of(withZip(false, "a/b/c.txt", "a b/", "root.txt"));

        assertEquals(List.of("a/b/c.txt", "root.txt"), paths(payload));
        assertEquals(List.of("a", "a b", "a/b"), directories(payload));
        assertEquals(List.of(), payload.problems());
    }

    @Test
    void leavesOutTheTopLevelDirectory() {
        Payload payload = Payload.of(withZip(true, "app-1.0/", "app-1.0/bin/app.exe", "app-1.0/readme.txt"));

        assertEquals(List.of("bin/app.exe", "readme.txt"), paths(payload));
        assertEquals(List.of("bin"), directories(payload));
    }

    @Test
    void keepsDirectoriesIfThereIsNoCommonOne() {
        assertEquals(List.of("a/x.txt", "b/y.txt"), paths(Payload.of(withZip(true, "a/x.txt", "b/y.txt"))));
        assertEquals(List.of("a/x.txt", "y.txt"), paths(Payload.of(withZip(true, "a/x.txt", "y.txt"))));
    }

    @Test
    void extraFileReplacesFileOfZipIgnoringCase() {
        ExtraItem extra = new ExtraItem("CONF\\App.properties", false, 5, new Upload("u1", "App.properties"), "");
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

    @Test
    void filesOfTheZipBelongToTheFeatureOfTheNearestFolder() {
        Payload payload = Payload.of(withFeatureFolders(
                withZip(true, "app/a.exe", "app/docs/a.txt", "app/docs/api/b.txt", "app/docs/license/c.txt", "app/docs2/d.txt"),
                "DOCS\\", "Docs", "docs/license", ""));

        assertEquals(List.of("a.exe:", "docs/a.txt:Docs", "docs/api/b.txt:Docs", "docs/license/c.txt:", "docs2/d.txt:"),
                payload.files().stream().map(file -> file.path() + ":" + file.feature()).toList());
        assertEquals(List.of(new PayloadDirectory("docs", Set.of("", "Docs"), null),
                new PayloadDirectory("docs/api", Set.of("Docs"), null),
                new PayloadDirectory("docs/license", Set.of(""), null),
                new PayloadDirectory("docs2", Set.of(""), null)), payload.directories());
        assertTrue(payload.hasZipDirectory("Docs\\API"));
        assertFalse(payload.hasZipDirectory("app"));
        assertFalse(payload.hasZipDirectory("docs/a.txt"));
    }

    @Test
    void additionalFilesAndWebLinksHaveTheirOwnFeature() {
        List<Shortcut> links = List.of(new Shortcut("Web", ShortcutType.URL, "https://example.org", "", "", "", null, "Docs"));
        List<ExtraItem> extras = List.of(new ExtraItem("docs/a.txt", false, 1, new Upload("u1", "a.txt"), "Tools"),
                new ExtraItem("docs/b.txt", false, 1, new Upload("u2", "b.txt"), ""),
                new ExtraItem("data/empty", true, 0, null, "Tools"));

        Payload payload = Payload.of(withFeatureFolders(
                config(Scope.PER_USER, links, List.of(), extras, null, zip(false, "docs/a.txt", "docs/none/")),
                "docs", "Docs"));

        assertEquals(List.of("docs/a.txt:Tools", "docs/b.txt:", "Links/Web.url:Docs"),
                payload.files().stream().map(file -> file.path() + ":" + file.feature()).toList());
        assertEquals(List.of(new PayloadDirectory("data", Set.of("Tools"), null),
                new PayloadDirectory("data/empty", Set.of("Tools"), "Tools"),
                new PayloadDirectory("docs", Set.of("", "Docs", "Tools"), null),
                new PayloadDirectory("docs/none", Set.of("Docs"), "Docs"),
                new PayloadDirectory("Links", Set.of("Docs"), null)), payload.directories());
    }

    /** The user has asked for the directory, so it does not depend on the features of the files in it. */
    @Test
    void additionalDirectoryIsCreatedWithoutItsContents() {
        List<ExtraItem> extras = List.of(new ExtraItem("docs", true, 0, null, ""));

        Payload payload = Payload.of(withFeatureFolders(
                config(Scope.PER_USER, List.of(), List.of(), extras, null, zip(false, "docs/a.txt")), "docs", "Docs"));

        assertEquals(List.of(new PayloadDirectory("docs", Set.of("", "Docs"), "")), payload.directories());
    }

    private static List<String> directories(Payload payload) {
        return payload.directories().stream().map(PayloadDirectory::path).toList();
    }

    private static String message(InstallerConfig config) {
        return Payload.of(config).problems().getFirst().message();
    }

    private static List<String> paths(Payload payload) {
        return payload.files().stream().map(PayloadFile::path).toList();
    }
}
