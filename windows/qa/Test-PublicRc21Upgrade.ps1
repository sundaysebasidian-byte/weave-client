#Requires -Version 7.4
[CmdletBinding(DefaultParameterSetName='Runner')]
param(
    [Parameter(Mandatory,ParameterSetName='Runner')][string] $Candidate,
    [Parameter(Mandatory,ParameterSetName='Runner')][string] $Evidence,
    [Parameter(Mandatory,ParameterSetName='User')][ValidateSet('Before','After')][string] $UserPhase,
    [Parameter(Mandatory,ParameterSetName='User')][string] $Gui,
    [Parameter(Mandatory,ParameterSetName='User')][string] $Sid,
    [Parameter(Mandatory,ParameterSetName='User')][string] $PhaseEvidence
)
$ErrorActionPreference = 'Stop'
$fixture = [ordered]@{ 'language.txt'='zh-CN'; 'appearance.txt'='v2:2:dark'; 'upgrade-rc2-fixture.txt'='Weave RC2.1 migration fixture'; 'windows-update-preference'='0' }
function Quote([string] $value) {
    if ($value.Contains([char]34) -or $value.Contains([char]0)) { throw 'Invalid child process argument.' }
    return ([string][char]34 + $value + [char]34)
}

if ($PSCmdlet.ParameterSetName -eq 'User') {
    # This branch runs under a disposable ordinary account and never installs or changes host settings.
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [Security.Principal.WindowsPrincipal]::new($identity)
    if ($identity.User.Value -cne $Sid -or $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'GUI did not use the expected non-administrator account.'
    }
    $appData = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Weave'
    $encoding = [Text.UTF8Encoding]::new($false)
    if ($UserPhase -ceq 'Before') { New-Item -ItemType Directory -Path $appData | Out-Null }
    foreach ($item in $fixture.GetEnumerator()) {
        $path = Join-Path $appData $item.Key
        if ($UserPhase -ceq 'Before') {
            $file = [IO.File]::Open($path,[IO.FileMode]::CreateNew)
            try { $file.Write($encoding.GetBytes($item.Value)) } finally { $file.Dispose() }
        }
        if (-not (Test-Path -LiteralPath $path -PathType Leaf) -or
            -not [string]::Equals([IO.File]::ReadAllText($path),$item.Value,[StringComparison]::Ordinal)) {
            throw 'A saved profile fixture is absent or has changed.'
        }
    }
    # No profile redirection, mock subscriptions, theme overrides or connections.
    if ($env:WEAVE_DATA_ROOT -or (Get-ChildItem Env:WEAVE_PREVIEW* -ErrorAction SilentlyContinue)) { throw 'Expected an unredirected, non-preview Weave profile.' }
    if (-not (Test-Path -LiteralPath $Gui -PathType Leaf) -or -not (Test-Path -LiteralPath $PhaseEvidence -PathType Container)) { throw 'Missing ordinary GUI fixture input.' }
    $env:WEAVE_UI_CAPTURE = Join-Path $PhaseEvidence "$UserPhase.png"
    $env:WEAVE_STARTUP_DIAGNOSTIC = Join-Path $PhaseEvidence "$UserPhase.startup.txt"
    $child = Start-Process -FilePath $Gui -WorkingDirectory (Split-Path $Gui -Parent) -PassThru
    try {
        $pending = Join-Path $PhaseEvidence "$UserPhase.state.pending"
        @{ pid=$child.Id; sid=$identity.User.Value; profile=$appData; gui=$Gui } | ConvertTo-Json | Set-Content -LiteralPath $pending
        [IO.File]::Move($pending,(Join-Path $PhaseEvidence "$UserPhase.state.json"))
        $child.WaitForExit()
        exit $child.ExitCode
    } finally {
        if (-not $child.HasExited) { $child.Kill(); $child.WaitForExit(5000) | Out-Null }
        $child.Dispose()
    }
}

if (-not $IsWindows -or $env:GITHUB_ACTIONS -cne 'true' -or $env:RUNNER_ENVIRONMENT -cne 'github-hosted' -or
    $env:WEAVE_ISOLATED_INSTALLER_TEST -cne '1' -or $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client') {
    throw 'Run only in this repository on a disposable GitHub-hosted Windows runner with explicit opt-in.'
}
$install = Join-Path $env:ProgramFiles 'Weave'
$desktopLink = Join-Path ([Environment]::GetFolderPath('CommonDesktopDirectory')) 'Weave.lnk'
$startMenuLink = Join-Path (Join-Path ([Environment]::GetFolderPath('CommonPrograms')) 'Weave') 'Weave.lnk'
foreach ($path in @($install,$desktopLink,$startMenuLink)) {
    if (Test-Path -LiteralPath $path) { throw 'Expected a clean Windows runner with no Weave installation or shortcuts.' }
}
if (Get-Service -Name WeaveCore -ErrorAction SilentlyContinue) { throw 'Do not reuse an installed Weave service.' }
$separator = [IO.Path]::DirectorySeparatorChar
$runnerRoot = [IO.Path]::GetFullPath($env:RUNNER_TEMP)
if ($runnerRoot -ceq [IO.Path]::GetPathRoot($runnerRoot)) { throw 'Expected a dedicated GitHub runner temporary directory.' }
$runnerTemp = $runnerRoot.TrimEnd($separator) + $separator
$Evidence = [IO.Path]::GetFullPath($Evidence)
if (-not $Evidence.StartsWith($runnerTemp,[StringComparison]::OrdinalIgnoreCase)) { throw 'Evidence must be in RUNNER_TEMP.' }
New-Item -ItemType Directory -Path $Evidence | Out-Null

$oldName = 'Weave-Windows-0.5.0-rc2-6b9495f5-x64-Setup.exe'
$oldSha = 'ee64749598be0d3d04176e8833cfb1c879e30a977d3a633ee847128d1d143b0c'
# This exact unsigned CI output is the verified input to the locally signed promotion candidate.
$CandidateSha256 = '225374c7d4fda3d5afddb70f7c66f5811bf505f3384139a0078b9381e2559298'
$old = Join-Path $Evidence $oldName
$Candidate = (Get-Item -LiteralPath $Candidate).FullName
function Assert-Asset([string] $path,[string] $name,[string] $sha) {
    $asset = Get-Item -LiteralPath $path
    if ($asset.Name -cne $name -or $asset.Attributes.HasFlag([IO.FileAttributes]::ReparsePoint) -or
        (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() -cne $sha.ToLowerInvariant() -or
        (Get-AuthenticodeSignature -LiteralPath $path).Status -ne 'NotSigned') {
        throw 'Unexpected candidate; use only the pinned public RC or the reviewed unsigned CI output.'
    }
}
Assert-Asset $Candidate 'Weave-Windows-0.5.1-x64-Setup.exe' $CandidateSha256
$url = "https://github.com/sundaysebasidian-byte/weave-client/releases/download/windows-v0.5.0-rc2.1/$oldName"
Invoke-WebRequest -Uri $url -OutFile $old -MaximumRedirection 3 -TimeoutSec 180
if ((Get-Item -LiteralPath $old).Length -ne 105416083) { throw 'Public RC asset size mismatched.' }
Assert-Asset $old $oldName $oldSha

function Run-Setup([string] $path,[string] $phase) {
    $log = Join-Path $Evidence "$phase.setup.log"
    $p = Start-Process -FilePath $path -WorkingDirectory (Split-Path $path -Parent) -PassThru -ArgumentList @(
        '/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART','/SP-',('/LOG='+(Quote $log)))
    try {
        if (-not $p.WaitForExit(240000)) {
            $p.Kill()
            $p.WaitForExit(10000) | Out-Null
            throw "$phase installer did not complete. Preserve runner evidence."
        }
        if ($p.ExitCode -ne 0) { throw "$phase installer failed: $($p.ExitCode)." }
    } finally { $p.Dispose() }
}
function Get-ActiveWeave([version] $expected) {
    $service = Get-CimInstance Win32_Service -Filter "Name='WeaveCore'"
    if (-not $service -or $service.State -cne 'Running' -or $service.StartName -cne 'LocalSystem') {
        throw 'Expected a running Weave core service.'
    }
    $prefix = [regex]::Escape(([IO.Path]::GetFullPath((Join-Path $install 'versions')) + $separator))
    $suffix = [regex]::Escape(([string]$separator + (Join-Path 'service' 'Weave.Core.Service.exe')))
    $quotedImage = Quote ($prefix + '[0-9a-f]{40}-[0-9a-f]{16}' + $suffix)
    if ($service.PathName -notmatch ('\A' + $quotedImage + '\z')) { throw 'Service is outside the official versioned directory.' }
    $image = $service.PathName.Substring(1,$service.PathName.Length-2)
    if (-not (Test-Path -LiteralPath $image -PathType Leaf)) { throw 'Installed service executable is missing.' }
    $app = Join-Path (Split-Path (Split-Path $image -Parent) -Parent) 'Weave.Windows.exe'
    if ([version]([Diagnostics.FileVersionInfo]::GetVersionInfo($app).FileVersion) -ne $expected) {
        throw 'The installer did not activate the expected application version.'
    }
    $shell = New-Object -ComObject WScript.Shell
    try {
        foreach ($path in @($desktopLink,$startMenuLink)) {
            if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw 'Expected installed shortcut missing.' }
            $link = $shell.CreateShortcut($path)
            try { if ($link.TargetPath -ine $app -or $link.Arguments) { throw 'Installed shortcut points at the wrong application.' } }
            finally { [Runtime.InteropServices.Marshal]::FinalReleaseComObject($link) | Out-Null }
        }
    } finally { [Runtime.InteropServices.Marshal]::FinalReleaseComObject($shell) | Out-Null }
    return @{ Gui=$app; Image=$image; Version=$expected.ToString(); GuiSha=(Get-FileHash -LiteralPath $app).Hash }
}
$key = 'qa-public-rc2-' + [Guid]::NewGuid().ToString('N').Substring(0,8)
$password = ConvertTo-SecureString ('Weave!' + [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))) -AsPlainText -Force
$user = New-LocalUser -Name $key -Password $password -AccountNeverExpires -PasswordNeverExpires -Description 'Disposable public Weave upgrade fixture'
$usersSid = [Security.Principal.SecurityIdentifier]::new('S-1-5-32-545')
if (-not (Get-LocalGroupMember -SID $usersSid | Where-Object { $_.SID.Value -eq $user.Sid.Value })) { Add-LocalGroupMember -SID $usersSid -Member $user }
$credential = [PSCredential]::new(($env:COMPUTERNAME + [char]92 + $key),$password)
$phaseRecords = [Collections.Generic.List[object]]::new()

function Start-OrdinaryGui($active,[string] $phase) {
    $dir = Join-Path $Evidence $phase
    New-Item -ItemType Directory -Path $dir | Out-Null
    $acl = Get-Acl -LiteralPath $dir
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($user.Sid,'Modify','ContainerInherit,ObjectInherit','None','Allow'))
    Set-Acl -LiteralPath $dir -AclObject $acl
    $launch = Start-Process -FilePath (Join-Path $PSHOME 'pwsh.exe') -Credential $credential -LoadUserProfile -UseNewEnvironment -PassThru -WorkingDirectory (Split-Path $active.Gui -Parent) -ArgumentList @(
        '-NoProfile','-NonInteractive','-File',(Quote $PSCommandPath),'-UserPhase',$phase,'-Gui',(Quote $active.Gui),'-Sid',$user.Sid.Value,'-PhaseEvidence',(Quote $dir)) -RedirectStandardOutput (Join-Path $dir "$phase.launcher.out.txt") -RedirectStandardError (Join-Path $dir "$phase.launcher.err.txt")
    $entry = @{ Launcher=$launch; Gui=$null; State=$null; Screenshot=$null; Settings=$null }
    $phaseRecords.Add($entry)
    $stateFile = Join-Path $dir "$phase.state.json"
    $image = Join-Path $dir "$phase.png"
    $deadline = (Get-Date).AddSeconds(40)
    do {
        if ($launch.HasExited) { throw "$phase ordinary launcher exited before rendering." }
        if (-not $entry.Gui -and (Test-Path -LiteralPath $stateFile)) {
            $state = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
            $childId = [uint32]$state.pid
            if ($childId -eq 0 -or $state.sid -cne $user.Sid.Value) { throw 'Invalid GUI child identity record.' }
            $observed = Get-CimInstance Win32_Process -Filter "ProcessId=$childId"
            if (-not $observed -or $observed.ParentProcessId -ne $launch.Id -or $observed.ExecutablePath -ine $active.Gui) {
                throw 'GUI did not descend from the expected ordinary launcher or executable.'
            }
            $owner = Invoke-CimMethod -InputObject $observed -MethodName GetOwnerSid
            if ($owner.ReturnValue -ne 0 -or $owner.Sid -cne $user.Sid.Value) { throw 'GUI OS process owner SID did not match.' }
            $proc = Get-Process -Id $childId
            try {
                $null = $proc.Handle # Preserve process identity until cleanup; do not act on a reused PID.
                if ($proc.HasExited -or $proc.MainModule.FileName -ine $active.Gui) { throw 'The verified GUI changed or exited.' }
            } catch { $proc.Dispose(); throw }
            $entry.Gui = $proc
            $entry.State = $state
        }
        if ($entry.Gui -and (Test-Path -LiteralPath ($image+'.ready')) -and (Test-Path -LiteralPath $image)) { break }
        Start-Sleep -Milliseconds 150
    } while ((Get-Date) -lt $deadline)
    if (-not $entry.Gui -or -not (Test-Path -LiteralPath ($image+'.ready')) -or -not (Test-Path -LiteralPath $image)) { throw "$phase ordinary GUI did not render." }
    $state = $entry.State
    $profile = Get-CimInstance Win32_UserProfile -Filter "SID='$($user.Sid.Value)'"
    if (-not $profile) { throw 'The temporary account did not acquire a local Windows profile.' }
    $expectedProfile = Join-Path (Join-Path (Join-Path $profile.LocalPath 'AppData') 'Local') 'Weave'
    if ($state.profile -ine $expectedProfile -or -not (Test-Path -LiteralPath (Join-Path $expectedProfile 'desktop-instance.lock'))) {
        throw 'Wrong installed GUI profile.'
    }
    $entry.Settings = [ordered]@{}
    foreach ($file in $fixture.Keys) { $entry.Settings[$file] = (Get-FileHash -LiteralPath (Join-Path $state.profile $file)).Hash }
    $entry.Screenshot = (Get-FileHash -LiteralPath $image).Hash
    return $entry
}

try {
    Run-Setup $old 'public-rc2.1-install'
    $before = Get-ActiveWeave ([version]'0.5.0.0')
    $ordinaryBefore = Start-OrdinaryGui $before 'Before'
    Assert-Asset $Candidate 'Weave-Windows-0.5.1-x64-Setup.exe' $CandidateSha256
    Run-Setup $Candidate 'manual-override-upgrade'
    if (-not $ordinaryBefore.Gui.WaitForExit(10000)) { throw 'Upgrade did not retire the old GUI.' }
    if (Test-Path -LiteralPath (Join-Path $install 'setup-pending.txt')) { throw 'Upgrade left a pending transaction.' }
    $after = Get-ActiveWeave ([version]'0.5.1.0')
    if ($before.Image -ieq $after.Image -or (Get-FileHash -LiteralPath $before.Gui).Hash -cne $before.GuiSha) { throw 'Upgrade lost the old rollback executable or retained the old service.' }
    $ordinaryAfter = Start-OrdinaryGui $after 'After'
    if ($ordinaryBefore.State.profile -ine $ordinaryAfter.State.profile) { throw 'Upgrade did not reopen the same ordinary profile.' }
    foreach ($key in $fixture.Keys) { if ($ordinaryBefore.Settings[$key] -cne $ordinaryAfter.Settings[$key]) { throw "Upgrade changed $key." } }
    @{
        Result='Passed'; Mode='Manual upgrade, unsigned isolated QA payload only'; Head=$env:GITHUB_SHA;
        OldInstallerSha256=$oldSha; CandidateInstallerSha256=$CandidateSha256.ToLowerInvariant();
        Previous=$before; Active=$after; OrdinarySid=$user.Sid.Value; PreservedSettingsHashes=$ordinaryAfter.Settings;
        BeforeScreenshotSha256=$ordinaryBefore.Screenshot; AfterScreenshotSha256=$ordinaryAfter.Screenshot
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $Evidence 'public-rc2.1-upgrade.json')
} finally {
    foreach ($record in $phaseRecords) {
        if ($record.Gui) {
            if (-not $record.Gui.HasExited) {
                $record.Gui.CloseMainWindow() | Out-Null
                if (-not $record.Gui.WaitForExit(1500)) { $record.Gui.Kill(); $record.Gui.WaitForExit(5000) | Out-Null }
            }
            $record.Gui.Dispose()
        }
        if (-not $record.Launcher.WaitForExit(3000)) { $record.Launcher.Kill(); $record.Launcher.WaitForExit(10000) | Out-Null }
        $record.Launcher.Dispose()
    }
    # Preserve the versioned installation and synthetic profile for disposal with the hosted runner.
}
