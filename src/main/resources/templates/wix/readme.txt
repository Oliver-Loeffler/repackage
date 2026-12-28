{config.name} {config.version} - sources of the Windows installer
{#if !hasZip}

NOTE: No ZIP file was selected when this bundle was saved. The installer only
contains the additional files, and start menu entries may point to missing files.
{/if}

Requirements
------------
wixl and msibuild from msitools (https://gitlab.gnome.org/GNOME/msitools):

  Fedora:          dnf install msitools
  Debian, Ubuntu:  apt install wixl msitools
{#if directoryChoice}

This installer lets the user choose the installation folder. That needs a newer
wixl than most distributions have (0.106 is too old). It fails to open
WixUI_InstallDir.wxs or InstallDirDlg.wxs.
{/if}
{#if config.choosesFeatures}

This installer lets the user select features. That needs a newer wixl than most
distributions have (0.106 is too old). It fails to open CustomizeDlg.wxs.
{/if}
{#if severalCabinets}

This installer has several cabinets or separate ones. That needs a wixl with a
patch. Others print "assertion failed" for visit_file and leave files out, or do
not write the cabinets.
{/if}
{#if newerWixl}

Build the right version of wixl first. This does not change the installed one:

  sh build-msitools.sh
{/if}

Build
-----
Run this in the directory with this file:

  sh build.sh

or enter the commands yourself:

{#if newerWixl}
  PATH="$HOME/.local/share/repackage/msitools/bin:$PATH"
{/if}
{#for command in commands}
  {command}
{/for}

The result is {output}{#if separate} and the files cab*.cab. The MSI only works together with them, so
keep all of them in the same directory{/if}.

The last command writes the SHA256 of the MSI to
{checksumFile}.
It is different after each build, because wixl stores a new ID and the time in
the MSI. To check the file later:

  sha256sum -c {checkedFile}
{#if config.environment}

The commands with msibuild for Environment are necessary because wixl 0.106 does
not mark environment variables for removal, so they would stay after an uninstall. With
later versions they change nothing.
{/if}
{#if config.executions}

The commands with msibuild for CustomAction are necessary because wixl cannot set
the working directory of the programs that run after the installation. Without
these commands the installation fails.
{/if}
{#if config.usesFontTable}

The commands with msibuild for Font.idt and Component are necessary because wixl
cannot register fonts in Windows. Without them the fonts are only copied.
{/if}

Contents
--------
  main.wxs     Definition of the installer.
  {configFile}
               The settings of Repackage. It can read them with "Open configuration".
               The build does not use them.
  payload/     The files that are installed. New files have to be added to main.wxs.
{#if copies}
               Files with the same content are only contained once. The others are
               listed as CopyFile in main.wxs, Windows creates them.
{/if}
{#if config.fonts}
  fonts/       The fonts that are installed in Windows.
{/if}
{#if config.usesFontTable}
  Font.idt     The list of these fonts, as a table for the MSI.
{/if}
  assets/      Icons of the application and its start menu entries that were uploaded
               or created from images, if there are any.
  License.rtf  The license and ...
  ui/bitmaps/  ... the images for the dialogs, if there are any. wixl finds them by
               these names in the current directory.
  originals/   The images and the license as they were uploaded, before they were
               converted. The build does not use them.
