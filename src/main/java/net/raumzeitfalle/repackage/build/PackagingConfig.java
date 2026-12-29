package net.raumzeitfalle.repackage.build;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

import io.quarkus.runtime.configuration.MemorySize;
import io.smallrye.config.ConfigMapping;

@ConfigMapping(prefix = "repackage")
public interface PackagingConfig {

    Path workDir();

    /** New jobs are rejected if they would leave less free space than this. */
    MemorySize minFreeSpace();

    int maxConcurrentBuilds();

    Duration toolTimeout();

    Duration retention();

    /** How many logs of ended jobs are kept for each user after the files were deleted. */
    int maxJobLogs();

    /** Where scripts/build-msitools.sh installs its result. */
    Path msitoolsHome();

    Optional<String> wixl();

    Optional<String> msiinfo();

    Optional<String> msibuild();

    /** Removes debug information from Windows programs. */
    Optional<String> strip();

    /** Reads SVG images. */
    Optional<String> rsvgConvert();
}
