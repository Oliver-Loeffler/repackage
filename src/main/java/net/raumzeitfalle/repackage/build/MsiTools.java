package net.raumzeitfalle.repackage.build;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import jakarta.enterprise.context.ApplicationScoped;

import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.Cabinets;
import net.raumzeitfalle.repackage.config.Payload;
import net.raumzeitfalle.repackage.config.Problem;

/**
 * Finds the executables of msitools. A build of the upstream sources has precedence over the installed package, because
 * it has more features. It is searched for each time, so a new build is used without a restart.
 */
@ApplicationScoped
public class MsiTools {

    private static final Duration VERSION_TIMEOUT = Duration.ofSeconds(10);

    /** For a wixl that only writes one cabinet, which has a single folder with at most 65535 blocks of 32 KiB. */
    private static final int SINGLE_CABINET_FILES = 65535;
    private static final long SINGLE_CABINET_BYTES = 65535L * 32768;

    private static final String CABINET_TEST = """
            <Wix xmlns="http://schemas.microsoft.com/wix/2006/wi">
              <Product Id="*" Name="Test" Manufacturer="Test" Version="1.0.0" Language="1033"
                  UpgradeCode="12345678-90AB-CDEF-1234-567890ABCDEF">
                <Package InstallerVersion="500" Compressed="yes"/>
                <Media Id="1" Cabinet="cab1.cab" EmbedCab="no"/>
                <Media Id="2" Cabinet="cab2.cab" EmbedCab="no"/>
                <Directory Id="TARGETDIR" Name="SourceDir">
                  <Component Id="Test" Guid="12345678-90AB-CDEF-1234-567890ABCDE0">
                    <File Id="One" Name="one.wxs" Source="test.wxs" KeyPath="yes"/>
                    <File Id="Two" Name="two.wxs" Source="test.wxs" DiskId="2"/>
                  </Component>
                </Directory>
                <Feature Id="Main" Level="1"><ComponentRef Id="Test"/></Feature>
              </Product>
            </Wix>
            """;

    /**
     * @param directoryDialog whether this wixl has the dialogs to choose the installation directory
     * @param featureDialog whether it has the one to select features
     * @param severalCabinets whether it can distribute the files over several cabinets, and store these outside of the MSI
     */
    public record Wixl(String version, boolean directoryDialog, boolean featureDialog, boolean severalCabinets) {
    }

    private record CachedWixl(Path file, FileTime modified, Wixl wixl) {
    }

    private final PackagingConfig settings;
    private volatile CachedWixl cache;

    MsiTools(PackagingConfig settings) {
        this.settings = settings;
    }

    public String wixl() {
        return find(settings.wixl(), "wixl");
    }

    public String msiinfo() {
        return find(settings.msiinfo(), "msiinfo");
    }

    public String msibuild() {
        return find(settings.msibuild(), "msibuild");
    }

    private String find(Optional<String> configured, String name) {
        return configured.orElseGet(() -> {
            Path upstream = settings.msitoolsHome().toAbsolutePath().resolve("bin").resolve(name);
            return Files.isExecutable(upstream) ? upstream.toString() : name;
        });
    }

    /** The tools that are needed but not installed. */
    public List<String> missing() {
        return Stream.of(wixl(), msiinfo(), msibuild()).filter(tool -> locate(tool).isEmpty()).toList();
    }

    /** Empty if wixl is not installed or does not run. */
    public Optional<Wixl> inspectWixl() {
        Optional<Path> executable = locate(wixl());
        if (executable.isEmpty()) {
            return Optional.empty();
        }
        try {
            Path file = executable.get().toRealPath();
            FileTime modified = Files.getLastModifiedTime(file);
            CachedWixl cached = cache;
            if (cached == null || !cached.file().equals(file) || !cached.modified().equals(modified)) {
                List<String> output = new ArrayList<>();
                int exitCode = ToolRunner.run(List.of(file.toString(), "--version"), file.getParent(), VERSION_TIMEOUT,
                        output::add, line -> { });
                if (exitCode != 0 || output.isEmpty()) {
                    return Optional.empty();
                }
                String version = output.getFirst().strip();
                Path dialogs = file.getParent().resolveSibling("share").resolve("wixl-" + version).resolve("ext/ui");
                cached = new CachedWixl(file, modified,
                        new Wixl(version, Files.exists(dialogs.resolve("WixUI_InstallDir.wxs")),
                                Files.exists(dialogs.resolve("CustomizeDlg.wxs")),
                                writesSeveralCabinets(file)));
                cache = cached;
            }
            return Optional.of(cached.wixl());
        } catch (IOException | PackagingException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    /** The version number does not tell this, because it depends on the patch in scripts/build-msitools.sh. */
    private static boolean writesSeveralCabinets(Path wixl)
            throws IOException, PackagingException, InterruptedException {
        Path directory = Files.createTempDirectory("repackage-wixl");
        Path source = directory.resolve("test.wxs");
        Path second = directory.resolve("cab2.cab");
        try {
            Files.writeString(source, CABINET_TEST);
            int exitCode = ToolRunner.run(List.of(wixl.toString(), "-o", "test.msi", "test.wxs"), directory,
                    VERSION_TIMEOUT, line -> { }, line -> { });
            return exitCode == 0 && Files.exists(second) && Archives.cabinetFileCount(second) == 1;
        } finally {
            for (String name : List.of("test.wxs", "test.msi", "cab1.cab", "cab2.cab")) {
                Files.deleteIfExists(directory.resolve(name));
            }
            Files.deleteIfExists(directory);
        }
    }

    /** Settings that the available wixl does not support. */
    public List<Problem> problems(InstallerConfig config, Payload payload) {
        Optional<Wixl> available = inspectWixl();
        if (available.isEmpty()) {
            return List.of();
        }
        Wixl wixl = available.get();
        String solution = ". Run scripts/build-msitools.sh to get a version that does";
        List<Problem> problems = new ArrayList<>();
        if (config.dialogs().choosesDirectory() && !wixl.directoryDialog()) {
            problems.add(new Problem("dialogs.directoryChoice",
                    "wixl " + wixl.version() + " does not have this dialog" + solution));
        }
        if (config.choosesFeatures() && !wixl.featureDialog()) {
            problems.add(new Problem("features", "wixl " + wixl.version() + " does not have the dialog to select them"
                    + solution + ", or turn off the setup wizard"));
        }
        if (!wixl.severalCabinets()) {
            if (config.packaging().cabinets() == Cabinets.SEPARATE) {
                problems.add(new Problem("packaging.cabinets",
                        "wixl " + wixl.version() + " does not support separate files" + solution));
            }
            if (payload.files().size() > SINGLE_CABINET_FILES || payload.totalSize() > SINGLE_CABINET_BYTES) {
                problems.add(new Problem("zip", String.format(Locale.ENGLISH,
                        "%,d files with %,d MB do not fit into one cabinet, and wixl %s does not support several ones%s",
                        payload.files().size(), payload.totalSize() / 1_000_000, wixl.version(), solution)));
            }
        }
        return problems;
    }

    static Optional<Path> locate(String tool) {
        String searchPath = System.getenv().getOrDefault("PATH", "");
        return Stream.of(searchPath.split(File.pathSeparator)).map(directory -> Path.of(directory).resolve(tool))
                .filter(Files::isExecutable).findFirst();
    }
}
