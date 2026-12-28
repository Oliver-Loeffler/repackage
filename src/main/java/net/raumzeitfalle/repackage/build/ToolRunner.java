package net.raumzeitfalle.repackage.build;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** Runs a command line tool. */
final class ToolRunner {

    private static final Duration KILL_TIMEOUT = Duration.ofSeconds(10);

    private ToolRunner() {
    }

    /**
     * Passes each line of the output to the consumers, which are called from different threads.
     *
     * @return the exit code
     */
    static int run(List<String> command, Path directory, Duration timeout, Consumer<String> stdout,
            Consumer<String> stderr) throws PackagingException, InterruptedException {
        return run(command, directory, Map.of(), timeout, stdout, stderr);
    }

    /** @param environment additional variables */
    static int run(List<String> command, Path directory, Map<String, String> environment, Duration timeout,
            Consumer<String> stdout, Consumer<String> stderr) throws PackagingException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile());
        // English messages, and file names in UTF-8.
        builder.environment().put("LC_ALL", "C.UTF-8");
        // Temporary files of a tool that is killed are deleted together with those of the job.
        builder.environment().put("TMPDIR", directory.toString());
        builder.environment().putAll(environment);
        Process process;
        try {
            process = builder.start();
            process.getOutputStream().close();
        } catch (IOException e) {
            throw new PackagingException("Cannot run \"" + command.getFirst()
                    + "\". It is part of msitools, which has to be installed (for example: dnf install msitools, or apt"
                    + " install wixl msitools). " + e.getMessage(), e);
        }
        Thread out = forward(process.getInputStream(), stdout);
        Thread err = forward(process.getErrorStream(), stderr);
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new PackagingException(
                        command.getFirst() + " did not finish within " + timeout.toMinutes() + " minutes");
            }
            out.join();
            err.join();
            return process.exitValue();
        } finally {
            if (process.isAlive()) {
                kill(process);
            }
        }
    }

    /** Waits until the tool has really ended, because it could still write files while those of the job are deleted. */
    private static void kill(Process process) {
        List<ProcessHandle> processes = Stream.concat(process.descendants(), Stream.of(process.toHandle())).toList();
        processes.forEach(ProcessHandle::destroyForcibly);
        CompletableFuture.allOf(processes.stream().map(ProcessHandle::onExit).toArray(CompletableFuture[]::new))
                .completeOnTimeout(null, KILL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).join();
    }

    private static Thread forward(InputStream stream, Consumer<String> consumer) {
        return Thread.ofVirtual().start(() -> {
            try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                reader.lines().forEach(consumer);
            } catch (IOException | java.io.UncheckedIOException e) {
                consumer.accept("(output ended unexpectedly: " + e.getMessage() + ")");
            }
        });
    }
}
