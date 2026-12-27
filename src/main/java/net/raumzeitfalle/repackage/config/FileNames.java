package net.raumzeitfalle.repackage.config;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Names for files that the user downloads. They are valid on Windows, Linux and macOS, whatever the user entered. */
public final class FileNames {

    private static final String CONFIGURATION_EXTENSION = ".repackage.json";
    private static final String DEFAULT = "installer";

    /**
     * Linux allows 255 bytes for the whole name. The rest is for the other parts, the extension, and for a number that
     * browsers add if the file already exists.
     */
    private static final int NAME_BYTES = 150;
    private static final int PART_BYTES = 40;

    private FileNames() {
    }

    /** The name for a saved configuration, for example {@code My-App-1.2.3.repackage.json}. */
    public static String configuration(InstallerConfig config) {
        return base(config.name(), config.version()) + CONFIGURATION_EXTENSION;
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
