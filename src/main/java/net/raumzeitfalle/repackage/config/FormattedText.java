package net.raumzeitfalle.repackage.config;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text that Windows Installer resolves during setup, for example {@code [INSTALLDIR]bin}. Brackets that are not a known
 * reference would silently vanish, so unknown references are reported and other brackets are escaped.
 */
public final class FormattedText {

    /** The properties that are offered in the front end. The folders end with a backslash. */
    public static final List<String> REFERENCES = List.of("INSTALLDIR", "ProductName", "ProductVersion", "Manufacturer",
            "ProgramFilesFolder", "ProgramFiles64Folder", "CommonAppDataFolder", "LocalAppDataFolder", "AppDataFolder",
            "PersonalFolder", "TempFolder", "WindowsFolder", "SystemFolder");

    private static final Set<String> KNOWN = Set.copyOf(REFERENCES);
    private static final Pattern REFERENCE = Pattern.compile("\\[(%?[A-Za-z_][A-Za-z0-9_.]*)]");

    private FormattedText() {
    }

    public static Optional<String> problem(String text) {
        return REFERENCE.matcher(text).results()
                .map(match -> match.group(1))
                .filter(name -> !isKnown(name))
                .map(name -> "[" + name + "] is not a known reference, use for example [INSTALLDIR] or [%USERNAME]")
                .findFirst();
    }

    public static String escape(String text) {
        StringBuilder result = new StringBuilder();
        Matcher matcher = REFERENCE.matcher(text);
        int position = 0;
        while (matcher.find()) {
            result.append(literal(text.substring(position, matcher.start()))).append(matcher.group());
            position = matcher.end();
        }
        return result.append(literal(text.substring(position))).toString();
    }

    private static boolean isKnown(String name) {
        return name.startsWith("%") || KNOWN.contains(name);
    }

    /** Escapes all brackets, so the text cannot have references. */
    public static String literal(String text) {
        return text.replaceAll("[\\[\\]{}]", "[\\\\$0]");
    }
}
