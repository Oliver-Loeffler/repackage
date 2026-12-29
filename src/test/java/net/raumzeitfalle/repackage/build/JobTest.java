package net.raumzeitfalle.repackage.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;

import net.raumzeitfalle.repackage.TestConfigs;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The requests of several users can arrive in any order. */
class JobTest {

    @TempDir
    Path directory;

    private Job job;

    @BeforeEach
    void createJob() throws IOException {
        job = new Job(Job.Goal.INSTALLER, TestConfigs.withZip(false), "eva", directory);
    }

    @Test
    void discardedJobCannotBeRestarted() throws IOException {
        job.status(Job.Status.CANCELLED);

        assertTrue(job.discard());
        assertFalse(job.reset());
    }

    @Test
    void restartedJobKeepsItsFiles() throws IOException {
        job.status(Job.Status.CANCELLED);

        assertTrue(job.reset());
        assertFalse(job.discard());
        assertEquals(Job.Status.QUEUED, job.status());
    }

    @Test
    void cannotBeCancelledAfterTheWorkIsDone() {
        assertTrue(job.begin());
        assertFalse(job.end());

        assertFalse(job.cancel());
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void doesNotBeginAfterItWasCancelled() {
        assertTrue(job.cancel());

        assertFalse(job.cancel());
        assertFalse(job.begin());
        assertFalse(job.discard());
    }
}
