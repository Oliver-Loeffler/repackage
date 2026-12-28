package net.raumzeitfalle.repackage.web;

/** The names of the roles in application.properties. A user without any of them has no access. */
final class Roles {

    /** May also use the actions of the tab "Maintenance". All others need the role "users". */
    static final String ADMINISTRATOR = "admins";

    private Roles() {
    }
}
