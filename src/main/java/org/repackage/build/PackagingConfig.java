package org.repackage.build;

import java.nio.file.Path;
import java.time.Duration;

import io.smallrye.config.ConfigMapping;

@ConfigMapping(prefix = "repackage")
public interface PackagingConfig {

    Path workDir();

    int maxConcurrentBuilds();

    Duration toolTimeout();

    Duration retention();

    String wixl();

    String msiinfo();

    String msibuild();
}
