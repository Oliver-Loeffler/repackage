# Repackage

A web application that turns the contents of a ZIP file into a Windows Installer package (MSI). It runs on Linux: it
generates a `main.wxs` in the format of the WiX Toolset 3 and builds it with `wixl` from
[msitools](https://gitlab.gnome.org/GNOME/msitools).

## Requirements

- Java 25
- msitools: `dnf install msitools`, or `apt install wixl msitools`
- `strip` from binutils, only to [remove debug symbols](#debug-symbols) from MinGW programs
- `rsvg-convert`, only for [icons](#icons) from SVG images: `dnf install librsvg2-tools`, or `apt install librsvg2-bin`

The [Containerfile](#container) has all of them.

### Newer version of wixl

Three things need a newer `wixl` than most distributions have: the dialog in which the user chooses the installation
folder, the one for the [features](#features), and several or separate cabinets for [large packages](#large-packages). The
msitools project does not publish binaries for Linux, so this script builds its current sources, with one
[patch](MSITOOLS.md):

```shell
scripts/build-msitools.sh
```

It installs to `~/.local/share/repackage/msitools` and does not change the installed package. If the packages for the
build are missing, it uses a container (podman or docker, on Fedora, Debian and Ubuntu). Repackage prefers this version
as soon as it exists, no restart is necessary. Delete the directory to go back, and run the script again if `wixl` does
not start any more after an upgrade of the distribution. The script builds a tested revision, `--ref master` builds the
latest one. To use another directory, set `REPACKAGE_MSITOOLS_HOME` for the script and for Repackage.

## Run

```shell
mvn quarkus:dev                               # development, http://localhost:8080
mvn package                                   # build and test
java -jar target/quarkus-app/quarkus-run.jar  # run the result
```

Everything needs a [login](#users). The application only listens on localhost unless `QUARKUS_HTTP_HOST` is set, because it
sends passwords without encryption. The other settings are described in `src/main/resources/application.properties`; each one can be set as an environment variable,
for example `REPACKAGE_WORK_DIR`.

## Container

The [Containerfile](Containerfile) creates an image with Rocky Linux 10 and everything that is needed, including the
[newer `wixl`](#newer-version-of-wixl) and `rsvg-convert` for [icons](#icons). Run this in the directory of the project:

```shell
mvn package
podman build -t repackage .
podman run -p 127.0.0.1:8080:8080 -v repackage:/var/tmp/repackage repackage
```

With Docker, the second command is `docker build -t repackage -f Containerfile .`, and the third one is the same.

The volume is for the uploads and results, which can need a lot of space. Change the [password](#users) before others can
reach the application, and use a proxy with HTTPS.

Older versions of Rocky Linux have these limits:

- **Rocky Linux 9** has all packages, `msitools` 0.102 is in EPEL. This `wixl` stops with an error if there are
  environment variables ("unhandled child Component node Environment"), and the newer one cannot be built there.
- **Rocky Linux 8** does not have a package for Java 25 either, and its `rsvg-convert` is [too old](#icons) for some images.

## Users

The default user is `admin` with the password `welcome`. Change it before others can reach the application.

Users, passwords and roles are in `src/main/resources/application.properties`:

```properties
quarkus.security.users.embedded.users.eva=0d5c…
quarkus.security.users.embedded.roles.eva=users
```

The file contains a hash instead of the password. This asks for a password and prints the line for the user `eva`:

```shell
u=eva; read -rsp 'Password: ' p; echo "quarkus.security.users.embedded.users.$u=$(printf '%s' "$u:Repackage:$p" | sha512sum | cut -d' ' -f1)"
```

The file becomes a part of the application, so run `mvn package` afterwards. To change users without that, put these lines
into a file `config/application.properties` in the directory where Repackage is started, and restart it. These users are
added to the others, and replace those with the same name. Use long passwords: the hash is fast to calculate, and the
number of attempts to log in is not limited.

Everyone needs one of these roles, otherwise the server rejects all requests after the login with the status 403:

| Role     | Permissions                                                                                         |
|----------|-----------------------------------------------------------------------------------------------------|
| `users`  | Everything except for the actions on the tab *Maintenance* that affect other users                  |
| `admins` | Everything, also *Delete temporary files*, *Stop all jobs* and *Start maintenance mode*              |

A session ends after eight hours without a request (`quarkus.http.auth.form.timeout`), when the browser is closed, and when
Repackage is restarted. If other computers need access, run it behind a proxy with HTTPS.

## How it works

1. The browser reads the list of files from the ZIP itself, so executables and icons can be selected before anything is
   uploaded. *Submit* validates the settings first and then uploads all files in one request.
2. `Payload` merges the ZIP, the additional files and one `.url` file for each web link, by the rules of Windows.
   [Fonts](#fonts) are separate, because they are not installed to the installation folder.
3. `WixGenerator` fills the Qute template `templates/wix/main.xml`.
4. `PackagingService` runs `wixl` in the background, repairs and verifies the result. The tab *Build* shows the output.

The MSI is called `<name>-<version>-<architecture>.msi`, for example `My-App-1.2.3-x64.msi`. If *File name* is set, that
name is used exactly as it was entered, also for the bundle, the log, and the ZIP file with separate cabinets.

The SHA256 of the MSI is shown in the output of the build. The button *SHA256* downloads it as `<name of the MSI>.sha256.txt`,
which `sha256sum -c` can check. In Windows, compare it with the output of `Get-FileHash`. If the cabinets are separate
files, the ZIP file also contains it. It only covers the MSI, not the cabinets.

*Save configuration* downloads all settings as `<name>-<version>.repackage.json`, and *Open configuration* reads such a
file. Characters that are not safe in file names are replaced, for example `My App` 1.2.3 is saved as
`My-App-1.2.3.repackage.json`.

Uploaded icons, the banner image and the background image are part of the file, as Base64 in the field `content`. All other
files are not, for example the ZIP file, additional files, fonts and the license file. They have to be selected again. The
same applies to the images in configurations from older versions of Repackage.

*New* in the panel *Application* starts from scratch: it removes all selected files, sets all settings to their defaults and
creates a new installer UUID. Jobs that were already submitted continue, and their results stay on the tab *Build*.

*Save bundle* runs in the background, too. The result is a ZIP with the `main.wxs`, the configuration, all files
that are selected at that time and a `README.txt` with the commands that build the MSI from it (or run `sh build.sh`).
The browser downloads it as soon as it is complete. It also works if no ZIP file is selected. The bundle contains no MSI and
therefore no SHA256: `build.sh` writes the file next to the MSI that it builds. `wixl` stores a new ID and the time in each
MSI, so the one from the bundle never has the same SHA256 as the one from the tab *Build*.

The tab *Build* has a list of all installers and bundles that you have built, to switch between them. The server stores it for
each user, so it is the same on every computer and after a restart. The results can only be downloaded as long as the
server [keeps them](#disk-space), after that the list still has the logs. Other users do not see your jobs in their list, but
everyone who is logged in can open one with its address (`#job=…`), for example to help with a problem.

Older versions of Repackage did not store who had started a job. Only administrators see these jobs in their list.

*Empty build history* on the tab *Maintenance* deletes all of your own jobs that have ended, with their logs, results and
uploaded files. This cannot be undone. Jobs that are waiting or running stay, and the jobs of other users are not affected. If
an administrator does that, the jobs from older versions are deleted as well.

*Cancel job* stops a job that is waiting or running, for an MSI as well as for a bundle. Everything that it has created is
deleted, but the uploaded files stay on the server. *Restart job* starts it again with the same settings and files, without
another upload.

## Features

Features are parts of the package that the user can select or leave out, for example the documentation. The tab *Features*
defines them with a name, a description, and whether they are selected by default. As soon as there is one, a combobox
assigns it to start menu entries, additional files, fonts, environment variables and
[executions](#executions-after-the-installation). Everything else is *Always installed*.

The files of the ZIP are assigned by their folders, in the table below the features. An entry also covers the subfolders. If
there are several, the one for the nearest folder counts, so `docs/license` can always be installed although `docs` belongs to
a feature.

- With the setup wizard, the user selects the features on a page of their own, and can change the selection later with
  *Modify* or *Change* in the list of installed apps. This page needs a [newer version of wixl](#newer-version-of-wixl).
- Without the wizard, the default selection is installed. The IDs of the features select others: `ADDLOCAL` installs and
  `REMOVE` removes them, for an installed application as well. `Main` is everything that is always installed.

  ```bat
  msiexec /i setup.msi ADDLOCAL=Main,Docs,Tools /qn
  msiexec /i setup.msi ADDLOCAL=ALL /qn
  msiexec /i setup.msi REMOVE=Docs /qn
  ```

- **Keep the MSI available** if users may add features later. Windows only keeps a copy that it does not install files from,
  and asks for the original one, together with separate cabinets if there are any.
- The ID is created from the first name of a feature. Upgrades use it to keep the selection of the user, so do not change it
  after the first release. The name can change at any time. A feature that is new in an upgrade starts with its default.
- Start menu entries and executions need their program. If this belongs to a feature, they must belong to the same one.
- Several features can append or prepend something to the same environment variable, for example to `PATH`.
- A [cleanup](#cleanup-after-an-uninstall) only runs when the whole application is uninstalled, not if a feature is removed.
- Features cannot contain other features.

The registry has a value `regFeature.<ID>` for each installed feature, next to those that the installer needs itself. Scripts
can use it to find out what is installed.

## Fonts

*Add font* in the panel *Additional files* adds TrueType fonts (`.ttf`) that are installed in Windows, so that all
programs can use them. Select single files, a folder with its subfolders, or a ZIP file. The browser unpacks the fonts from
the ZIP itself. An installer can also consist of fonts only.

| Install for  | Folder                                      | Registration                                                    |
|--------------|---------------------------------------------|-----------------------------------------------------------------|
| All users    | `C:\Windows\Fonts`                          | Windows Installer registers them with the table `Font`          |
| Current user | `%LOCALAPPDATA%\Microsoft\Windows\Fonts`    | The MSI writes the names to the registry of the user            |

- Fonts for the current user need Windows 10 version 1809 or later. Some programs only find them after the next sign-in,
  because only the registration for all users can load them at once.
- All fonts are installed to the same folder. If several files in a selection have the same name, only the first one is
  added, and the page says so. A font that is already installed under the same file name is replaced.
- An uninstall removes the fonts. For all users, Windows counts how many packages have installed a font and keeps it as
  long as another one needs it. For the current user it does not count.
- Fonts that are in use can make a restart necessary for an upgrade or uninstall.
- The build fails if a file is not a TrueType font, for example a web font with the wrong extension.
- Repackage does not check the license of a font. Many do not allow you to pass them on.

`wixl` cannot write the table `Font`, so the build imports it from `Font.idt` with `msibuild`.

## Executions after the installation

Some applications need another step after their files are installed. The tab *Executions* defines which programs of the package
have to run then, and with which arguments. For example, `python.exe` with
`-m pip install --force-reinstall --no-index --find-links Lib\ensurepip\_bundled pip`.

- The programs run one after the other, at the end of the installation. They also run for upgrades, but not for uninstalls.
- An execution that belongs to a [feature](#features) runs when this feature is installed, also if the user adds it later.
- *Also for repairs* runs a program again when Windows repairs the installation. Only select that if the program may run
  again and does not overwrite data of the user then.
- Only `.exe` files of the package are possible. Scripts have to be arguments of their interpreter.
- The working directory is the installation folder. `[INSTALLDIR]` and the other references for environment variables can be
  used in the arguments, other names in square brackets are rejected. The folder ends with a backslash, which must not be
  followed by a quotation mark: `"[INSTALLDIR]."` works.
- If a program ends with an exit code other than 0, Windows undoes the installation, or continues if that is selected.
  Files that the programs have created until then stay.
- The programs run before Windows registers the application. In per-user packages, Windows cannot undo the registration if a
  later step fails ([WiX issue 8574](https://github.com/wixtoolset/issues/issues/8574)): the application would stay in the
  list of installed apps without its files.
- Per-user packages run the programs with the permissions of the user. Per-machine packages run them as the user SYSTEM, so
  they must not ask for anything.
- Console programs open a window as long as they run.
- The environment variables of the package are not visible for the programs yet.
- An uninstall does not remove files that the programs have created, and also keeps the folders with such files, unless a
  [cleanup](#cleanup-after-an-uninstall) is defined.

## Cleanup after an uninstall

Windows only removes the files of the package. Files that were added later stay, for example packages that `pip` has
installed, and so do their folders. The tab *Executions* defines which folders an uninstall deletes with everything in them,
for example `[INSTALLDIR]Lib` and `[INSTALLDIR]Scripts`.

- The folders are deleted after the uninstall was successful, because that cannot be undone. If it fails or is canceled, all
  files stay.
- The installation folder and the folders above it, such as the one of the manufacturer, are deleted if they are empty then.
- `[INSTALLDIR]` alone deletes the whole installation folder. This only happens if its name is still that of the subfolder in
  the tab *Setup*. So if somebody has installed the application into `D:\`, the other files there stay.
- Single folders are always deleted. If somebody selects a folder that already has a folder `Lib`, for example, an uninstall
  also deletes the other files in it.
- Upgrades do not delete anything, so added files are still there in the new version. Repairs do not delete anything either.
- Only folders below the installation folder are possible.
- Files that are in use stay, with their folders. A console window is visible while the folders are deleted.

## Icons

The application and each entry in the start menu can have an icon, which is uploaded or a file of the package. Windows
shows the icon of the application in the list of installed apps. If none is selected, it is the first one of the start menu.
The MSI file itself always has the icon of Windows Installer, that cannot be changed.

SVG, PNG and JPEG images are converted to a Windows icon with 128, 96, 64, 48, 32, 24 and 16 pixels, without the sizes that are larger than the image. Transparency
is kept, and images that are not square are centered. ICO files are used as they are.

ImageMagick is not needed. PNG and JPEG images are converted in Java. SVG images are drawn by `rsvg-convert` from librsvg:
ImageMagick 7.1.2 painted semi-transparent colors like `rgba(…)` black in a test and left out shadows. Without
`rsvg-convert`, everything else still works. An SVG image cannot load other files, only images that are embedded in it.
Texts in it look different if their font is not installed on the server, so better convert them to paths.

The package `librsvg2-tools` is in the AppStream repository of Rocky Linux. 344 icons of applications gave these results,
compared with version 2.63:

| Rocky Linux | Version | Differences |
|---|---|---|
| 10 | 2.57.1 | only the fonts of texts |
| 9 | 2.50.7 | only the fonts of texts |
| 8 | 2.42.7 | several icons are wrong: no CSS variables, and no `href` without `xlink:` |

## Large packages

A cabinet, which contains the compressed files of an installer, can only hold 65535 files and 2 GB, and an MSI cannot be
larger than 2 GB. Packages with more than 10,000 files or 1 GB (unpacked) are therefore built differently:

- **Several cabinets**, each with at most 30,000 files and 1 GB (unpacked). They are part of the MSI as long as this has
  less than about 1 GB. Otherwise they are separate files, and the result is a ZIP file with the MSI and its `cab*.cab`.
  The MSI only works together with them in the same directory. Windows needs them again for repairs.
- **One component for each folder** instead of each file, in features with at most 1,000 components. Windows allows 1,600.
  The user does not see these parts.

*Cabinets* in the setup changes the first one, also for small packages. A single file cannot be larger than 2 GB.

As an example, Rtools45 has 52,458 files with 3.3 GB. Only 182 MB of this are copies, and the MSI has 990 MB. The original
EXE has 480 MB because of its much better compression (LZMA), which Windows Installer does not support.

Everything is on the disk several times during the build: plan for the size of the ZIP plus twice the size of the unpacked
files. `wixl` keeps the cabinets in memory, that is about the size of the finished installer. An upload can have 20 GB
(`quarkus.http.limits.max-body-size`), and `wixl` one hour (`repackage.tool-timeout`).

## Identical files

Files with the same content are stored once, in packages of any size. Windows creates the copies during the installation
(table `DuplicateFile`). The installed size is the same. A reinstallation restores missing copies, but may not correct
changed ones; upgrades and uninstalls remove all of them. A package with such files has one component for each folder
instead of each file.

Copies are only possible within the same [feature](#features), because Windows cannot create them if the original is not
installed. Identical files in several features are stored once for each of them.

*Identical files* in the setup can limit this to large packages (more than 10,000 files or 1 GB), or turn it off.

## Debug symbols

Two options in the setup make a package smaller. Both are off by default, and also apply to additional files and
bundles.

**Leave out MSVC debug symbols** removes `.pdb` files. It checks their contents, because other programs use the same
extension, for example for protein structures. Portable PDB files of .NET are not from MSVC and stay. Folders stay as
well, even if they are empty afterwards.

**Remove them from MinGW programs** runs `strip --strip-debug` for `.exe` and `.dll` files with debug information that
GCC or Clang (GNU ld or LLD) created. Other files are not touched, in particular not those of MSVC and Go. As `strip`
destroys signatures and appended data without a warning, these files are left alone:

- files with a signature
- files in the folder of a security catalog (`.cat`) and below, because it can contain their signatures. That is common
  in driver packages.
- files with data after the program, like installers and self-extracting archives
- files that are stored once for several paths, if one of these must not be changed

Afterwards everything that Windows loads has to be the same as before, otherwise the original is kept. `strip` also
changes the memory protection of some sections, which is reverted. The output of the build lists the files with debug
information that were not changed, and the reason.

Signed programs keep their debug information. To remove it and sign the programs, save a bundle of the unsigned ones,
sign them in its `payload` folder, and build the MSI there. A security catalog in another folder than its programs is
not noticed. Lists of checksums in a package, like the ones of pacman in MSYS2, do not match the changed files any
more.

To use another tool, set `repackage.strip`. ARM64 programs need one that supports them, for example `llvm-strip`.

## Disk space

Uploads and jobs are stored in `repackage.work-dir`, by default `/var/tmp/repackage`.

- When a job succeeds or fails, its uploads and unpacked files are deleted. The result stays for `repackage.retention`
  (24 hours), but not longer than the application runs.
- When a job is cancelled, its uploads stay for the same time, so that it can be restarted. Everything else except for the
  log is deleted.
- The logs of ended jobs are kept in the folder `history`, also after their files were deleted and after a restart. The list
  on the tab *Build* consists of them. If a user has more than `repackage.max-job-logs` (500), the oldest ones of this user are
  deleted. *Empty build history* on the tab *Maintenance* deletes all of them.
- The start deletes all other files that are left from a previous run, for example after a crash or power failure. It does
  not do that while another instance uses the same directory; each one holds a lock on the file `lock` there.
- The tab *Maintenance* shows the free and used space. *Delete temporary files* deletes the files of all jobs that have
  ended, including results that were not downloaded yet and the uploads of cancelled jobs, but not their logs. *Stop all
  jobs* cancels those that are waiting or running. Both affect the jobs of all users, so only [administrators](#users) can
  do that.
- New jobs are rejected if they would leave less than `repackage.min-free-space` (2 GB) on the disk.

## Maintenance mode

The maintenance mode prepares a restart of the application, for example for an update. Only administrators can start it, on
the tab *Maintenance*. From then on, new installers and bundles are rejected for all users, also those whose files are
still being uploaded, and cancelled jobs cannot be restarted. Jobs that are waiting or running continue, unless *Stop all jobs* cancels
them. Results can still be downloaded, and configurations can be saved.

Only a restart of the application ends this mode. It deletes all jobs and their results, but not their logs.

## Good to know

- The installer UUID is the upgrade code. Keep it for all versions of an application: a new version then replaces the
  installed one. Windows only compares the first three numbers of the version.
- Packages are 64-bit by default. Select *32-bit (x86)* for an application that also has to run on a 32-bit Windows.
- Per-user packages need no administrator.
- If the user may choose the installation folder, the installer remembers it in the registry for upgrades and uninstalls.
  It can also be set without the wizard: `msiexec /i setup.msi INSTALLDIR=D:\Example /qn`.
- The MSI is not signed. Use for example `osslsigncode` to do that.
- `wixl` 0.106 inverts `Permanent` of environment variables, so they would stay after an uninstall. The application
  corrects that in the finished MSI. A bundle has the commands for that, too. If you only run `wixl` with a downloaded
  `main.wxs`, this correction is missing, and the installation fails if there are
  [executions](#executions-after-the-installation). [MSITOOLS.md](MSITOOLS.md) describes this and other problems of `wixl`.
