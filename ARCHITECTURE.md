# Architecture

This describes which part of Repackage does what, with a focus on the border between JavaScript and Java. The second
half is a [proposal](#proposal-from-javascript-to-java) for moving logic from JavaScript to Java, ordered by effort.

Everything here refers to commit `218d454`. Numbers of lines are lines of code, without comments and empty lines.

## Summary

- **Java does the work** (4,657 lines): it validates the settings, builds the MSI, runs the jobs, and controls the
  access.
- **JavaScript is the whole user interface** (1,502 lines, no framework): it holds everything that the user enters until
  *Submit*, creates the rows of all lists, reads ZIP files, and follows the jobs. The server only delivers an empty
  form.
- **About a quarter of the JavaScript is logic that belongs to the server**, or that already exists there a second time.
  In two cases the versions [behave differently](#rules-that-exist-twice).
- **No test runs any JavaScript.** All 355 tests are for the Java part.
- About 340 lines have to stay in the browser, mainly to select files and upload them with a progress bar.

## Overview

```mermaid
flowchart LR
  subgraph Browser
    form["app.js<br>form, lists, configuration"]
    zipjs["zip.js<br>reads ZIP files"]
    buildjs["build.js, maintenance.js<br>upload, jobs, maintenance"]
  end
  subgraph Server["Server (Java, Quarkus)"]
    web["web<br>pages, API, login"]
    config["config<br>settings, validation, payload"]
    build["build<br>jobs, files, tools"]
    wix["wix<br>main.wxs"]
  end
  tools["wixl, msiinfo, msibuild,<br>strip, rsvg-convert"]
  disk[("Working directory")]
  zipjs --> form --> buildjs
  form -- "configuration as JSON" --> web
  buildjs -- "files, status of jobs" --> web
  web --> config
  web --> build
  build --> config
  build --> wix
  build --> tools
  build --> disk
```

The way from a ZIP file to an MSI:

| Step | Where | What happens |
|---|---|---|
| 1. Open the page | Java | Qute renders the empty form with a new UUID, the missing tools, and what the installed `wixl` can do |
| 2. Select the ZIP file | JavaScript | `zip.js` reads the list of files. Nothing is uploaded, because the file can have several gigabytes |
| 3. Fill in the form | JavaScript | All settings and selected files only exist in the page |
| 4. Validate | Java | `POST /api/validate` gets the configuration with the list of files, and returns the problems by field |
| 5. Upload | JavaScript | One request with the configuration and all files, with a progress bar |
| 6. Build | Java | A job reads the ZIP file again, validates again, and builds the MSI or the bundle |
| 7. Follow the job | JavaScript | Asks for new lines of the log every 0.7 seconds, and shows the downloads at the end |

### Where the data is

| Data | Place | Lost when |
|---|---|---|
| Settings and selected files | Variable `state` and the input fields of the page | The page is closed or reloaded. Browsers only restore the plain input fields |
| Theme | `localStorage` of the browser | The user deletes the data of the browser |
| Job that is shown | Address of the page (`#job=…`) | The page is closed |
| Jobs, maintenance mode | Memory of the server | The application is restarted |
| Uploads | Working directory | The job ends. Those of cancelled jobs stay for 24 hours, but not after a restart |
| Results | Working directory | After 24 hours, or a restart |
| Logs of ended jobs | Working directory, folder `history` | The user empties the history, or has more than 500 |

The server does not store anything of a configuration before *Submit*. This has an advantage that should be kept: when a
session ends or the server is restarted, nobody loses the contents of the form.

## Java

### Package `web`: pages, API and access (407 lines)

| Functionality | Classes |
|---|---|
| Page with the form, login page, logout | `PageResource`, templates in `src/main/resources/templates` |
| API for validation, configurations, jobs and downloads | `ApiResource` |
| API for the disk space, the maintenance mode and the build history | `MaintenanceResource` |
| Login, with the status 401 for scripts instead of a redirect | `LoginMechanism` |
| Roles `users` and `admins` | `Roles`, `application.properties` |
| Rejects uploads before they are stored: maintenance mode, too little disk space | `UploadFilter` |
| Accepts configurations of older versions | `LenientJson`, and the constructors in `InstallerConfig` |

| Request | Purpose | Called by |
|---|---|---|
| `POST /api/validate` | Problems of a configuration, before the upload | `app.js` |
| `POST /api/configuration` | Normalized configuration and its file name, for *Save configuration* | `app.js` |
| `POST /api/jobs`, `POST /api/bundles` | Upload everything and start a job | `build.js` |
| `GET /api/jobs` | Jobs of the user | `build.js` |
| `GET /api/jobs/{id}?from=` | Status, new lines of the log, downloads | `build.js` |
| `POST /api/jobs/{id}/cancel`, `…/restart` | Cancel or restart a job | `build.js` |
| `GET /api/jobs/{id}/files/{file}` | Download a result | `build.js` |
| `GET /api/maintenance` | Disk space, number of jobs, maintenance mode | `maintenance.js` |
| `POST /api/maintenance/empty-history` | Delete the own ended jobs | `maintenance.js` |
| `POST /api/maintenance/delete-files`, `…/stop-jobs`, `…/start-mode` | Actions for administrators | `maintenance.js` |

### Package `config`: settings and rules (1,023 lines)

| Functionality | Classes |
|---|---|
| Data model of all settings, also the format of saved configurations, with the defaults | `InstallerConfig`, `IconChoice` |
| Validation of all settings, each problem with its field | `ConfigValidator`, `Problem` |
| Files and folders of the package: ZIP file, additional files, web links, fonts, their features and conflicts | `Payload` |
| Rules for names and paths on Windows | `WindowsPath` |
| Names of the MSI, the configuration and the bundle | `FileNames` |
| References like `[INSTALLDIR]` | `FormattedText` |

### Package `build`: jobs, files and tools (2,588 lines)

| Functionality | Classes |
|---|---|
| Queue, start, cancel and restart of jobs, all steps of a build, maintenance mode | `PackagingService`, `Job`, `Interruptible` |
| Output of jobs, history of each user | `JobLog`, `JobHistory` |
| Working directory, disk space, cleanup | `WorkDirectory`, `PackagingConfig` |
| Reads and unpacks the ZIP file, finds identical files, leaves out `.pdb` files | `ZipSource`, `Unpacker` |
| Icons from SVG, PNG and JPEG images | `IconConverter`, `IcoWriter` |
| License as RTF, images of the dialogs as BMP | `Assets` |
| Names of fonts | `FontFile` |
| Removes debug information from MinGW programs | `SymbolStripper`, `PeFile` |
| Finds and runs the external tools, and tests what `wixl` can do | `MsiTools`, `ToolRunner`, `BuildCommands` |
| Bundle, ZIP files, SHA256 | `BundleWriter`, `Archives`, `Checksum` |

### Package `wix`: definition of the installer (639 lines)

| Functionality | Classes |
|---|---|
| Components, folders, features, shortcuts, variables, fonts, executions and cleanup for `main.wxs` | `WixGenerator`, `WixDocument` |
| Cabinets, copies of identical files, components for large packages | `FileLayout` |

## JavaScript

The scripts have no build step and no dependencies. All are ES modules except for `theme.js`, which has to run before
the page is painted. The script of Bootstrap is only used for the menu *Add font*. (The comment in `pom.xml` that only
the style sheet is used is older than this menu.) The login page has one line of its own, which keeps `#job=…` in the
address.

| File | Lines | Content |
|---|---:|---|
| `app.js` | 959 | Form, lists, features, fonts, configuration, submit, problems, tabs |
| `build.js` | 273 | Upload, list of jobs, output, downloads, cancel and restart |
| `zip.js` | 123 | Reads the list of files in a ZIP, and unpacks fonts from it |
| `maintenance.js` | 100 | Tab *Maintenance* |
| `theme.js` | 28 | Dark mode |
| `format.js`, `session.js`, `mode.js` | 19 | Sizes, notes about the session and the maintenance mode |

By functionality, each line is counted once:

| Functionality | Lines | Main functions | Has to be in the browser |
|---|---:|---|---|
| **Form and lists**: rows for start menu, variables, files, fonts, executions, cleanup and features; connects inputs with `state`; creates the JSON and reads it again; *New*; marks fields with problems | 470 | `bind`, `render…`, `collect`, `apply`, `showProblems` | No |
| **Jobs and maintenance**: requests, repeated requests, output, cancel and restart, confirmations | 323 | `showJob`, `loadJobs`, `submit`, `load` | Partly |
| **Local files**: select files and folders, fonts from folders, preview of images, upload with progress | 221 | `addFiles`, `addFonts`, `renderDialogFile`, `upload` | **Yes** |
| **Read ZIP files** | 123 | `readZip`, `unpackZip` | No |
| **Contents of the package**: common top folder, suggestions, number of files in a folder, *Adds* or *Replaces* | 99 | `commonRoot`, `zipFolders`, `renderSuggestions`, `renderFolderContents` | No |
| **Configuration files**: images as Base64, check of the format, files that are missing | 91 | `toBase64`, `parseConfiguration`, `missingFiles` | No |
| **Texts**: status, downloads, names of fields, sizes | 82 | `label`, `showArtifacts`, `describe`, `formatSize` | No |
| **Page**: tabs and theme | 54 | `selectTab`, `theme.js` | **Yes** |
| **Derived values**: UUID, ID of a feature, name of a shortcut, installation folder | 39 | `randomUuid`, `featureId`, `renderLocation` | No |
| **Total** | **1,502** | | |

### Rules that exist twice

These rules are in both languages. A change in one of them needs the same change in the other, and no test notices if
that is forgotten.

| Rule | JavaScript | Java | Result |
|---|---|---|---|
| List of files in a ZIP | `zip.js` | `ZipSource` | **Different**, see below |
| Files that have to be selected again | `missingFiles` | `ConfigValidator.checkExtras` | **Different**, see below |
| Text for a rejected upload | `upload` in `build.js` | `UploadFilter`, `MaintenanceModeException` | The page ignores the text of the server |
| Common top folder | `commonRoot` | `Payload.commonRoot` | Same |
| Segments of a path | `segments`, `normalize` | `WindowsPath` | Same |
| Folder of the ZIP, feature of the nearest one | `zipFolders`, `renderFolderContents` | `Payload.hasZipDirectory`, `zipFeature` | Same |
| Additional file replaces one of the ZIP | `renderExtraStates` | `Payload.addExtras` | Same |
| Installation folder | `renderLocation` | `WixGenerator.baseDirectory`, `InstallerConfig.effectiveSubdirectory` | Same |
| Valid and reserved IDs of features | `featureId` | `ConfigValidator` | Same |
| Images in a saved configuration | `images`, `toBase64` | `InstallerConfig.images`, `BundleWriter.withImages` | Same |
| Defaults for older configurations | `apply` | Constructors in `InstallerConfig` | Same |
| Types of files for icons, programs and fonts | Regular expressions in `app.js` | `ConfigValidator`, `Payload.addFonts` | Same |
| Jobs that have ended | `isActive` | `Job.Status.finished` | Same |

*Same* is the result of reading the code. The differences were tested, with `zip.js` in Firefox and with the running
application:

- **Encrypted ZIP files** are accepted by the page and rejected by Java. The validation reports no problem, so the user
  uploads the whole file, and only then the job fails with "invalid CEN header (encrypted entry)".
- **ZIP files with data before the archive**, like self-extracting ones, are rejected by the page as damaged. Java can
  read them, and builds a correct MSI if such a file is sent to the API.
- **Missing files**: the page sends a reference for a file even if the user has not selected it again. So the server
  cannot notice that it is missing, and only the check in JavaScript prevents a job that fails.

## Tests

`mvn test` ran 355 tests in 19 classes: no failures, no errors, and none skipped. Both versions of `wixl` and
`rsvg-convert` were installed. [TEST_SUITE.md](TEST_SUITE.md) describes each test. They show what the application is
responsible for:

| Area | Test classes | Tests |
|---|---|---:|
| Complete builds with `wixl`, contents of the MSI, bundles | `PackagingTest`, `UpstreamWixlTest` | 86 |
| Rules for settings, names and paths | `ConfigValidatorTest`, `FileNamesTest`, `PayloadTest` | 127 |
| Login, roles, public files | `LoginTest` | 53 |
| Icons, images, licenses, fonts, programs, cabinets | `IconConverterTest`, `AssetsTest`, `FontFileTest`, `PeFileTest`, `FileLayoutTest` | 55 |
| Jobs, cancel, history, maintenance mode | `CancelTest`, `JobTest`, `JobHistoryTest`, `InterruptibleTest`, `MaintenanceModeTest` | 24 |
| Disk space and cleanup | `DiskSpaceTest`, `LowDiskSpaceTest`, `WorkDirectoryTest` | 10 |

The tests of the web part send requests directly to the API. For the scripts they only check that these are delivered,
need a login, and are not taken from an old cache. So the 1,502 lines of JavaScript have no automated tests at all.

## Proposal: from JavaScript to Java

### Goal

Java decides, the browser displays. The browser keeps what only it can do: select local files, show their preview,
upload them with progress, and switch tabs and the theme. The following must not get worse:

- The contents of a ZIP file are known before it is uploaded.
- The form keeps its contents when the session ends or the server is restarted.
- The page does not send requests forever, because the session would never end then.

### Before the first step

Write tests that use the page in a real browser, for example with Playwright for Java, so that they run with `mvn test`.
They should cover: select a ZIP file, add an item to each list, save and open a configuration, submit, cancel and
restart a job. Without them, nobody can tell whether a step has kept the functionality. (Not checked: whether the
Quarkus extension for Playwright supports Quarkus 4.0.2.1. The library also works without it.)

### Steps by effort

The effort is relative, there is no basis for an estimate in days:

- **S**: a new request or field in an answer. The page works as before.
- **M**: new Java classes, and the page gets its data in another way.
- **L**: changes who creates the page and holds its data, in all panels.

*Lines* is the JavaScript that the step is about. Not all of it disappears, because some of it is replaced with a
request.

| # | Part | Effort | Lines | Needs |
|---:|---|:---:|---:|:---:|
| 1 | [UUID](#1-uuid-s) | S | 8 | |
| 2 | [Names of fields in problems](#2-names-of-fields-in-problems-s) | S | 13 | |
| 3 | [Texts for jobs, downloads and maintenance](#3-texts-for-jobs-downloads-and-maintenance-s) | S | 60 | |
| 4 | [ID of a feature, name of a shortcut, installation folder](#4-id-of-a-feature-name-of-a-shortcut-installation-folder-s) | S | 31 | |
| 5 | [Missing files](#5-missing-files-s) | S | 19 | |
| 6 | [Open configuration](#6-open-configuration-s) | S | 41 | |
| 7 | [Save configuration](#7-save-configuration-s) | S | 31 | |
| 8 | [List of files in a ZIP](#8-list-of-files-in-a-zip-m) | M | 92 | |
| 9 | [Contents of the package](#9-contents-of-the-package-m) | M | 99 | 8 |
| 10 | [Fonts from a ZIP file](#10-fonts-from-a-zip-file-m) | M | 31 | 8 |
| 11 | [Tab Maintenance](#11-tab-maintenance-m) | M | 79 | 3 |
| 12 | [Tab Build](#12-tab-build-m) | M | 183 | 3, 11 |
| 13 | [Form and lists](#13-form-and-lists-l) | L | 479 | 9, 11 |
| | Stays in the browser | | 336 | |
| | **Total** | | **1,502** | |

### Recommended order

1. The tests in the browser.
2. **Steps 8 and 9**, although they are not the smallest ones. They remove the different treatment of ZIP files, and the
   other rules for the contents of a package that exist twice.
3. Steps 1 to 7 in any order. Each one is independent and can be released on its own.
4. Step 11 as a trial for pages from the server, then 12 and 13. Decide after step 11 whether step 13 is worth it: it is
   by far the largest one, and mostly moves the creation of HTML, not rules.
5. Step 10 last, or not at all, because it has a disadvantage for the user.

### Small steps

#### 1. UUID (S)

`PageResource` already creates one for the page. A request returns another one for *Change* and *New*.

#### 2. Names of fields in problems (S)

`FIELD_NAMES`, `LIST_NAMES` and `describe` become a Java class that turns `shortcuts[0].target` into "Start menu entry
1". `/api/validate` returns this text with each problem. `PackagingService.check` can use it for the log, which contains
the technical names now.

#### 3. Texts for jobs, downloads and maintenance (S)

The answers get the finished texts: status and type of a job, whether it is active, labels of the downloads, and the
values of the tab *Maintenance*. For rejected uploads, the page shows the text that the server already sends.

- The time of a job has to be formatted in the browser, or the list shows the time zone of the server.
- The status codes 413 and 500 come from Quarkus itself without a text for the user, so these two stay in the page.

#### 4. ID of a feature, name of a shortcut, installation folder (S)

The rules for the ID move next to those in `ConfigValidator` that check it. The installation folder is shown while the
user types, so its request has to wait for a short pause.

#### 5. Missing files (S)

For a file that is not selected, the page sends its name without a key. `ConfigValidator` then reports it for the icons,
images, license, fonts and additional files, those of the dialogs only with the setup wizard. The ZIP file needs a rule
of its own: it may be missing for a bundle, but not for an installer, even if there are additional files. This also
protects the API.

#### 6. Open configuration (S)

The page sends the file to the server. That checks the format and returns the configuration with all defaults, so the
special cases for older versions in `apply` are not needed any more. Java accepts `{}` as a configuration, so it needs
an explicit check for files that are something else. The page still creates files from the images in it, for the preview
and the upload.

#### 7. Save configuration (S)

The page sends the configuration with the icons and dialog images, and the server returns the complete file. The Java
code already exists for the bundle (`BundleWriter.withImages`) and has to move to a place where both can use it.

### Medium steps

#### 8. List of files in a ZIP (M)

The list is at the end of a ZIP file. So the browser only sends this part, and Java reads it:

1. The browser sends the size of the file and its last 64 KB, which is `file.slice(…)` and one request.
2. If the list is longer, the server answers where it starts, and the browser sends everything from there.
3. The server writes this to a file of the original size, at the same position. The rest of it is a gap that needs no
   disk space.
4. `ZipSource` reads the list from it **without any change**, because it does not need the contents for that.
5. The server keeps the list with an ID, and the page only uses the ID.

Steps 3 and 4 were tried out with the current `ZipSource` and six ZIP files: a normal one, with UTF-8 names, with DOS
names, encrypted, with data before the archive, and with 70,000 entries (ZIP64). The result was always the same as for
the complete file. For the 70,000 entries, the browser would send 4.5 MB. The file system has to support files with
gaps, like all common ones of Linux do.

- The preview and the build then use the same code, so they cannot differ.
- An encrypted file is rejected right away instead of after the upload.
- After a restart the server does not know the ID any more. The browser still has the file and sends its end again.
- The lists need a limit for their size and have to be deleted after some time, like other files in the working
  directory.

#### 9. Contents of the package (M)

A new Java class next to `Payload` returns what the page shows about the package: summary, common top folder,
suggestions for the five lists, *Adds* or *Replaces*, and the number of files in each folder of a feature. `Payload`
already has the rules, only the order of the suggestions is new.

This needs step 8. Otherwise the page would have to send all entries after each change: a request with 52,458 entries
had 2.3 MB.

#### 10. Fonts from a ZIP file (M)

The server finds the fonts in the list from step 8, and takes them from the ZIP file in the job. **Disadvantage:** the
whole ZIP file has to be uploaded, and not only the fonts in it. The data model needs a reference to a file inside of an
uploaded ZIP.

#### 11. Tab Maintenance (M)

The server returns the contents of the tab as HTML, from the existing Qute template. The page only needs one small
function that sends a request and replaces a part of the page. It is a good first try: the tab is small, and the browser
has no data of its own there.

- Qute can render a part of a template (*fragments*), the version in use supports that.
- The function has to handle the status 401 like `isLoggedIn`, and must only repeat requests as long as there are active
  jobs.

#### 12. Tab Build (M)

The same for the list of jobs, the status, the buttons and the downloads. The browser still adds new lines to the output
and keeps its position, repeats the request, and starts the download of a bundle. The upload does not change.

- The list of jobs must not be replaced while it is open.

### Large step

#### 13. Form and lists (L)

The input fields become the only place for the settings, instead of the variable `state`:

- Each field gets a name, for example `shortcuts[0].target`. These names already exist for the problems.
- *Add* and *Remove* send the form. Java reads it as an `InstallerConfig` and returns the panel with the new rows.
- *Open configuration* and *New* return the complete form.
- Selected files stay in the browser, in a list by their key. The row has the key in a hidden field.
- Java also formats the sizes of the files, so `format.js` is not needed any more.

The server does not store the form, so it still survives a restart and the end of a session. A draft for each user on
the server would be the alternative, but it needs rules for several open pages, for its deletion and for restarts.

Risks: the focus and the position of the cursor get lost if a panel is replaced while the user types, so only *Add* and
*Remove* may do that. Each of them needs a connection to the server, which the page does not need today.

The lists can be moved one after the other. *Cleanup* and *Executions* are the simplest ones, the features affect all
others and should be the last.

### What stays in JavaScript

| Part | Lines today | Reason |
|---|---:|---|
| Select files, folders and fonts, preview of images | 170 | Only the browser has access to local files |
| Upload with progress and cancel | 51 | A normal form cannot show the progress |
| Submit, session, maintenance mode | 61 | Sends the files that were selected |
| Tabs and theme | 54 | Need no server. The tabs could use the script of Bootstrap, which the page already loads |
| **Total** | **336** | |

The function from step 11 is new, and each step leaves some lines for its requests. So the result is not exactly this
number.

### Not recommended

- **A framework like Vaadin**, which has the whole user interface in Java. It would replace all templates at once
  instead of step by step, and usually keeps the state of each open page on the server, so a restart would lose the
  contents of the form.
- **Compile Java to JavaScript or WebAssembly**, for example with TeaVM. The rules would exist only once, but they would
  still run in the browser, with a more complicated build.
- **Upload the ZIP file as soon as it is selected.** This would be the simplest way to read it in Java. But it needs the
  time and the disk space for up to 20 GB, also if the user has selected the wrong file or never submits.
