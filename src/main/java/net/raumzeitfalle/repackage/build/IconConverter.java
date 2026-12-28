package net.raumzeitfalle.repackage.build;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;

import net.raumzeitfalle.repackage.build.JobLog.Stream;
import net.raumzeitfalle.repackage.config.IconChoice;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.InstallerConfig.IconField;
import net.raumzeitfalle.repackage.config.Problem;

/** Creates Windows icons from the images that the user selected for the application and its start menu entries. */
@ApplicationScoped
class IconConverter {

    private static final String SVG_TOOL = "rsvg-convert";
    private static final String SVG_TOOL_MISSING = "SVG images need rsvg-convert, which is not installed. It is part of"
            + " the package librsvg2-tools (librsvg2-bin on Debian and Ubuntu). Install it, or use a PNG file";
    /** Larger than the icons, these are scaled down in the same way as other images. */
    private static final int SVG_SIZE = 512;

    private final PackagingConfig settings;

    IconConverter(PackagingConfig settings) {
        this.settings = settings;
    }

    private Optional<String> svgTool() {
        return settings.rsvgConvert().or(() -> MsiTools.locate(SVG_TOOL).map(path -> SVG_TOOL));
    }

    /** Lets the user know before the upload if an icon cannot be converted. */
    List<Problem> problems(InstallerConfig config) {
        List<Problem> problems = new ArrayList<>();
        for (IconField icon : config.iconFields()) {
            IconChoice choice = icon.choice();
            String name = choice.iconUpload() == null ? choice.iconPath() : choice.iconUpload().fileName();
            if (name != null && name.toLowerCase(Locale.ROOT).endsWith(".svg") && svgTool().isEmpty()) {
                problems.add(new Problem(icon.field(), SVG_TOOL_MISSING));
            }
        }
        return problems;
    }

    /**
     * The content decides about the format, not the name. Icons in the ICO format are used as they are.
     *
     * @param temporary a directory for this conversion
     */
    void convert(Path source, String name, Path target, Path temporary, JobLog log)
            throws IOException, PackagingException, InterruptedException {
        byte[] start;
        try (var stream = Files.newInputStream(source)) {
            start = stream.readNBytes(256);
        }
        Files.createDirectories(target.getParent());
        if (isIcon(start)) {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            return;
        }
        BufferedImage image = Assets.readImage(isMarkup(start) ? renderSvg(source, name, temporary, log) : source, name,
                "SVG, PNG, JPEG or ICO");
        log.info("Converting " + name + " to an icon with "
                + IcoWriter.sizes(image).stream().map(String::valueOf).collect(Collectors.joining(", ")) + " pixels");
        Files.write(target, IcoWriter.write(image));
    }

    private static boolean isIcon(byte[] start) {
        return start.length >= 4 && start[0] == 0 && start[1] == 0 && start[2] == 1 && start[3] == 0;
    }

    /** SVG files start with a tag, a comment or a declaration, in UTF-8 or UTF-16, or they are compressed (.svgz). */
    private static boolean isMarkup(byte[] start) {
        if (start.length >= 2 && (start[0] == 0x1F && start[1] == (byte) 0x8B)) {
            return true;
        }
        for (byte b : start) {
            if (b == '<') {
                return true;
            }
            boolean mark = b == (byte) 0xEF || b == (byte) 0xBB || b == (byte) 0xBF || b == (byte) 0xFE || b == (byte) 0xFF;
            if (!mark && b != 0 && !Character.isWhitespace(b)) {
                return false;
            }
        }
        return false;
    }

    /** The file is alone in the directory, because an SVG image may refer to other files next to it. */
    private Path renderSvg(Path source, String name, Path temporary, JobLog log)
            throws IOException, PackagingException, InterruptedException {
        String tool = svgTool().orElseThrow(() -> new PackagingException(SVG_TOOL_MISSING));
        Files.createDirectories(temporary);
        Files.copy(source, temporary.resolve("icon.svg"));
        String size = Integer.toString(SVG_SIZE);
        int exitCode = ToolRunner.run(List.of(tool, "--width", size, "--height", size, "--keep-aspect-ratio", "--format",
                "png", "--output", "icon.png", "icon.svg"), temporary, settings.toolTimeout(), line -> {
                }, line -> log.add(Stream.STDERR, line));
        if (exitCode != 0) {
            throw new PackagingException("\"" + name + "\" cannot be read as an SVG image");
        }
        return temporary.resolve("icon.png");
    }
}
