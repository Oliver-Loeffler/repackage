package net.raumzeitfalle.repackage.build;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.EnvironmentVariable;
import net.raumzeitfalle.repackage.config.InstallerConfig.FailureMode;
import net.raumzeitfalle.repackage.wix.WixGenerator;

/** The command lines that build the MSI from the main.wxs in the current directory. */
final class BuildCommands {

    /** Types and options of custom actions, from the documentation of Windows Installer. */
    private static final int COMMAND_LINE_IN_DIRECTORY = 34;
    private static final int CONTINUE = 64;
    private static final int IN_SCRIPT = 1024;
    private static final int NO_IMPERSONATE = 2048;

    /** Attributes of components. */
    private static final int SHARED = 8;
    private static final int COMPONENT_64_BIT = 256;

    private BuildCommands() {
    }

    /** @param options additional options for wixl */
    static List<List<String>> create(String wixl, String msibuild, InstallerConfig config, List<String> options,
            String output) {
        List<List<String>> commands = new ArrayList<>();
        List<String> build = new ArrayList<>(List.of(wixl, "-v", "-a", config.arch().name().toLowerCase()));
        build.addAll(options);
        build.addAll(List.of("-o", output, "main.wxs"));
        commands.add(build);
        config.environment().stream().map(EnvironmentVariable::name).distinct()
                .forEach(name -> commands.add(List.of(msibuild, output, "-q", markForRemoval(config, name))));
        for (int i = 0; i < config.executions().size(); i++) {
            commands.add(List.of(msibuild, output, "-q",
                    setWorkingDirectory(config, i, config.executions().get(i).onFailure())));
        }
        if (config.usesFontTable()) {
            commands.add(List.of(msibuild, output, "-i", WixGenerator.FONT_TABLE));
            commands.add(List.of(msibuild, output, "-q", shareFonts(config)));
        }
        return commands;
    }

    /**
     * Other packages may install the same font. With this attribute Windows counts them, and only the uninstall of the last
     * one deletes it. wixl ignores the attribute SharedDllRefCount.
     */
    private static String shareFonts(InstallerConfig config) {
        int attributes = SHARED | (config.arch() == InstallerConfig.Arch.X64 ? COMPONENT_64_BIT : 0);
        return "UPDATE Component SET Attributes=" + attributes + " WHERE Directory_='" + WixGenerator.FONT_DIRECTORY + "'";
    }

    /**
     * wixl does not support the attribute Directory of custom actions. In the main.wxs they are of the type 50, where
     * INSTALLDIR would have to contain the path of the program. The type 34 only differs in its number, and there
     * INSTALLDIR is the working directory.
     */
    private static String setWorkingDirectory(InstallerConfig config, int index, FailureMode onFailure) {
        int type = COMMAND_LINE_IN_DIRECTORY | IN_SCRIPT | (config.perMachine() ? NO_IMPERSONATE : 0)
                | (onFailure == FailureMode.CONTINUE ? CONTINUE : 0);
        return "UPDATE CustomAction SET Type=" + type + " WHERE Action='" + WixGenerator.executionId(index) + "'";
    }

    /**
     * wixl 0.106 inverts the attribute Permanent of environment variables, so that they would stay after an uninstall.
     * In the MSI a minus sign before the name marks the variables that have to be removed. With a version of wixl that
     * sets it, this does not find the name without the minus sign and changes nothing.
     */
    private static String markForRemoval(InstallerConfig config, String variable) {
        String system = config.perMachine() ? "*" : "";
        return "UPDATE Environment SET Name='=-" + system + variable + "' WHERE Name='=" + system + variable + "'";
    }

    /** The command as it has to be entered in a shell. */
    static String toShell(List<String> command) {
        return command.stream()
                .map(argument -> argument.matches("[A-Za-z0-9_./=-]+") ? argument
                        : "\"" + argument.replaceAll("[\"\\\\$`]", "\\\\$0") + "\"")
                .collect(Collectors.joining(" "));
    }
}
