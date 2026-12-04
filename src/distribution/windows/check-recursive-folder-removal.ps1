# Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
# SPDX-License-Identifier: GPL-3.0-or-later
#
# The jpackage MSIs of launchers up to 0.14.43 delete INSTALLDIR recursively when
# uninstalled, which an upgrade also does to the previous version. That removes everything
# a player put in the launcher's folder, including installed games. The WiX 7 MSI must
# never carry a recursive removal itself, and its DisableOldRecursiveRemoval custom action
# (MegaMekLauncher.wxs) must defuse the old one before RemoveExistingProducts runs it and
# stop setup if it cannot. This checks the built MSI read-only.
param([Parameter(Mandatory = $true)][string]$Msi)

$ErrorActionPreference = 'Stop'
$installer = New-Object -ComObject WindowsInstaller.Installer
$database = $installer.OpenDatabase($Msi, 0)
try {
    function Invoke-MsiQuery([string]$sql) {
        $view = $database.OpenView($sql)
        [void]$view.Execute($null)
        $rows = @()
        while ($record = $view.Fetch()) { $rows += , @($record.StringData(1), $record.IntegerData(2)) }
        [void]$view.Close()
        return , $rows
    }
    function Test-MsiTable([string]$table) {
        $view = $database.OpenView("SELECT ``Name`` FROM ``_Tables`` WHERE ``Name``='$table'")
        [void]$view.Execute($null)
        $found = $null -ne $view.Fetch()
        [void]$view.Close()
        return $found
    }
    function Get-ActionSequence([string]$action) {
        $rows = Invoke-MsiQuery "SELECT ``Action``, ``Sequence`` FROM ``InstallExecuteSequence`` WHERE ``Action``='$action'"
        if ($rows.Count -ne 1) { throw "InstallExecuteSequence has no single $action action." }
        return $rows[0][1]
    }

    foreach ($table in 'WixRemoveFolderEx', 'Wix4RemoveFolderEx') {
        if (Test-MsiTable $table) { throw "$Msi has a $table table: setup must never remove a folder recursively." }
    }

    $disable = Get-ActionSequence 'DisableOldRecursiveRemoval'
    $removal = Get-ActionSequence 'RemoveExistingProducts'
    if ($disable -ge $removal) {
        throw "DisableOldRecursiveRemoval ($disable) must run before RemoveExistingProducts ($removal)."
    }
    # msidbCustomActionTypeContinue (0x40) would let the old uninstall run after a failure.
    $type = (Invoke-MsiQuery "SELECT ``Action``, ``Type`` FROM ``CustomAction`` WHERE ``Action``='DisableOldRecursiveRemoval'")
    if ($type.Count -ne 1 -or ($type[0][1] -band 0x40) -ne 0) {
        throw 'DisableOldRecursiveRemoval must stop setup when it fails.'
    }
    Write-Output ("No recursive folder removal; DisableOldRecursiveRemoval runs at " +
        "$disable, before RemoveExistingProducts ($removal).")
} finally {
    [void][Runtime.InteropServices.Marshal]::ReleaseComObject($database)
}
