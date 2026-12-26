# Known problems of msitools

Repackage works around these bugs of `wixl`. The versions are those of `wixl --version`.

| Problem | Affected | Fixed upstream |
|---|---|---|
| [OK in the folder dialog does nothing](#ok-in-the-folder-dialog-does-nothing) | 0.106.214 (first version with these dialogs that was tested) | not in `c3a27719` of 2026-12-26 |
| [Environment variables stay after an uninstall](#environment-variables-stay-after-an-uninstall) | 0.106.73 | yes, commit `28ad4bc` |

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

- The tests of Repackage do the same check for the dialogs with and without a license and folder selection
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
