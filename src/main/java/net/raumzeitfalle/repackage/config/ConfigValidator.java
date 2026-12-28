package net.raumzeitfalle.repackage.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import net.raumzeitfalle.repackage.config.InstallerConfig.Cleanup;
import net.raumzeitfalle.repackage.config.InstallerConfig.EnvironmentMode;
import net.raumzeitfalle.repackage.config.InstallerConfig.EnvironmentVariable;
import net.raumzeitfalle.repackage.config.InstallerConfig.Execution;
import net.raumzeitfalle.repackage.config.InstallerConfig.ExtraItem;
import net.raumzeitfalle.repackage.config.InstallerConfig.Feature;
import net.raumzeitfalle.repackage.config.InstallerConfig.FeatureField;
import net.raumzeitfalle.repackage.config.InstallerConfig.Scope;
import net.raumzeitfalle.repackage.config.InstallerConfig.Shortcut;
import net.raumzeitfalle.repackage.config.InstallerConfig.ShortcutType;
import net.raumzeitfalle.repackage.config.Payload.PayloadFile;

/** Checks whether an installer can be built from a configuration. */
public final class ConfigValidator {

    private static final Pattern VERSION = Pattern.compile("(\\d{1,5})\\.(\\d{1,5})(?:\\.(\\d{1,5}))?(?:\\.(\\d{1,5}))?");
    private static final Pattern ICON = Pattern.compile("(?i)\\.(ico|svg|png|jpe?g)$");
    private static final Pattern UUID = Pattern.compile("[0-9A-F]{8}(-[0-9A-F]{4}){3}-[0-9A-F]{12}");
    private static final Pattern VARIABLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.()-]*");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\x{FFFE}\\x{FFFF}\\p{Cs}]");
    private static final Set<String> URL_SCHEMES = Set.of("http", "https", "mailto");

    /** The MSI allows 38 characters and dots. The generator needs both for the parts of large features. */
    private static final Pattern FEATURE_ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,29}");
    /** The first one means all features in a command line, the others are for everything that is always installed. */
    private static final Pattern RESERVED_FEATURE_ID = Pattern.compile("(?i)all|main\\d*");

    /** The range of the sequence numbers in the MSI that is free for them. */
    private static final int MAX_EXECUTIONS = 99;
    /** Windows allows 8191 characters for a command, and this leaves some for the rest of it. */
    private static final int MAX_CLEANUP_COMMAND = 7000;

    private final InstallerConfig config;
    private final Payload payload;
    private final boolean zipOptional;
    private final List<Problem> problems = new ArrayList<>();

    private ConfigValidator(InstallerConfig config, Payload payload, boolean zipOptional) {
        this.config = config;
        this.payload = payload;
        this.zipOptional = zipOptional;
    }

    public static List<Problem> validate(InstallerConfig config, Payload payload) {
        return validate(config, payload, false);
    }

    /** @param zipOptional accepts that there are no files, or that settings refer to files that are not there */
    public static List<Problem> validate(InstallerConfig config, Payload payload, boolean zipOptional) {
        ConfigValidator validator = new ConfigValidator(config, payload, zipOptional);
        validator.checkApplication();
        validator.checkShortcuts();
        validator.checkEnvironment();
        validator.checkExtras();
        validator.checkExecutions();
        validator.checkCleanup();
        validator.checkFeatures();
        validator.checkFeatureFolders();
        validator.problems.addAll(payload.problems());
        if (payload.isEmpty() && !zipOptional) {
            validator.add("zip", "there are no files to install, select a ZIP file");
        }
        return validator.problems;
    }

    private void checkApplication() {
        if (checkText("name", config.name(), 128)) {
            // The name is the default for directories, so it only has to be a valid one if it is used like that.
            if (config.subdirectory().isEmpty()) {
                addIfPresent("name", WindowsPath.problemWithName(config.name()));
            }
            if (config.startMenuFolder().isEmpty() && !config.shortcuts().isEmpty()) {
                addIfPresent("name", WindowsPath.problemWithName(config.name()));
            }
        }
        checkText("manufacturer", config.manufacturer(), 128);
        checkVersion();
        if (!UUID.matcher(config.upgradeCode()).matches()) {
            add("upgradeCode", "must be a UUID like 12345678-90AB-CDEF-1234-567890ABCDEF");
        }
        if (config.scope() == null) {
            add("scope", "must be selected");
        } else if (config.scope() == Scope.PER_USER && config.userLocation() == null) {
            add("userLocation", "must be selected");
        }
        if (!config.subdirectory().isEmpty()) {
            addIfPresent("subdirectory", WindowsPath.problemWithPath(config.subdirectory()));
        }
        if (!config.startMenuFolder().isEmpty()) {
            addIfPresent("startMenuFolder", WindowsPath.problemWithPath(config.startMenuFolder()));
        }
        if (!config.fileName().isEmpty() && checkText("fileName", config.fileName(), FileNames.NAME_BYTES)) {
            addIfPresent("fileName", FileNames.problem(config.fileName()));
        }
        checkIcon("iconPath", config);
    }

    private void checkVersion() {
        var matcher = VERSION.matcher(config.version());
        if (!matcher.matches()) {
            add("version", "must have two to four numbers, like 1.4.2");
        } else if (Integer.parseInt(matcher.group(1)) > 255 || Integer.parseInt(matcher.group(2)) > 255) {
            add("version", "the first two numbers must not be greater than 255");
        } else if (matcher.group(3) != null && Integer.parseInt(matcher.group(3)) > 65535) {
            add("version", "the third number must not be greater than 65535");
        }
    }

    private void checkShortcuts() {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < config.shortcuts().size(); i++) {
            Shortcut shortcut = config.shortcuts().get(i);
            String field = "shortcuts[" + i + "].";
            Optional<String> nameProblem = WindowsPath.problemWithName(shortcut.name());
            addIfPresent(field + "name", nameProblem);
            if (nameProblem.isEmpty() && !names.add(shortcut.name().toLowerCase(Locale.ROOT))) {
                add(field + "name", "there is another entry with this name");
            }
            if (!shortcut.description().isEmpty()) {
                checkText(field + "description", shortcut.description(), 255);
            }
            if (shortcut.type() == ShortcutType.URL) {
                checkUrl(field + "target", shortcut.target());
            } else {
                checkInstalledFile(field + "target", shortcut.target());
                checkSameFeature(field, shortcut.target(), shortcut.feature());
                if (!shortcut.arguments().isEmpty() && checkText(field + "arguments", shortcut.arguments(), 255)) {
                    addIfPresent(field + "arguments", FormattedText.problem(shortcut.arguments()));
                }
            }
            checkIcon(field + "iconPath", shortcut);
        }
    }

    private void checkIcon(String field, IconChoice icon) {
        if (icon.iconUpload() == null && !icon.iconPath().isEmpty()) {
            if (!ICON.matcher(icon.iconPath()).find()) {
                add(field, "must be an ICO, SVG, PNG or JPEG file");
            } else {
                checkInstalledFile(field, icon.iconPath());
            }
        }
    }

    private void checkUrl(String field, String url) {
        try {
            URI uri = new URI(url);
            if (uri.getScheme() == null || !URL_SCHEMES.contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
                add(field, "must start with https://, http:// or mailto:");
            }
        } catch (java.net.URISyntaxException e) {
            add(field, "is not a valid address");
        }
    }

    private void checkInstalledFile(String field, String path) {
        if (path.isEmpty()) {
            add(field, "must be selected");
        } else if (payload.file(path).isEmpty() && !zipOptional) {
            add(field, "\"" + path + "\" is neither in the ZIP nor in the additional files");
        }
    }

    /** Something that is installed must not need a file that the user has left out. */
    private void checkSameFeature(String field, String path, String selected) {
        String needed = payload.file(path).map(PayloadFile::feature).orElse("");
        if (!needed.isEmpty() && !needed.equals(selected)) {
            String name = config.features().stream().filter(feature -> feature.id().equals(needed)).map(Feature::name)
                    .findFirst().orElse(needed);
            add(field + "feature", "needs the feature \"" + name + "\", because \"" + path + "\" is only installed with it");
        }
    }

    private void checkFeatures() {
        Set<String> used = config.featureFields().stream().map(FeatureField::feature).collect(Collectors.toSet());
        Set<String> names = new HashSet<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < config.features().size(); i++) {
            Feature feature = config.features().get(i);
            String field = "features[" + i + "].";
            if (checkText(field + "name", feature.name(), 64) && !names.add(feature.name().toLowerCase(Locale.ROOT))) {
                add(field + "name", "there is another feature with this name");
            }
            if (!feature.description().isEmpty()) {
                checkText(field + "description", feature.description(), 255);
            }
            if (feature.name().isEmpty() && feature.id().isEmpty()) {
                continue; // the front end creates the ID from the name
            }
            if (!FEATURE_ID.matcher(feature.id()).matches()) {
                add(field + "id", "must have up to 30 letters, digits and underscores, and must not start with a digit");
            } else if (RESERVED_FEATURE_ID.matcher(feature.id()).matches()) {
                add(field + "id", "\"" + feature.id() + "\" has a special meaning, use another ID");
            } else if (!ids.add(feature.id().toLowerCase(Locale.ROOT))) {
                add(field + "id", "there is another feature with this ID");
            } else if (!used.contains(feature.id())) {
                add(field + "name", "nothing belongs to this feature, select it for a folder of the ZIP file or another element");
            }
        }
        Set<String> known = config.features().stream().map(Feature::id).collect(Collectors.toSet());
        for (FeatureField field : config.featureFields()) {
            if (!field.feature().isEmpty() && !known.contains(field.feature())) {
                add(field.field(), "there is no feature with the ID \"" + field.feature() + "\"");
            }
        }
    }

    private void checkFeatureFolders() {
        Set<String> paths = new HashSet<>();
        for (int i = 0; i < config.featureFolders().size(); i++) {
            String path = config.featureFolders().get(i).path();
            String field = "featureFolders[" + i + "].path";
            Optional<String> problem = WindowsPath.problemWithPath(path);
            if (problem.isPresent()) {
                addIfPresent(field, problem);
            } else if (!paths.add(Payload.key(WindowsPath.normalize(path)))) {
                add(field, "there is another entry for this folder");
            } else if (!payload.hasZipDirectory(path) && !zipOptional) {
                add(field, "\"" + path + "\" is not a folder of the ZIP file");
            }
        }
    }

    private void checkEnvironment() {
        for (int i = 0; i < config.environment().size(); i++) {
            EnvironmentVariable variable = config.environment().get(i);
            String field = "environment[" + i + "].";
            if (!VARIABLE_NAME.matcher(variable.name()).matches()) {
                add(field + "name", "must start with a letter and must not contain spaces or special characters");
            } else if (config.environment().subList(0, i).stream().anyMatch(other -> collide(other, variable))) {
                add(field + "name", "there is another variable with this name");
            }
            if (checkText(field + "value", variable.value(), 4096)) {
                addIfPresent(field + "value", FormattedText.problem(variable.value()));
            }
        }
    }

    /** Several features can add something to the same list, for example to PATH. */
    private static boolean collide(EnvironmentVariable one, EnvironmentVariable other) {
        return one.name().equalsIgnoreCase(other.name()) && (one.feature().equals(other.feature())
                || one.mode() == EnvironmentMode.SET || other.mode() == EnvironmentMode.SET);
    }

    private void checkExtras() {
        for (int i = 0; i < config.extras().size(); i++) {
            ExtraItem extra = config.extras().get(i);
            if (!extra.directory() && extra.upload() == null) {
                add("extras[" + i + "].path", "the file has to be selected again");
            }
        }
        for (int i = 0; i < config.fonts().size(); i++) {
            if (config.fonts().get(i).upload() == null) {
                add("fonts[" + i + "]", "the file has to be selected again");
            }
        }
    }

    private void checkCleanup() {
        int length = 0;
        for (int i = 0; i < config.cleanup().size(); i++) {
            Cleanup cleanup = config.cleanup().get(i);
            String field = "cleanup[" + i + "].directory";
            String path = cleanup.path();
            if (cleanup.everything()) {
                continue;
            }
            if (path.startsWith("[")) {
                add(field, "must be [INSTALLDIR] or a folder in it, for example [INSTALLDIR]Lib");
            } else if (path.contains("%")) {
                add(field, "must not contain %");
            } else {
                addIfPresent(field, WindowsPath.problemWithPath(path));
            }
            // The command contains each folder and its parents, with the path of the installation directory.
            for (int depth = WindowsPath.segments(path).size(); depth > 0; depth--) {
                length += 150 + path.length();
            }
        }
        if (length > MAX_CLEANUP_COMMAND) {
            add("cleanup", "there are too many folders for one command, use a common parent folder or [INSTALLDIR]");
        }
    }

    private void checkExecutions() {
        if (config.executions().size() > MAX_EXECUTIONS) {
            add("executions", "there must not be more than " + MAX_EXECUTIONS);
        }
        for (int i = 0; i < config.executions().size(); i++) {
            Execution execution = config.executions().get(i);
            String field = "executions[" + i + "].";
            String program = execution.program();
            if (!program.isEmpty() && !program.toLowerCase(Locale.ROOT).endsWith(".exe")) {
                add(field + "program", "must be an .exe file, scripts have to be arguments of their interpreter");
            } else if (!program.isEmpty() && WindowsPath.problemWithPath(program).isPresent()) {
                addIfPresent(field + "program", WindowsPath.problemWithPath(program));
            } else {
                checkInstalledFile(field + "program", program);
                checkSameFeature(field, program, execution.feature());
            }
            if (!execution.arguments().isEmpty() && checkText(field + "arguments", execution.arguments(), 4096)) {
                addIfPresent(field + "arguments", FormattedText.problem(execution.arguments()));
            }
        }
    }

    private boolean checkText(String field, String text, int maxLength) {
        if (text.isBlank()) {
            add(field, "must not be empty");
        } else if (CONTROL.matcher(text).find()) {
            add(field, "contains control characters");
        } else if (text.length() > maxLength) {
            add(field, "must not be longer than " + maxLength + " characters");
        } else {
            return true;
        }
        return false;
    }

    private void addIfPresent(String field, Optional<String> message) {
        message.ifPresent(text -> add(field, text));
    }

    private void add(String field, String message) {
        Problem problem = new Problem(field, message);
        if (!problems.contains(problem)) {
            problems.add(problem);
        }
    }
}
