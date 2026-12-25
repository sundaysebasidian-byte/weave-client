param([Parameter(Mandatory)][string] $Compiler, [Parameter(Mandatory)][string] $BuildId, [switch] $CrossVersion)
$ErrorActionPreference = 'Stop'
if ($env:WEAVE_ISOLATED_INSTALLER_TEST -ne '1' -or $env:GITHUB_ACTIONS -ne 'true') {
    throw 'Installer acceptance requires a disposable GitHub Windows runner.'
}

if ($CrossVersion) {
    if ($env:RUNNER_OS -cne 'Windows' -or $env:RUNNER_ENVIRONMENT -cne 'github-hosted' -or
        $env:GITHUB_EVENT_NAME -cne 'pull_request' -or $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or
        $BuildId -cnotmatch '^[a-f0-9]{40}$' -or $BuildId -cne $env:GITHUB_SHA) {
        throw 'The cross-version installer fixture requires the project disposable GitHub-hosted PR Windows runner.'
    }
    $event = Get-Content -LiteralPath $env:GITHUB_EVENT_PATH -Raw | ConvertFrom-Json
    if ($event.repository.private -ne $false -or $event.pull_request.head.repo.full_name -cne $env:GITHUB_REPOSITORY -or
        $event.pull_request.base.repo.full_name -cne $env:GITHUB_REPOSITORY -or
        (Test-Path -LiteralPath (Join-Path $env:LOCALAPPDATA 'Weave')) -or
        (Test-Path -LiteralPath 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\{C6EC73B9-A01E-493F-A9E3-BC1747C219F1}_is1')) {
        throw 'The cross-version installer fixture requires an owned public PR and no prior app data or registration.'
    }
    . (Join-Path $PSScriptRoot 'Test-CrossVersionInstallerFixture.ps1')
}
$root = Split-Path $PSScriptRoot -Parent
$install = Join-Path $env:ProgramFiles 'Weave'
$results = Join-Path $root 'artifacts\installer-tests'
New-Item -ItemType Directory -Force $results | Out-Null
if ((Test-Path $install) -or (Get-Service WeaveCore -ErrorAction SilentlyContinue)) {
    throw 'Existing installation/service must not be changed by installer acceptance.'
}
$packages = @(Get-ChildItem (Join-Path $root 'artifacts\installer') -Filter '*-Setup.exe')
if ($packages.Count -ne 1) { throw 'Expected exactly one production installer.' }
$package = $packages[0].FullName
$sc = Join-Path $env:windir 'System32\sc.exe'
$steps = [Collections.Generic.List[object]]::new()
$gui = $null
$guiLauncher = $null
$ordinarySentinel = $null
$ordinarySentinelHash = $null
$testUser = $null
$sentinel = Join-Path $env:LOCALAPPDATA 'Weave\installer-acceptance.txt'
if (Test-Path $sentinel) { throw 'Existing user-data sentinel must not be overwritten.' }
New-Item -ItemType Directory -Force (Split-Path $sentinel -Parent) | Out-Null
[IO.File]::WriteAllText($sentinel, [Guid]::NewGuid().ToString())
$sentinelHash = (Get-FileHash $sentinel -Algorithm SHA256).Hash
function Invoke-Setup($file, $name, [bool] $success = $true, [switch] $SilentUpdateMode, [int] $RequiredExitCode = -1) {
    $log = Join-Path $results "$name.log"
    $args = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/SP-', "/LOG=`"$log`"")
    if ($SilentUpdateMode) { $args += '/WEAVEUPDATE' }
    $process = Start-Process -FilePath $file -ArgumentList $args -PassThru -WorkingDirectory (Split-Path $file -Parent)
    try {
        if (-not $process.WaitForExit(240000)) {
            $steps.Add(@{ name = $name; timedOut = $true; pid = $process.Id })
            $process.Kill($true)
            if (-not $process.WaitForExit(10000)) { throw "$name setup exit is unconfirmed; files retained." }
            throw "$name setup timed out; recovery files retained."
        }
        $process.Refresh()
        if ($SilentUpdateMode -and (Select-String -LiteralPath $log -SimpleMatch 'Weave update relaunch requested' -Quiet)) {
            throw 'Silent or failed update attempted an interactive relaunch.'
        }
        $steps.Add(@{ name = $name; exitCode = $process.ExitCode; expectedSuccess = $success })
        if ($RequiredExitCode -ge 0 -and $process.ExitCode -ne $RequiredExitCode) {
            throw "$name returned $($process.ExitCode); expected exact exit $RequiredExitCode."
        }
        if (($process.ExitCode -eq 0) -ne $success) { Get-Content $log -Tail 70; throw "$name returned unexpected exit code $($process.ExitCode)" }
    } finally { $process.Dispose() }
}
function Service-Image {
    $service = Get-CimInstance Win32_Service -Filter "Name='WeaveCore'"
    if (-not $service -or $service.State -ne 'Running' -or $service.StartName -ne 'LocalSystem') { throw 'Installed service is not running as LocalSystem.' }
    $prefix = [Regex]::Escape((Join-Path $install 'versions') + '\')
    if ($service.PathName -notmatch ('^"' + $prefix + '[0-9a-f]{40}-[0-9a-f]{16}\\service\\Weave.Core.Service.exe"$')) { throw 'Unexpected installed service image.' }
    return $service.PathName
}
function Assert-UserData {
    if ((Get-FileHash $sentinel -Algorithm SHA256).Hash -ne $sentinelHash) { throw 'Setup changed user data.' }
    if ($ordinarySentinel -and (Get-FileHash $ordinarySentinel -Algorithm SHA256).Hash -ne $ordinarySentinelHash) {
        throw 'Setup changed the ordinary GUI account data.'
    }
}
function Shortcut-Hashes([string] $image) {
    $guiPath = Join-Path (Split-Path (Split-Path $image.Trim('"') -Parent) -Parent) 'Weave.Windows.exe'
    $paths = @((Join-Path ([Environment]::GetFolderPath('CommonPrograms')) 'Weave\Weave.lnk'),
        (Join-Path ([Environment]::GetFolderPath('CommonDesktopDirectory')) 'Weave.lnk'))
    $shell = New-Object -ComObject WScript.Shell
    try {
        foreach ($path in $paths) {
            if (-not (Test-Path $path)) { throw "Installed shortcut is missing: $path" }
            $link = $shell.CreateShortcut($path)
            try {
                if ($link.TargetPath -ne $guiPath -or $link.Arguments) { throw 'Installed shortcut targets a different version.' }
                Get-FileHash $path -Algorithm SHA256
            } finally { [Runtime.InteropServices.Marshal]::FinalReleaseComObject($link) | Out-Null }
        }
    } finally { [Runtime.InteropServices.Marshal]::FinalReleaseComObject($shell) | Out-Null }
}
function Invoke-Sc([string[]] $Arguments) {
    & $sc @Arguments
    if ($LASTEXITCODE -ne 0) { throw "SCM test operation failed: $LASTEXITCODE" }
}
try {
    # A planted writable directory must be rejected, not repaired or executed.
    New-Item -ItemType Directory $install | Out-Null
    $acl = Get-Acl $install
    $users = [Security.Principal.SecurityIdentifier]::new('S-1-5-32-545')
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($users, 'Modify', 'ContainerInherit,ObjectInherit', 'None', 'Allow'))
    Set-Acl $install $acl
    [IO.File]::WriteAllText((Join-Path $install 'unknown.txt'), 'retained planted-directory fixture')
    Invoke-Setup $package 'reject-writable-root' $false
    if (Get-Service WeaveCore -ErrorAction SilentlyContinue) { throw 'Unsafe installation created a service.' }
    if (@(Get-ChildItem $install).Count -ne 1) { throw 'Unsafe installation modified the planted directory.' }
    $retained = Join-Path $env:ProgramFiles ('Weave-rejected-' + [Guid]::NewGuid().ToString('N'))
    Move-Item $install $retained
    $steps.Add(@{ retainedRejectedDirectory = $retained })
    $junctionTarget = Join-Path $env:ProgramFiles ('Weave-junction-target-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory $junctionTarget | Out-Null
    $junctionMarker = Join-Path $junctionTarget 'untouched.txt'
    [IO.File]::WriteAllText($junctionMarker, 'junction target must remain untouched')
    $junctionHash = (Get-FileHash $junctionMarker -Algorithm SHA256).Hash
    New-Item -ItemType Junction -Path $install -Target $junctionTarget | Out-Null
    Invoke-Setup $package 'reject-junction-root' $false
    if ((Get-FileHash $junctionMarker -Algorithm SHA256).Hash -ne $junctionHash -or @(Get-ChildItem $junctionTarget).Count -ne 1) {
        throw 'Setup traversed or changed a rejected junction.'
    }
    $junctionBackup = Join-Path $env:ProgramFiles ('Weave-rejected-junction-' + [Guid]::NewGuid().ToString('N'))
    [IO.Directory]::Move($install, $junctionBackup)
    $steps.Add(@{ retainedJunction = $junctionBackup; target = $junctionTarget })

    $username = 'WeaveInstall' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
    $password = ConvertTo-SecureString ('Weave!' + [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))) -AsPlainText -Force
    $testUser = New-LocalUser -Name $username -Password $password -AccountNeverExpires -PasswordNeverExpires -Description 'Disposable Weave installer acceptance'
    Add-LocalGroupMember -SID $users -Member $testUser
    $credential = [PSCredential]::new("$env:COMPUTERNAME\$username", $password)
    $resultsAcl = Get-Acl $results
    $resultsAcl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($testUser.Sid, 'Modify', 'ContainerInherit,ObjectInherit', 'None', 'Allow'))
    Set-Acl $results $resultsAcl
    if ($CrossVersion) {
        & $Compiler "/DBuildId=$BuildId" '/DSyntheticServiceFailure=1' (Join-Path $root 'installer.iss')
        if ($LASTEXITCODE -ne 0) { throw 'Failure fixture installer compilation failed.' }
        $fixture = Join-Path $root 'artifacts\installer\Weave-Windows-synthetic-failure-test.exe'
        Invoke-CrossVersionInstallerFixture -SuiteRoot $root -InstallRoot $install -ResultsRoot $results -Candidate $package -FixtureFailure $fixture -Commit $BuildId
    } else {
        Invoke-Setup $package 'install'
    }
    $first = Service-Image
    $null = Shortcut-Hashes $first
    $firstRelease = Split-Path (Split-Path $first.Trim('"') -Parent) -Parent
    $firstGui = Join-Path $firstRelease 'Weave.Windows.exe'
    $firstHashes = @(Get-ChildItem $firstRelease -File -Recurse | ForEach-Object { Get-FileHash $_.FullName -Algorithm SHA256 })
    Assert-UserData
    $uninstaller = Join-Path $install 'unins000.exe'
    if (-not (Test-Path $uninstaller)) { throw 'Machine uninstaller is missing.' }
    $versionDir = Join-Path $install 'versions'
    $beforeMaintenanceVersions = [string[]]@(Get-ChildItem -LiteralPath $versionDir -Directory | Sort-Object Name | ForEach-Object Name)
    if ($beforeMaintenanceVersions.Count -eq 0 -or (-not $CrossVersion -and $beforeMaintenanceVersions.Count -ne 1)) {
        throw 'Unexpected version inventory before maintenance exclusion check.'
    }
    $created = $false
    $maintenance = [Threading.Mutex]::new($false, 'Global\WeaveMachineSetup', [ref] $created)
    try {
        if (-not $created) { throw 'Another maintenance process owns the test installation.' }
        Invoke-Setup $package 'reject-concurrent-install' $false
        Invoke-Setup $uninstaller 'reject-concurrent-uninstall' $false
        $afterMaintenanceVersions = [string[]]@(Get-ChildItem -LiteralPath $versionDir -Directory | Sort-Object Name | ForEach-Object Name)
        if ((Service-Image) -ne $first -or (Test-Path (Join-Path $install 'setup-pending.txt')) -or
            [string]::Join('|', $beforeMaintenanceVersions) -cne [string]::Join('|', $afterMaintenanceVersions)) {
            throw 'Concurrent maintenance changed the installed service or staged a transaction.'
        }
        Assert-UserData
    } finally { $maintenance.Dispose() }
    $env:WEAVE_UI_CAPTURE = Join-Path $results 'installed-gui.png'
    $env:WEAVE_STARTUP_DIAGNOSTIC = Join-Path $results 'installed-gui-error.txt'
    # With alternate credentials, PowerShell discards Environment overrides when UseNewEnvironment is set.
    # Set capture variables inside the new user's environment, before starting the actual GUI.
    $guiState = Join-Path $results 'ordinary-user-gui.json'
    $guiLauncher = Start-Process (Join-Path $PSHOME 'pwsh.exe') -Credential $credential -LoadUserProfile -UseNewEnvironment -PassThru `
        -WorkingDirectory $firstRelease -ArgumentList @('-NoProfile', '-NonInteractive', '-File', "`"$(Join-Path $PSScriptRoot 'Start-InstalledGui.ps1')`"", `
        '-GuiPath', "`"$firstGui`"", '-CapturePath', "`"$env:WEAVE_UI_CAPTURE`"", '-DiagnosticPath', "`"$env:WEAVE_STARTUP_DIAGNOSTIC`"", `
        '-StatePath', "`"$guiState`"", '-ExpectedSid', $testUser.Sid.Value) `
        -RedirectStandardOutput (Join-Path $results 'gui-launcher.out.txt') -RedirectStandardError (Join-Path $results 'gui-launcher.err.txt')
    $deadline = (Get-Date).AddSeconds(25)
    while (-not $gui -or -not (Test-Path ($env:WEAVE_UI_CAPTURE + '.ready'))) {
        if (-not $gui -and (Test-Path $guiState)) {
            $state = Get-Content $guiState -Raw | ConvertFrom-Json
            if ($state.sid -ne $testUser.Sid.Value) { throw 'GUI launcher used another account.' }
            $gui = Get-Process -Id $state.pid
            if ($gui.MainModule.FileName -ne $firstGui) { throw 'GUI launcher returned another executable.' }
        }
        if ($guiLauncher.HasExited -or ($gui -and $gui.HasExited) -or (Get-Date) -ge $deadline) { throw 'Installed ordinary GUI failed to render.' }
        Start-Sleep -Milliseconds 100
    }
    if (-not $gui) { throw 'Rendered GUI process ownership was not recorded.' }
    $profile = Get-CimInstance Win32_UserProfile -Filter "SID='$($testUser.Sid.Value)'"
    if (-not $profile -or -not (Test-Path (Join-Path $profile.LocalPath 'AppData\Local\Weave\desktop-instance.lock'))) {
        throw 'Installed GUI did not use the ordinary account profile.'
    }
    $ordinarySentinel = Join-Path $profile.LocalPath 'AppData\Local\Weave\installer-acceptance.txt'
    if ($state.sentinelPath -ne $ordinarySentinel) { throw 'GUI data fixture was written to another profile.' }
    $ordinarySentinelHash = $state.sentinelHash
    Assert-UserData
    $steps.Add(@{ name = 'ordinary-user-gui'; sid = $testUser.Sid.Value; profile = $profile.LocalPath; rendered = $true })
    $desktopLink = Join-Path ([Environment]::GetFolderPath('CommonDesktopDirectory')) 'Weave.lnk'
    $linkAcl = Get-Acl $desktopLink
    foreach ($sid in @('S-1-5-32-545', 'S-1-5-11')) {
        $linkAcl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
            [Security.Principal.SecurityIdentifier]::new($sid), 'Modify', 'Allow'))
    }
    Set-Acl $desktopLink $linkAcl
    $oldService = Get-CimInstance Win32_Service -Filter "Name='WeaveCore'"
    if ($oldService.State -ne 'Running') { throw 'Upgrade fixture requires the preceding running service.' }
    & (Join-Path $PSScriptRoot 'Set-RestrictedServiceProcess.ps1') -ServiceProcessId $oldService.ProcessId |
        Tee-Object (Join-Path $results 'restricted-service-process.txt')
    Invoke-Setup $package 'upgrade-writable-shortcut-restricted-running-service' -SilentUpdateMode
    if (Test-Path (Join-Path $install 'setup-pending.txt')) { throw 'Upgrade left recovery pending.' }
    $second = Service-Image
    $secondShortcuts = @(Shortcut-Hashes $second)
    $relaunchId = Split-Path (Split-Path (Split-Path $second.Trim('"') -Parent) -Parent) -Leaf
    $denialLog = Join-Path $results 'elevated-update-relaunch-denied.log'
    $denial = Start-Process -FilePath (Join-Path $install 'setup\Weave.Setup.exe') -ArgumentList @('relaunch', ('"' + $install + '"'), $relaunchId) -RedirectStandardError $denialLog -Wait -PassThru
    try { if ($denial.ExitCode -eq 0 -or (Get-Content -Raw $denialLog) -notlike '*Will not relaunch Weave under an elevated token*') {
        throw 'Relaunch must fail before opening the GUI when the installer has no unelevated caller.'
    } } finally { $denial.Dispose() }
    $steps.Add(@{ name = 'elevated-update-relaunch-denied'; expectedFailure = $true })
    if ($first -eq $second) { throw 'Upgrade did not stage a distinct version.' }
    if (-not $gui.WaitForExit(10000)) { throw 'Upgrade left the previous GUI running.' }
    if (-not $guiLauncher.WaitForExit(10000)) { throw 'Ordinary-user GUI launcher did not exit.' }
    foreach ($entry in $firstHashes) {
        if ((Get-FileHash $entry.Path -Algorithm SHA256).Hash -ne $entry.Hash) { throw 'Upgrade overwrote the rollback version.' }
    }
    Assert-UserData
    $gui.Dispose(); $gui = $null
    $guiLauncher.Dispose(); $guiLauncher = $null

    if (-not $CrossVersion) {
        & $Compiler "/DBuildId=$BuildId" '/DSyntheticServiceFailure=1' (Join-Path $root 'installer.iss')
        if ($LASTEXITCODE -ne 0) { throw 'Failure fixture installer compilation failed.' }
    }
    Invoke-Setup (Join-Path $root 'artifacts\installer\Weave-Windows-synthetic-failure-test.exe') 'activation-failure' $false -SilentUpdateMode
    if ((Service-Image) -ne $second) { throw 'Failed activation did not restore the preceding service.' }
    $restoredShortcuts = @(Shortcut-Hashes $second)
    for ($i = 0; $i -lt $secondShortcuts.Count; $i++) {
        if ($secondShortcuts[$i].Hash -ne $restoredShortcuts[$i].Hash) { throw 'Failed activation changed a preceding shortcut.' }
    }
    if (Test-Path (Join-Path $install 'setup-pending.txt')) { throw 'Failed activation left unresolved recovery state.' }
    Assert-UserData

    # Reproduce rollback after activation with a process DACL that denies administrator synchronization.
    $rollbackId = $BuildId + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 16)
    $helper = Join-Path $install 'setup\Weave.Setup.exe'
    & $helper begin $install $rollbackId
    if ($LASTEXITCODE -ne 0) { throw 'Restricted rollback fixture could not begin.' }
    $rollbackRelease = Join-Path $install "versions\$rollbackId"
    Copy-Item (Join-Path (Split-Path (Split-Path $second.Trim('"') -Parent) -Parent) '*') $rollbackRelease -Recurse
    & $helper activate $install $rollbackId
    if ($LASTEXITCODE -ne 0) { throw 'Restricted rollback fixture could not activate.' }
    $active = Get-CimInstance Win32_Service -Filter "Name='WeaveCore'"
    & (Join-Path $PSScriptRoot 'Set-RestrictedServiceProcess.ps1') -ServiceProcessId $active.ProcessId |
        Tee-Object (Join-Path $results 'restricted-rollback-process.txt')
    & $helper rollback $install $rollbackId
    if ($LASTEXITCODE -ne 0 -or (Service-Image) -ne $second -or (Test-Path (Join-Path $install 'setup-pending.txt'))) {
        throw 'Restricted-process rollback did not restore the preceding running service.'
    }
    $null = Shortcut-Hashes $second
    $steps.Add(@{ name = 'restricted-process-activation-rollback'; recovered = $true })

    # An interrupted upgrade must be recoverable, while damaged evidence must block further writes.
    $preceding = $second
    $precedingRelease = Split-Path (Split-Path $preceding.Trim('"') -Parent) -Parent
    $precedingHashes = @(Get-ChildItem $precedingRelease -File -Recurse | ForEach-Object { Get-FileHash $_.FullName -Algorithm SHA256 })
    $interruptedId = $BuildId + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 16)
    & (Join-Path $install 'setup\Weave.Setup.exe') begin $install $interruptedId
    if ($LASTEXITCODE -ne 0) { throw 'Interrupted-upgrade fixture could not prepare a transaction.' }
    $pending = Join-Path $install 'setup-pending.txt'
    $pendingBytes = [IO.File]::ReadAllBytes($pending)
    $pendingHash = (Get-FileHash $pending -Algorithm SHA256).Hash
    $stopped = Get-CimInstance Win32_Service -Filter "Name='WeaveCore'"
    if ($stopped.State -ne 'Stopped' -or $stopped.PathName -ne $preceding) { throw 'Prepared upgrade did not retain the preceding service configuration.' }
    [IO.File]::WriteAllText($pending, 'synthetic damaged recovery fixture')
    $damagedHash = (Get-FileHash $pending -Algorithm SHA256).Hash
    Copy-Item $pending (Join-Path $results 'damaged-recovery-fixture.txt')
    Invoke-Setup $package 'reject-damaged-recovery' $false
    $unchanged = Get-CimInstance Win32_Service -Filter "Name='WeaveCore'"
    if ((Get-FileHash $pending -Algorithm SHA256).Hash -ne $damagedHash -or
        $unchanged.State -ne 'Stopped' -or $unchanged.PathName -ne $preceding) {
        throw 'Setup changed damaged recovery evidence or the preceding service.'
    }
    # Restore only this test's exact captured bytes; the product never repairs a damaged record.
    [IO.File]::WriteAllBytes($pending, $pendingBytes)
    if ((Get-FileHash $pending -Algorithm SHA256).Hash -ne $pendingHash) { throw 'The test recovery snapshot was not restored exactly.' }
    Invoke-Setup $package 'recover-interrupted-upgrade'
    $second = Service-Image
    if ($second -eq $preceding -or (Test-Path $pending)) { throw 'Interrupted upgrade was not recovered before the new release committed.' }
    $null = Shortcut-Hashes $second
    foreach ($entry in $precedingHashes) {
        if ((Get-FileHash $entry.Path -Algorithm SHA256).Hash -ne $entry.Hash) { throw 'Recovery changed the preceding release.' }
    }
    Assert-UserData

    $unknown = Join-Path $install 'keep-unknown.txt'
    [IO.File]::WriteAllText($unknown, 'unknown application-root file must survive uninstall')
    $unknownHash = (Get-FileHash $unknown -Algorithm SHA256).Hash
    Stop-Service WeaveCore
    (Get-Service WeaveCore).WaitForStatus('Stopped', [TimeSpan]::FromSeconds(30))
    # A foreign service path must prevent uninstall from removing any binaries.
    Invoke-Sc @('config', 'WeaveCore', 'binPath=', '"C:\Windows\System32\notepad.exe"')
    Invoke-Setup $uninstaller 'reject-foreign-service' $false
    if ((Get-CimInstance Win32_Service -Filter "Name='WeaveCore'").PathName -ne '"C:\Windows\System32\notepad.exe"') { throw 'Uninstall changed a foreign service.' }
    if (-not (Test-Path $firstGui)) { throw 'Rejected uninstall removed application files.' }
    Invoke-Sc @('config', 'WeaveCore', 'binPath=', $second)
    Start-Service WeaveCore
    (Get-Service WeaveCore).WaitForStatus('Running', [TimeSpan]::FromSeconds(30))
    Invoke-Setup $uninstaller 'uninstall' $true
    if (Get-Service WeaveCore -ErrorAction SilentlyContinue) { throw 'Uninstall left the registered service.' }
    if ((Get-FileHash $unknown -Algorithm SHA256).Hash -ne $unknownHash) { throw 'Uninstall removed unknown files.' }
    Assert-UserData
    'Protected installation, maintenance exclusion, ordinary-user GUI/data, upgrade, activation rollback, interrupted-upgrade recovery, damaged-journal rejection, foreign-service rejection and uninstall/data preservation passed.' | Set-Content (Join-Path $results 'acceptance.txt')
}
finally {
    @{ sourceCommit = (git rev-parse HEAD); install = $install; userSentinel = $sentinel; sentinelHash = $sentinelHash; ordinaryUserSentinel = $ordinarySentinel; ordinaryUserSentinelHash = $ordinarySentinelHash; steps = $steps; filesRetained = $true } |
        ConvertTo-Json -Depth 6 | Set-Content (Join-Path $results 'manifest.json')
    if ($gui) {
        $gui.Refresh()
        if (-not $gui.HasExited) {
            $gui.CloseMainWindow() | Out-Null
            if (-not $gui.WaitForExit(10000)) { $gui.Kill($true); $gui.WaitForExit(10000) | Out-Null }
        }
        $gui.Dispose()
    }
    if ($guiLauncher) {
        if (-not $guiLauncher.WaitForExit(10000)) { $guiLauncher.Kill($true); $guiLauncher.WaitForExit(10000) | Out-Null }
        $guiLauncher.Dispose()
    }
    if ($testUser -and (Get-LocalUser $testUser.Name).Sid.Value -eq $testUser.Sid.Value) {
        Remove-LocalUser -SID $testUser.Sid
    }
    # Do not sweep versions, recovery records, unknown files or another service after a failure.
    # The disposable runner retains them for its own teardown and artifact inspection.
}
