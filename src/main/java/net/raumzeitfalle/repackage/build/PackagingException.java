package net.raumzeitfalle.repackage.build;

/** A failure with a message that explains the problem to the user. */
public class PackagingException extends Exception {

    public PackagingException(String message) {
        super(message);
    }

    public PackagingException(String message, Throwable cause) {
        super(message, cause);
    }
}
