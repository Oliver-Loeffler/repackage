package net.raumzeitfalle.repackage.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Rules for relative paths and names that must be valid on Windows. */
public final class WindowsPath {

    private static final Pattern INVALID_CHARACTERS = Pattern.compile("[<>:\"|?*/\\\\\\p{Cc}\\x{FFFE}\\x{FFFF}]");
    private static final Pattern RESERVED = Pattern
            .compile("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?");

    private WindowsPath() {
    }

    /** Splits at slashes and backslashes; empty and "." segments are dropped. */
    public static List<String> segments(String path) {
        List<String> result = new ArrayList<>();
        for (String segment : path.split("[/\\\\]+")) {
            if (!segment.isEmpty() && !segment.equals(".")) {
                result.add(segment);
            }
        }
        return result;
    }

    /** The path with forward slashes and without redundant segments. */
    public static String normalize(String path) {
        return String.join("/", segments(path));
    }

    /** Whether Windows uses the name for a device. */
    static boolean isReserved(String name) {
        return RESERVED.matcher(name).matches();
    }

    /** Describes what is wrong with the name of a file or directory. */
    public static Optional<String> problemWithName(String name) {
        if (name.isEmpty()) {
            return Optional.of("must not be empty");
        }
        if (name.equals("..")) {
            return Optional.of("must not contain \"..\"");
        }
        if (INVALID_CHARACTERS.matcher(name).find()) {
            return Optional.of("\"" + name + "\" contains characters that Windows does not allow in names");
        }
        if (name.endsWith(".") || name.endsWith(" ")) {
            return Optional.of("\"" + name + "\" must not end with a dot or a space");
        }
        if (isReserved(name)) {
            return Optional.of("\"" + name + "\" is a reserved name on Windows");
        }
        if (name.length() > 255) {
            return Optional.of("\"" + name.substring(0, 40) + "…\" is longer than 255 characters");
        }
        return Optional.empty();
    }

    /** Describes what is wrong with a relative path. */
    public static Optional<String> problemWithPath(String path) {
        if (path.startsWith("/") || path.startsWith("\\")) {
            return Optional.of("\"" + path + "\" must be a relative path");
        }
        List<String> segments = segments(path);
        if (segments.isEmpty()) {
            return Optional.of("must not be empty");
        }
        return segments.stream().map(WindowsPath::problemWithName).flatMap(Optional::stream).findFirst();
    }
}
