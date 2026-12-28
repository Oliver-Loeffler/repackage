# Known problems of msitools

Repackage works around these bugs of `wixl`. The versions are those of `wixl --version`.

| Problem | Affected | Fixed upstream |
|---|---|---|
| [OK in the folder dialog does nothing](#ok-in-the-folder-dialog-does-nothing) | 0.106.214 (first version with these dialogs that was tested) | not in `c3a27719` of 2026-12-26 |
| [Files cannot be put into a second cabinet](#files-cannot-be-put-into-a-second-cabinet) | 0.106.73, 0.106.214 | not in `c3a27719`, patched by `scripts/build-msitools.sh` |
| [Copies without a name are left out](#copies-without-a-name-are-left-out) | 0.106.73, 0.106.214 | not in `c3a27719` |
| [Environment variables stay after an uninstall](#environment-variables-stay-after-an-uninstall) | 0.106.73 | yes, commit `28ad4bc` |
| [Custom actions cannot have a working directory](#custom-actions-cannot-have-a-working-directory) | 0.106.73, 0.106.214 | not in `c3a27719` |

## OK in the folder dialog does nothing

### Problem

An installer with the dialog set `WixUI_InstallDir` lets the user choose the installation folder. *Change…* opens the
dialog `BrowseDlg`. Its button *OK* looks normal, but nothing happens when it is clicked. The user can only cancel, and
the selected folder is lost. `wixl` prints neither an error nor a warning.

### Cause

A button of an MSI does what the table `ControlEvent` says. In WiX, these events come from `Publish` elements. The file
`BrowseDlg.wxs` has none for *OK*, because they depend on the dialog set. `WixUI_FeatureTree.wxs` contains them,
`WixUI_InstallDir.wxs` does not.

### Fix in Repackage

If the user may choose the folder, the template `src/main/resources/templates/wix/main.xml` adds the missing events:

```xml
<!-- in Product -->
<UIRef Id="BrowseDialogEvents"/>

<!-- next to Product -->
<Fragment>
  <UI Id="BrowseDialogEvents">
    <Publish Dialog="BrowseDlg" Control="OK" Event="SetTargetPath" Value="[_BrowseProperty]" Order="1" Condition="1 = 1"/>
    <Publish Dialog="BrowseDlg" Control="OK" Event="EndDialog" Value="Return" Order="2" Condition="1 = 1"/>
  </UI>
</Fragment>
```

- The first event takes over the folder, the second one closes the dialog. The order matters.
- The elements have to be in a `Fragment` that is referenced with `UIRef`. `wixl` does not accept a `UI` element directly
  in `Product`.
- The condition is part of the key of the table. `1 = 1` is always true, but differs from the usual `1`. So the events do
  not collide with those of a corrected `wixl`. If both exist, the folder is set twice, which does no harm.

The same lines fix any other `main.wxs` that uses `WixUI_InstallDir`.

### Fix in msitools

The two events belong into `data/ext/ui/WixUI_InstallDir.wxs`, as in `WixUI_FeatureTree.wxs`:

```diff
             <Publish Dialog="InstallDirDlg" Control="ChangeFolder" Event="SpawnDialog" Value="BrowseDlg" Order="2" Condition="1" />
 
+            <Publish Dialog="BrowseDlg" Control="OK" Event="SetTargetPath" Value="[_BrowseProperty]" Order="3" Condition="1" />
+            <Publish Dialog="BrowseDlg" Control="OK" Event="EndDialog" Value="Return" Order="4" Condition="1" />
             <Publish Dialog="VerifyReadyDlg" Control="Back" Event="NewDialog" Value="InstallDirDlg" Order="1" Condition="NOT Installed" />
```

The existing test *UIRef enables bundled UI* in `tests/wixl.bats` only checks that the dialog exists. With these lines
it fails without the fix and passes with it:

```diff
   echo "$output" | tr -d '\r' | grep -q $'^LicenseAgreementDlg\tNext\tNewDialog\tInstallDirDlg\t'
+  echo "$output" | tr -d '\r' | grep -q $'^BrowseDlg\tOK\tSetTargetPath\t\[_BrowseProperty\]\t'
+  echo "$output" | tr -d '\r' | grep -q $'^BrowseDlg\tOK\tEndDialog\tReturn\t'
```

Bugs are reported at <https://gitlab.gnome.org/GNOME/msitools/-/issues>. The workaround in Repackage can be removed as
soon as `scripts/build-msitools.sh` builds a revision with the fix. Bundles that were saved before keep it, and that is
fine.

### How to prevent it

A successful build does not prove that the dialogs work, so check the finished MSI: **each enabled button needs at least
one event.** This lists the buttons that do nothing, and should print nothing:

```shell
msi=setup.msi
{ msiinfo export $msi ControlEvent | sed 's/^/E\t/'
  msiinfo export $msi ControlCondition | sed 's/^/C\t/'
  msiinfo export $msi Control | sed 's/^/B\t/'
} | tr -d '\r' | awk -F'\t' '
  $1 == "E" { event[$2 FS $3] = 1 }
  $1 == "C" && $4 == "Enable" { enabled[$2 FS $3] = 1 }
  $1 == "B" && $4 == "PushButton" && !event[$2 FS $3] && (int($9 / 2) % 2 || enabled[$2 FS $3]) { print $2, $3 }'
```

For an MSI with the bug it prints `BrowseDlg OK`. Buttons that are always disabled, like *Back* on the first page, are
left out on purpose.

- The tests of Repackage do the same check for the dialogs with and without a license, folder and feature selection
  (`PackagingTest.assertButtonsWork`). It runs with the `wixl` of the system and with the one of
  `scripts/build-msitools.sh`, if that exists.
- `scripts/build-msitools.sh` builds a fixed revision for this reason. Before `REF` is changed there, build the new one
  and run the tests with it:

  ```shell
  scripts/build-msitools.sh --prefix /tmp/msitools-new --ref master
  REPACKAGE_MSITOOLS_HOME=/tmp/msitools-new mvn package
  ```
- The check does not notice events with a wrong effect. Click through new dialogs at least once, in Windows or Wine,
  including *Change…* and *Back*.

## Files cannot be put into a second cabinet

### Problem

`wixl` writes one cabinet for each `Media` element. But for a `File` with another `DiskId` than 1 it prints this message and
leaves the file out:

```
wixl_wix_builder_real_visit_file: assertion 'g_strcmp0 (_tmp4_, "1") == 0' failed
```

The exit code is still 0. So all files have to be in one cabinet, which can only hold 65535 files and 65535 blocks of
32 KiB. Version 0.106.73 cannot write cabinets outside of the MSI (`EmbedCab="no"`) either.

### Fix

The code that writes the cabinets already supports several ones, only the check is in the way. `scripts/build-msitools.sh`
applies this patch, which replaces it by an error for a missing `Media` element:

```diff
diff --git a/tools/wixl/builder.vala b/tools/wixl/builder.vala
index d2a9155..2b26139 100644
--- a/tools/wixl/builder.vala
+++ b/tools/wixl/builder.vala
@@ -372,6 +372,15 @@ namespace Wixl {
         private void build_cabinet () throws GLib.Error {
             var sequence = 0;
 
+            var disks = new GenericSet<string> (str_hash, str_equal);
+            foreach (var m in medias)
+                disks.add (m.Id);
+            foreach (var rec in db.table_file.records) {
+                var f = rec.get_data<WixFile> ("wixfile");
+                if (!disks.contains (f.DiskId))
+                    throw new Wixl.Error.FAILED ("file %s: no Media with the Id '%s'", f.Id, f.DiskId);
+            }
+
             foreach (var m in medias) {
                 var folder = new GCab.Folder (GCab.Compression.MSZIP);
 
@@ -1294,7 +1303,6 @@ namespace Wixl {
 
         public override void visit_file (WixFile file) throws GLib.Error {
             file.DiskId = file.DiskId ?? "1";
-            return_if_fail (file.DiskId == "1");
 
             // a File without an Id gets its file name, which may be taken
             if (!file_ids.add (file.Id))
```

The version of the result ends with `-dirty` because of the patch. If it does not fit to another revision, the script
prints a warning and goes on. That is fine if this revision has the feature itself.

### How to prevent it

- Repackage does not trust the version number. It builds a tiny installer with two cabinets and looks at the second one
  (`MsiTools.writesSeveralCabinets`). Without the feature, it rejects packages that do not fit into one cabinet.
- After each build it compares the number of files in the MSI, and in separate cabinets, with the expected one
  (`PackagingService.verify`), because `wixl` reports success even if files are missing.

## Copies without a name are left out

If a `CopyFile` element has no `DestinationName`, the copy should get the name of the original. `wixl` prints
`wixl_msi_table_duplicate_file_add: assertion 'DestName != NULL' failed` instead and leaves it out. Repackage always writes
the name.

`wixl` also does not schedule the actions for copies, so nothing would happen during the installation. They have to be in
the source:

```xml
<InstallExecuteSequence>
  <RemoveDuplicateFiles Sequence="3400"/>
  <DuplicateFiles Sequence="4210"/>
</InstallExecuteSequence>
```

## Environment variables stay after an uninstall

`wixl` 0.106.73 interprets the attribute `Permanent` of `Environment` the wrong way round. Variables with
`Permanent="no"`, which is also the default, stay after an uninstall.

In the MSI, a minus sign before the name marks variables that have to be removed. Repackage adds it after the build, and a
bundle contains the same commands:

```shell
msibuild setup.msi -q "UPDATE Environment SET Name='=-APP_HOME' WHERE Name='=APP_HOME'"    # for a user
msibuild setup.msi -q "UPDATE Environment SET Name='=-*APP_HOME' WHERE Name='=*APP_HOME'"  # for the machine
```

With a corrected `wixl` this changes nothing. Do not write `Permanent="yes"` instead: that has the opposite effect as soon
as `wixl` is updated. To check an MSI, run `msiinfo export setup.msi Environment`: each name has to start with `=-`.

## Custom actions cannot have a working directory

`wixl` does not support the attribute `Directory` of the element `CustomAction` (0.106.73 leaves out the whole action,
0.106.214 only the attribute). WiX creates an action of the type 34 from it: a command line and its working directory, which
the [executions after the installation](README.md#executions-after-the-installation) need.

Repackage uses the attribute `Property` instead, which results in the type 50. There, `INSTALLDIR` would have to contain the
path of a program, so such an action always fails. Only the number is different, and after `wixl` this command corrects it:

```shell
msibuild setup.msi -q "UPDATE CustomAction SET Type=1058 WHERE Action='Execution1'"
```

The number is the sum of 34, 1024 (runs in the installation script), 2048 in per-machine packages (as the user SYSTEM), and
64 if errors are ignored. The script of a bundle has the same commands.
