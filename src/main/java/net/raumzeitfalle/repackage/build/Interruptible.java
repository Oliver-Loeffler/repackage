package net.raumzeitfalle.repackage.build;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** For long operations of a job. Those of the JDK do not notice that the user has cancelled it until a file ends. */
final class Interruptible {

    private static final int BUFFER_SIZE = 65536;

    private Interruptible() {
    }

    static void check() throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException, InterruptedException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int count;
        while ((count = in.read(buffer)) > 0) {
            check();
            out.write(buffer, 0, count);
        }
    }
}
