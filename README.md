# Repackage

A web application that turns the contents of a ZIP file into a Windows Installer package (MSI). It runs on Linux: it
generates a `main.wxs` in the format of the WiX Toolset 3 and builds it with `wixl` from
[msitools](https://gitlab.gnome.org/GNOME/msitools).

## Requirements

- Java 25
- msitools: `dnf install msitools`, or `apt install wixl msitools`

## Run

```shell
mvn quarkus:dev                               # development, http://localhost:8080
mvn package                                   # build and test
java -jar target/quarkus-app/quarkus-run.jar  # run the result
```

The application has no login. For that reason it only listens on localhost unless `QUARKUS_HTTP_HOST` is set. The other
settings are described in `src/main/resources/application.properties`; each one can be set as an environment variable,
for example `REPACKAGE_WORK_DIR`.

## How it works

1. The browser reads the list of files from the ZIP itself, so executables and icons can be selected before anything is
   uploaded. *Submit* validates the settings first and then uploads all files in one request.
2. `Payload` merges the ZIP, the additional files and one `.url` file for each web link, by the rules of Windows.
3. `WixGenerator` fills the Qute template `templates/wix/main.xml`.
4. `PackagingService` runs `wixl` in the background, repairs and verifies the result. The tab *Build* shows the output.

*Save configuration* downloads the `main.wxs`. All settings are stored in a comment at its end, so *Open configuration*
can read it again. The selected files are not part of it and have to be selected again.

*Save bundle* downloads a ZIP with the `main.wxs`, all files that are selected at that time and a `README.txt` with the
commands that build the MSI from it (or run `sh build.sh`). It also works if no ZIP file is selected.

## Good to know

- The installer UUID is the upgrade code. Keep it for all versions of an application: a new version then replaces the
  installed one. Windows only compares the first three numbers of the version.
- Packages are 64-bit by default. Select *32-bit (x86)* for an application that also has to run on a 32-bit Windows.
- Per-user packages need no administrator.
- Files are limited to 2 GB (unpacked) and 65535 per installer, because `wixl` can only write a single cabinet.
- The MSI is not signed. Use for example `osslsigncode` to do that.
- `wixl` 0.106 inverts `Permanent` of environment variables, so they would stay after an uninstall. The application
  corrects that in the finished MSI. A bundle has the commands for that, too. If you only run `wixl` with a saved
  `main.wxs`, this correction is missing.
