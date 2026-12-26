package org.repackage.build;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import jakarta.enterprise.context.ApplicationScoped;

import org.repackage.config.InstallerConfig;
import org.repackage.config.Problem;

/**
 * Finds the executables of msitools. A build of the upstream sources has precedence over the installed package, because
 * it has more features. It is searched for each time, so a new build is used without a restart.
 */
@ApplicationScoped
public class MsiTools {

    private static final Duration VERSION_TIMEOUT = Duration.ofSeconds(10);

    /** @param directoryDialog whether this wixl has the dialogs to choose the installation directory */
    public record Wixl(String version, boolean directoryDialog) {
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
                        new Wixl(version, Files.exists(dialogs.resolve("WixUI_InstallDir.wxs"))));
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

    /** Settings that the available wixl does not support. */
    public List<Problem> problems(InstallerConfig config) {
        Optional<Wixl> wixl = inspectWixl();
        if (!config.dialogs().choosesDirectory() || wixl.isEmpty() || wixl.get().directoryDialog()) {
            return List.of();
        }
        return List.of(new Problem("dialogs.directoryChoice", "wixl " + wixl.get().version()
                + " does not have this dialog. Run scripts/build-msitools.sh to get a newer version"));
    }

    private static Optional<Path> locate(String tool) {
        String searchPath = System.getenv().getOrDefault("PATH", "");
        return Stream.of(searchPath.split(File.pathSeparator)).map(directory -> Path.of(directory).resolve(tool))
                .filter(Files::isExecutable).findFirst();
    }
}
