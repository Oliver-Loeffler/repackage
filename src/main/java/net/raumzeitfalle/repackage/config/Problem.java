package net.raumzeitfalle.repackage.config;

/** @param field path of the field in {@link InstallerConfig}, for example {@code shortcuts[0].target} */
public record Problem(String field, String message) {
}
