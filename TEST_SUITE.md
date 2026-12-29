# Test suite

All automated tests of Repackage as of commit `a8ed790`: 133 test methods in 19 classes. Many methods run several times
with different values, so `mvn test` reports 355 tests. The manual tests on Windows are not part of this list.

## Test classes

*Added with* is the feature that the class was created for, and *Commit* the one that added the class. Some classes got tests
for other features later, see the second table.

| Test class | Test methods | Tests run | Added with | Commit |
|---|---:|---:|---|---|
| `PackagingTest` | 29 | 38 | Repackage ZIP files as MSI installers | `841d2d8` |
| `AssetsTest` | 4 | 4 | Repackage ZIP files as MSI installers | `841d2d8` |
| `ConfigValidatorTest` | 18 | 82 | Repackage ZIP files as MSI installers | `841d2d8` |
| `PayloadTest` | 10 | 15 | Repackage ZIP files as MSI installers | `841d2d8` |
| `UpstreamWixlTest` | 4 ¹ | 48 | Upstream wixl with more dialogs | `a5e21f6` |
| `DiskSpaceTest` | 2 | 2 | Free disk space reliably | `a5e21f6` |
| `LowDiskSpaceTest` | 2 | 4 | Free disk space reliably | `a5e21f6` |
| `WorkDirectoryTest` | 4 | 4 | Free disk space reliably | `a5e21f6` |
| `FileLayoutTest` | 4 | 12 | Large packages | `0bad9b2` |
| `PeFileTest` | 6 | 13 | Remove debug symbols | `7ea4712` |
| `LoginTest` | 14 | 53 | Login | `483dbe8` |
| `FileNamesTest` | 4 | 30 | Save the configuration as `<name>-<version>.repackage.json` | `bd7019d` |
| `IconConverterTest` | 10 | 18 | Convert images to icons | `bd85832` |
| `CancelTest` | 6 | 7 | Cancel and restart jobs | `1a1f94e` |
| `InterruptibleTest` | 2 | 2 | Cancel and restart jobs | `1a1f94e` |
| `JobTest` | 4 | 4 | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `MaintenanceModeTest` | 1 | 1 | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `JobHistoryTest` | 6 | 10 | Keep the logs of old jobs | `c39dfa9` |
| `FontFileTest` | 3 | 8 | Install fonts | `d4abe58` |
| **Total** | **133** | **355** | | |

¹ `UpstreamWixlTest` also runs the 29 methods of `PackagingTest` with the newer `wixl`. They are 38 of its 48 tests.

Tests are skipped if a tool is missing: `wixl` or `unzip` for most tests that build a package, `rsvg-convert` for those that convert
SVG images, and the result of `scripts/build-msitools.sh` for `UpstreamWixlTest`.

## Test methods

*Feature* is what the method tests, and *Commit* the one that introduced the method. Later commits may have extended it.

| Test class | Test method | Description | Feature | Commit |
|---|---|---|---|---|
| `PackagingTest` | `servesThePage` | The page of the application is delivered after the login | Repackage ZIP files as MSI installers | `841d2d8` |
| `PackagingTest` | `browsersAskForNewScripts` | Browsers ask for new versions of scripts and styles, so that the page never uses old ones after an update | Current scripts after an update | `663a403` |
| `PackagingTest` | `savedConfigurationCanBeOpenedAgain` | A saved configuration contains all settings unchanged, including the content of an uploaded icon, and has the expected file name | Save and open configuration | `841d2d8` |
| `PackagingTest` | `savesIncompleteConfiguration` | An empty configuration can be saved, but the validation reports what is missing | Save and open configuration | `841d2d8` |
| `PackagingTest` | `buildsInstallerForUser` | Builds a complete MSI for the current user: files, links, environment variables, license and working buttons in the dialogs | Repackage ZIP files as MSI installers | `841d2d8` |
| `PackagingTest` | `buildsInstallerForMachine` | Builds an MSI for all users that installs to the program files folder and removes all of its folders | Repackage ZIP files as MSI installers | `841d2d8` |
| `PackagingTest` | `buildsX86InstallerIfDesired` | Builds a 32-bit MSI if x86 is selected, for the current user and for all users | 64-bit and 32-bit packages | `841d2d8` |
| `PackagingTest` | `bundleBuildsTheInstaller` | The bundle contains all files, the originals and the configuration with its images, and its script builds the MSI | Save bundle | `841d2d8` |
| `PackagingTest` | `bundleDoesNotNeedZip` | A bundle can be created without a ZIP file. Its log and README mention that | Save bundle | `841d2d8` |
| `PackagingTest` | `runsProgramsAfterTheInstallation` | Programs run in the right order with escaped arguments, and before Windows registers the application, so that a rollback works | Executions after the installation | `1df5a8b` |
| `PackagingTest` | `userCanLeaveOutFeatures` | Files, links, variables, fonts and executions belong to their features, and identical files are only shared within one feature | Selectable features | `82a0fe2` |
| `PackagingTest` | `featuresCanHaveManyComponents` | A feature with too many components is split into hidden parts that follow it | Selectable features | `82a0fe2` |
| `PackagingTest` | `featureChoiceNeedsTheDialog` | The page to select features is only accepted if wixl supports it. A bundle can always be created | Selectable features | `82a0fe2` |
| `PackagingTest` | `installsFonts` | Fonts are installed and registered for the current user or for all users, also by the script in the bundle | Install fonts | `d4abe58` |
| `PackagingTest` | `installerCanConsistOfFonts` | An installer can consist of fonts only | Install fonts | `d4abe58` |
| `PackagingTest` | `rejectsFilesThatAreNoFonts` | The job fails with a clear message if an uploaded font is not a TrueType font | Install fonts | `d4abe58` |
| `PackagingTest` | `cleansUpAfterAnUninstall` | The selected folders are deleted after a successful uninstall, but never by an upgrade | Cleanup after an uninstall | `08fc688` |
| `PackagingTest` | `usesTheFileNameOfTheUser` | The name from the user is used for the MSI, log, checksum and bundle, also with special characters | File name of the MSI | `9941f69` |
| `PackagingTest` | `createsIconsFromImages` | Uploaded images and images in the package become icons of the start menu. Existing icons are not changed | Convert images to icons | `bd85832` |
| `PackagingTest` | `applicationHasAnIcon` | The list of installed apps gets the uploaded icon, the one from the package, or the first one of the start menu | Icon of the application | `9c64dae` |
| `PackagingTest` | `storesIdenticalFilesOnce` | Files with the same content are stored once in the MSI, and Windows creates the copies | Store identical files once | `0bad9b2` |
| `PackagingTest` | `removesDebugSymbols` | Removes `.pdb` files and MinGW debug information, but does not change signed files, installers and drivers | Remove debug symbols | `7ea4712` |
| `PackagingTest` | `keepsDebugSymbolsOfFileWithProtectedCopy` | A program stays unchanged if an identical file must not be changed | Remove debug symbols | `7ea4712` |
| `PackagingTest` | `packageCannotConsistOfDebugSymbols` | The job fails if no files are left after the debug symbols were removed | Remove debug symbols | `7ea4712` |
| `PackagingTest` | `acceptsConfigurationsWithoutNewSettings` | Older configurations without the newer settings get the default values | Save and open configuration | `7ea4712` |
| `PackagingTest` | `separateCabinetsNeedPatchedWixl` | Separate cabinets are only accepted if wixl supports them. A bundle can always be created | Large packages | `0bad9b2` |
| `PackagingTest` | `directoryChoiceNeedsTheDialog` | The choice of the folder is only accepted if wixl has the dialog. A bundle can always be created | Upstream wixl with more dialogs | `a5e21f6` |
| `PackagingTest` | `failedBuildOnlyOffersLogs` | A failed job shows the error and only offers its log for download | Build jobs and logs | `841d2d8` |
| `PackagingTest` | `acceptsManyFiles` | 1500 additional files can be uploaded in one request | Files and folders of the package | `841d2d8` |
| `AssetsTest` | `convertsTextToRtf` | A plain text license becomes RTF with escaped special characters | License and dialog images | `841d2d8` |
| `AssetsTest` | `readsLicenseInLegacyEncoding` | A license file in the encoding Windows-1252 is read correctly | License and dialog images | `841d2d8` |
| `AssetsTest` | `scalesTransparentPngToBmp` | A transparent PNG becomes a BMP in the size of the banner, with a white background | License and dialog images | `841d2d8` |
| `AssetsTest` | `rejectsOtherFiles` | A file that is not an image is rejected | License and dialog images | `841d2d8` |
| `ConfigValidatorTest` | `acceptsCompleteConfiguration` | A complete configuration has no problems | Validation of the settings | `841d2d8` |
| `ConfigValidatorTest` | `packagesAre64BitByDefault` | Packages are 64-bit if the configuration does not say anything else | 64-bit and 32-bit packages | `841d2d8` |
| `ConfigValidatorTest` | `reportsEveryProblemWithItsField` | Every problem is reported together with the field that causes it | Validation of the settings | `841d2d8` |
| `ConfigValidatorTest` | `checksVersion` | Accepts only versions that Windows Installer supports | Validation of the settings | `841d2d8` |
| `ConfigValidatorTest` | `checksFileName` | Accepts only file names that are valid on Windows | File name of the MSI | `9941f69` |
| `ConfigValidatorTest` | `limitsTheLengthOfTheFileName` | Limits the length of the file name in bytes | File name of the MSI | `9941f69` |
| `ConfigValidatorTest` | `checksIcons` | An icon has to be a supported image in the package. An uploaded icon has precedence | Icon of the application | `9c64dae` |
| `ConfigValidatorTest` | `checksExecutions` | An execution needs an `.exe` file of the package, and only known properties in its arguments | Executions after the installation | `1df5a8b` |
| `ConfigValidatorTest` | `checksFoldersOfTheCleanup` | Only folders inside the installation folder can be deleted, without wildcards and variables | Cleanup after an uninstall | `08fc688` |
| `ConfigValidatorTest` | `limitsTheFoldersOfTheCleanup` | Limits the number of folders, because Windows limits the length of a command | Cleanup after an uninstall | `08fc688` |
| `ConfigValidatorTest` | `limitsTheNumberOfExecutions` | Accepts at most 99 executions | Executions after the installation | `1df5a8b` |
| `ConfigValidatorTest` | `checksFonts` | Accepts only uploaded `.ttf` files with different names, and an installer that only has fonts | Install fonts | `d4abe58` |
| `ConfigValidatorTest` | `checksFeatures` | Checks the IDs and names of features, including reserved IDs | Selectable features | `82a0fe2` |
| `ConfigValidatorTest` | `featuresMustBeDifferentAndUsed` | Features need different IDs and names, and at least one item that belongs to them | Selectable features | `82a0fe2` |
| `ConfigValidatorTest` | `checksFoldersOfFeatures` | A folder of a feature has to exist in the ZIP and can only be assigned once | Selectable features | `82a0fe2` |
| `ConfigValidatorTest` | `programsMustBeInstalledWithTheirLinksAndExecutions` | A link or an execution cannot be installed without its program | Selectable features | `82a0fe2` |
| `ConfigValidatorTest` | `severalFeaturesCanExtendTheSameVariable` | Different features can extend the same variable, but not set it several times | Selectable features | `82a0fe2` |
| `ConfigValidatorTest` | `escapesOnlyUnknownBrackets` | Brackets are escaped for Windows Installer, except for known properties like `[INSTALLDIR]` | Validation of the settings | `841d2d8` |
| `PayloadTest` | `listsFilesAndImplicitDirectories` | Lists all files of the ZIP and the folders that only result from their paths | Files and folders of the package | `841d2d8` |
| `PayloadTest` | `leavesOutTheTopLevelDirectory` | The common top folder of the ZIP is left out if desired | Files and folders of the package | `841d2d8` |
| `PayloadTest` | `keepsDirectoriesIfThereIsNoCommonOne` | Folders are kept if the files do not have a common top folder | Files and folders of the package | `841d2d8` |
| `PayloadTest` | `extraFileReplacesFileOfZipIgnoringCase` | An additional file replaces the one with the same path in the ZIP, regardless of upper and lower case | Files and folders of the package | `841d2d8` |
| `PayloadTest` | `rejectsPathsThatWindowsCannotStore` | Rejects paths that leave the folder or are not valid on Windows | Files and folders of the package | `841d2d8` |
| `PayloadTest` | `treatsAbsolutePathsInZipAsRelative` | Absolute paths in the ZIP are treated as relative ones | Files and folders of the package | `841d2d8` |
| `PayloadTest` | `reportsConflicts` | Reports paths that only differ in case, and names that are both a file and a folder | Files and folders of the package | `841d2d8` |
| `PayloadTest` | `filesOfTheZipBelongToTheFeatureOfTheNearestFolder` | A file of the ZIP belongs to the feature of the nearest assigned folder | Selectable features | `82a0fe2` |
| `PayloadTest` | `additionalFilesAndWebLinksHaveTheirOwnFeature` | Additional files, empty folders and web links have their own feature, regardless of their folder | Selectable features | `82a0fe2` |
| `PayloadTest` | `additionalDirectoryIsCreatedWithoutItsContents` | An additional folder is created even if the feature of its files is left out | Selectable features | `82a0fe2` |
| `UpstreamWixlTest` | `separateCabinetsAreDownloadedTogether` | An MSI with separate cabinets is downloaded as one ZIP file, together with its checksum | Large packages | `0bad9b2` |
| `UpstreamWixlTest` | `largePackageHasSeveralCabinetsAndFeatures` | A package with 31,500 files is split over several cabinets and features | Large packages | `0bad9b2` |
| `UpstreamWixlTest` | `userCanSelectFeatures` | The wizard has the page to select features at the right position, and features can be changed later | Selectable features | `82a0fe2` |
| `UpstreamWixlTest` | `userCanChooseTheDirectory` | The wizard lets the user choose the folder, and the installer finds it again for upgrades | Upstream wixl with more dialogs | `a5e21f6` |
| `DiskSpaceTest` | `startDeletesLeftovers` | The application deletes the files of a crashed run when it starts | Free disk space reliably | `a5e21f6` |
| `DiskSpaceTest` | `severeErrorDoesNotLeaveFiles` | Only the log stays if a job ends with a severe error such as too little memory | Free disk space reliably | `a5e21f6` |
| `LowDiskSpaceTest` | `rejectsUploads` | Uploads are rejected if there is not enough disk space, and no files are left | Free disk space reliably | `a5e21f6` |
| `LowDiskSpaceTest` | `reportsProblemBeforeTheUpload` | The validation reports too little disk space before the upload starts | Free disk space reliably | `a5e21f6` |
| `WorkDirectoryTest` | `deletesLeftoversOfCrashedApplicationButNotOfRunningOne` | Leftovers of a crashed application are deleted, those of one that is still running are not | Free disk space reliably | `a5e21f6` |
| `WorkDirectoryTest` | `regularCleanupKeepsActiveAndRecentJobs` | The regular cleanup only deletes old jobs that are not active | Free disk space reliably | `a5e21f6` |
| `WorkDirectoryTest` | `countsLinkedFilesOnce` | The used disk space counts files with several links only once | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `WorkDirectoryTest` | `keepsReserveFree` | Reports a problem if an upload would use up the disk space that has to stay free | Free disk space reliably | `a5e21f6` |
| `FileLayoutTest` | `smallPackageIsNotSplit` | A small package has one embedded cabinet | Large packages | `0bad9b2` |
| `FileLayoutTest` | `startsNewCabinetBeforeTheLimits` | A new cabinet starts before the limits for size and number of files are exceeded | Large packages | `0bad9b2` |
| `FileLayoutTest` | `separatesLargeCabinets` | Large cabinets become separate files, unless the user has selected something else | Large packages | `0bad9b2` |
| `FileLayoutTest` | `findsDuplicates` | Decides whether identical files are stored once, depending on the setting and the number of files | Store identical files once | `0bad9b2` ² |
| `PeFileTest` | `recognizesProgramsOfMinGw` | Recognizes MinGW programs with debug information, and whether they are signed | Remove debug symbols | `7ea4712` |
| `PeFileTest` | `recognizesLinkers` | Recognizes which linker has created a program | Remove debug symbols | `7ea4712` |
| `PeFileTest` | `onlyZerosArePadding` | Data after the end of a program is recognized, unless it only consists of zeros | Remove debug symbols | `7ea4712` |
| `PeFileTest` | `ignoresOtherFiles` | Scripts and incomplete files are not treated as programs | Remove debug symbols | `7ea4712` |
| `PeFileTest` | `comparesWhatWindowsLoads` | Finds every relevant difference between a program and its version without debug information | Remove debug symbols | `7ea4712` |
| `PeFileTest` | `restoresFlagsOfSections` | Restores the flags of sections that `strip` has changed, and the checksum | Remove debug symbols | `7ea4712` |
| `LoginTest` | `pagesNeedLogin` | Every page leads to the login, also with unusual spellings of the address | Login | `483dbe8` |
| `LoginTest` | `requestsOfScriptsNeedLogin` | Requests of the scripts are answered with 401 without a login, not with a redirect | Login | `483dbe8` |
| `LoginTest` | `uploadsWithoutLoginAreNotStored` | Uploads without a login are rejected, and nothing of them is stored | Login | `483dbe8` |
| `LoginTest` | `loginPageIsPublic` | The login page, its style and its icon are available without a login | Login | `483dbe8` |
| `LoginTest` | `everythingOnTheLoginPageIsPublic` | All files that the login page uses are available without a login, including Bootstrap | Bootstrap 5.3 | `d6c1c31` |
| `LoginTest` | `bothPagesUseTheSameVersionOfBootstrap` | The login page and the application use the same version of Bootstrap | Bootstrap 5.3 | `d6c1c31` |
| `LoginTest` | `loginPageHasForm` | The login page has the icon and the fields for user and password | Login | `483dbe8` |
| `LoginTest` | `rejectsWrongPassword` | A wrong or missing user or password is rejected with a message | Login | `483dbe8` |
| `LoginTest` | `loginOpensThePage` | A login opens the application and sets a protected cookie | Login | `483dbe8` |
| `LoginTest` | `ignoresForgedSession` | A forged session cookie does not give access | Login | `483dbe8` |
| `LoginTest` | `logoutEndsSession` | The logout deletes the session cookie and leads to the login page | Login | `483dbe8` |
| `LoginTest` | `groupsAreRoles` | The groups in `application.properties` become the roles of the user | Login | `483dbe8` |
| `LoginTest` | `usersWithoutRoleHaveNoAccess` | A user without one of the two roles has no access | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `LoginTest` | `onlyAdministratorsHaveTheActionsForMaintenance` | Only administrators see the buttons for the maintenance and may use their functions | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `FileNamesTest` | `createsSafeNames` | Creates safe file names from the name and version, also with special characters and other scripts | Safe file names | `bd7019d` |
| `FileNamesTest` | `userCanChooseTheNameOfTheInstaller` | The name from the user replaces the default name of the MSI, but not that of the configuration | File name of the MSI | `9941f69` |
| `FileNamesTest` | `replacesInvisibleCharacters` | Invisible and incomplete characters are replaced | Safe file names | `bd7019d` |
| `FileNamesTest` | `fitsIntoTheLimitOfTheFileSystem` | Very long names are shortened without cutting characters in half | Safe file names | `bd7019d` |
| `IconConverterTest` | `keepsTransparencyInAllSizes` | A PNG becomes an icon with seven sizes that keeps its transparency, without bright edges | Convert images to icons | `bd85832` |
| `IconConverterTest` | `centersOtherShapes` | Images that are not square are centered | Convert images to icons | `bd85832` |
| `IconConverterTest` | `doesNotEnlargeImages` | An icon only has the sizes that are not larger than the image | Convert images to icons | `bd85832` |
| `IconConverterTest` | `readsJpegAndGrayImages` | Reads JPEG images and images in shades of gray | Convert images to icons | `bd85832` |
| `IconConverterTest` | `doesNotChangeIcons` | A Windows icon is used unchanged, even with a wrong extension | Convert images to icons | `bd85832` |
| `IconConverterTest` | `rejectsOtherFiles` | Files that are not images, and damaged images, are rejected with their name | Convert images to icons | `bd85832` |
| `IconConverterTest` | `reportsMissingSvgTool` | The validation reports SVG icons if `rsvg-convert` is not installed | Convert images to icons | `bd85832` |
| `IconConverterTest` | `convertsSvg` | An SVG image becomes an icon with all sizes and transparency | Convert images to icons | `bd85832` |
| `IconConverterTest` | `svgCannotReadOtherFiles` | An SVG image cannot include other files of the server | Convert images to icons | `bd85832` |
| `IconConverterTest` | `rejectsBrokenSvg` | A broken SVG image is rejected and leaves no file | Convert images to icons | `bd85832` |
| `CancelTest` | `runningJobCanBeCancelledAndRestarted` | A running job stops together with `wixl`, keeps its uploads, and succeeds after a restart | Cancel and restart jobs | `1a1f94e` |
| `CancelTest` | `waitingJobCanBeCancelledAndRestarted` | A waiting job can be cancelled and restarted without affecting the running one | Cancel and restart jobs | `1a1f94e` |
| `CancelTest` | `maintenanceStopsAllJobsAndDeletesTheirFiles` | The maintenance stops all jobs, deletes the files of ended ones, and shows the correct disk space | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `CancelTest` | `usersOnlySeeTheirOwnJobs` | The list of jobs only has those of the user, with the current status, on every computer and after their files were deleted | Build history for each user | `c96daee` |
| `CancelTest` | `usersCanEmptyTheirHistory` | A user can delete all own jobs that have ended, with their files. Active jobs and those of other users stay | Empty build history | `a8ed790` |
| `CancelTest` | `unknownJobs` | Cancelling or restarting an unknown job is answered with 404 | Cancel and restart jobs | `1a1f94e` |
| `InterruptibleTest` | `stopsToCreateAnArchive` | The creation of a ZIP file stops when the job is cancelled | Cancel and restart jobs | `1a1f94e` |
| `InterruptibleTest` | `stopsToCompareUploads` | The comparison of large uploads stops when the job is cancelled, and the upload stays | Cancel and restart jobs | `1a1f94e` |
| `JobTest` | `discardedJobCannotBeRestarted` | A job cannot be restarted after its files were deleted | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `JobTest` | `restartedJobKeepsItsFiles` | The files of a restarted job cannot be deleted | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `JobTest` | `cannotBeCancelledAfterTheWorkIsDone` | A job cannot be cancelled any more after its work is done | Cancel and restart jobs | `9853b7b` |
| `JobTest` | `doesNotBeginAfterItWasCancelled` | A job that was cancelled while it was waiting never starts | Cancel and restart jobs | `9853b7b` |
| `MaintenanceModeTest` | `rejectsNewJobsButContinuesOthers` | The maintenance mode rejects new jobs and restarts, continues the existing jobs, and cannot be ended | Maintenance tab, maintenance mode and roles | `9853b7b` |
| `JobHistoryTest` | `keepsLogsAfterARestart` | The log and state of a job are still available after the application was restarted | Keep the logs of old jobs | `c39dfa9` |
| `JobHistoryTest` | `listsTheJobsOfAUser` | The stored jobs are listed for each user, also after a restart and if another instance has added some | Build history for each user | `c96daee` |
| `JobHistoryTest` | `listsJobsOfOlderVersionsSeparately` | Logs without a user are listed separately with name and time, and damaged ones are left out | Build history for each user | `c96daee` |
| `JobHistoryTest` | `deletesTheHistoryOfAUser` | Only the logs of one user are deleted, and those without a user only if desired | Empty build history | `a8ed790` |
| `JobHistoryTest` | `deletesTheOldestLogs` | The oldest logs of a user are deleted if there are more than allowed, but not those of other users | Keep the logs of old jobs | `c39dfa9` |
| `JobHistoryTest` | `doesNotReadOtherFiles` | A manipulated job ID cannot be used to read other files | Keep the logs of old jobs | `c39dfa9` |
| `FontFileTest` | `prefersTheEnglishFullName` | Reads the full name of a font, preferably the English one | Install fonts | `d4abe58` |
| `FontFileTest` | `rejectsOtherFiles` | Web fonts, font collections and other files are rejected | Install fonts | `d4abe58` |
| `FontFileTest` | `rejectsDamagedFonts` | Damaged fonts are rejected | Install fonts | `d4abe58` |

² Introduced as `findsDuplicatesInLargePackages`, renamed and extended in `7ea4712`.
