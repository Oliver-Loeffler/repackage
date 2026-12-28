package net.raumzeitfalle.repackage.build;

/** A new job was rejected because of the maintenance mode. The message is for the user. */
public class MaintenanceModeException extends RuntimeException {

    public static final String MESSAGE = "the application is in maintenance mode and does not accept new jobs until it"
            + " has been restarted";

    MaintenanceModeException() {
        super(MESSAGE);
    }
}
