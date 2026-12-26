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
wixl than most distributions have (0.106 is too old). If wixl fails to open
WixUI_InstallDir.wxs or InstallDirDlg.wxs, build the current version first. This
does not change the installed one:

  sh build-msitools.sh
{/if}

Build
-----
Run this in the directory with this file:

  sh build.sh

or enter the commands yourself:

{#if directoryChoice}
  PATH="$HOME/.local/share/repackage/msitools/bin:$PATH"
{/if}
{#for command in commands}
  {command}
{/for}

The result is {output}.
{#if config.environment}

The commands after wixl are necessary because wixl 0.106 does not mark environment
variables for removal, so they would stay after an uninstall. With later versions
they change nothing.
{/if}

Contents
--------
  main.wxs     Definition of the installer. It can also be opened in Repackage with
               "Open configuration".
  payload/     The files that are installed. New files have to be added to main.wxs.
  assets/      Uploaded icons of the start menu entries, if there are any.
  License.rtf  The license and ...
  ui/bitmaps/  ... the images for the dialogs, if there are any. wixl finds them by
               these names in the current directory.
  originals/   The images and the license as they were uploaded. The build does not
               use them.
