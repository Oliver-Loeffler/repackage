package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** The output of a job, kept in memory for the front end and written to a file for the download. */
public final class JobLog implements AutoCloseable {

    /** A runaway tool must not fill the memory; the file has everything. */
    private static final int MAX_LINES_IN_MEMORY = 20_000;

    public enum Stream {
        INFO, STDOUT, STDERR
    }

    public record Line(Stream stream, String text) {
    }

    private final List<Line> lines = new ArrayList<>();
    private final Writer writer;
    private boolean closed;

    JobLog(Path file) throws IOException {
        writer = Files.newBufferedWriter(file);
    }

    public void info(String text) {
        add(Stream.INFO, text);
    }

    /** Does nothing after the end of the job, when the last output of a tool that was stopped may still arrive. */
    public synchronized void add(Stream stream, String text) {
        if (closed) {
            return;
        }
        if (lines.size() < MAX_LINES_IN_MEMORY) {
            lines.add(new Line(stream, text));
        } else if (lines.size() == MAX_LINES_IN_MEMORY) {
            lines.add(new Line(Stream.INFO, "More output is only written to the log file."));
        }
        try {
            writer.write(LocalTime.now().truncatedTo(ChronoUnit.MILLIS) + " [" + stream + "] " + text + "\n");
            writer.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized List<Line> linesFrom(int index) {
        return index >= lines.size() ? List.of() : List.copyOf(lines.subList(Math.max(index, 0), lines.size()));
    }

    @Override
    public synchronized void close() throws IOException {
        closed = true;
        writer.close();
    }
}
