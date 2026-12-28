package net.raumzeitfalle.repackage.config;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Names for files that the user downloads. They are valid on Windows, Linux and macOS. */
public final class FileNames {

    private static final String CONFIGURATION_EXTENSION = ".repackage.json";
    private static final String DEFAULT = "installer";

    /**
     * Linux allows 255 bytes for the whole name. The rest is for the other parts, the extension, and for a number that
     * browsers add if the file already exists.
     */
    static final int NAME_BYTES = 150;
    private static final int PART_BYTES = 40;

    private FileNames() {
    }

    /** The name for a saved configuration, for example {@code My-App-1.2.3.repackage.json}. */
    public static String configuration(InstallerConfig config) {
        return base(config.name(), config.version()) + CONFIGURATION_EXTENSION;
    }

    /**
     * The name for the results of a build, without an extension: the one that the user entered, or a combination like
     * {@code My-App-1.2.3-x64}.
     */
    public static String installer(InstallerConfig config) {
        return config.fileName().isEmpty()
                ? base(config.name(), config.version(), config.arch().name().toLowerCase(Locale.ROOT))
                : Normalizer.normalize(config.fileName(), Normalizer.Form.NFC);
    }

    /** Describes what is wrong with a name that the user entered. Such a name is not changed, so it has to be valid. */
    static Optional<String> problem(String name) {
        if (name.contains("..")) {
            return Optional.of("must not contain \"..\"");
        }
        if (name.startsWith("-")) {
            return Optional.of("must not start with a dash, because wixl would take it for an option");
        }
        if (name.getBytes(StandardCharsets.UTF_8).length > NAME_BYTES) {
            return Optional.of("must not be longer than " + NAME_BYTES + " bytes, letters like ü need several of them");
        }
        return WindowsPath.problemWithName(name);
    }

    /**
     * Joins the texts with dashes. The result only has letters, digits, dashes, underscores and single dots. An
     * extension can be appended.
     */
    public static String base(String name, String... parts) {
        String first = clean(name, NAME_BYTES);
        String result = Stream.concat(
                Stream.of(first.isEmpty() ? DEFAULT : first),
                List.of(parts).stream().map(part -> clean(part, PART_BYTES)).filter(part -> !part.isEmpty()))
                .collect(Collectors.joining("-"));
        // Windows reserves names like "aux" with any extension.
        return WindowsPath.isReserved(result) ? "_" + result : result;
    }

    private static String clean(String text, int maxBytes) {
        String safe = Normalizer.normalize(text, Normalizer.Form.NFC)
                .replaceAll("[^\\p{L}\\p{M}\\p{Nd}._]+", "-")
                .replaceAll("\\.{2,}", ".")
                .replaceAll("[.-]*-[.-]*", "-");
        return trim(shorten(trim(safe), maxBytes));
    }

    /** A dot at the beginning hides a file, a dash looks like an option, and Windows drops a dot at the end. */
    private static String trim(String text) {
        return text.replaceAll("^[.-]+|[.-]+$", "");
    }

    private static String shorten(String text, int maxBytes) {
        int end = 0;
        int bytes = 0;
        while (end < text.length()) {
            String character = Character.toString(text.codePointAt(end));
            bytes += character.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > maxBytes) {
                break;
            }
            end += character.length();
        }
        return text.substring(0, end);
    }
}
