param([Parameter(Mandatory)][string] $ReleasedInstaller)
$ErrorActionPreference = 'Stop'
# A released version waiting in the notification area must not make the new installer fail.
if ($env:WEAVE_ISOLATED_INSTALLER_TEST -ne '1' -or $env:GITHUB_ACTIONS -ne 'true') {
    throw 'Upgrade acceptance requires a disposable GitHub Windows runner.'
}
$root = Split-Path $PSScriptRoot -Parent
$install = Join-Path $env:ProgramFiles 'Weave'
$results = Join-Path $root 'artifacts\installer-tests'
New-Item -ItemType Directory -Force $results | Out-Null
if ((Test-Path $install) -or (Get-Service WeaveCore -ErrorAction SilentlyContinue)) {
    throw 'Existing installation/service must not be changed by upgrade acceptance.'
}
$packages = @(Get-ChildItem (Join-Path $root 'artifacts\installer') -Filter '*-Setup.exe')
if ($packages.Count -ne 1) { throw 'Expected exactly one new installer.' }
$released = (Resolve-Path -LiteralPath $ReleasedInstaller).Path

function Invoke-Setup($file, $name) {
    $log = Join-Path $results "upgrade-from-release-$name.log"
    $process = Start-Process -FilePath $file -PassThru -WorkingDirectory (Split-Path $file -Parent) `
        -ArgumentList @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/SP-', "/LOG=`"$log`"")
    $null = $process.Handle
    if (-not $process.WaitForExit(240000)) { $process.Kill($true); throw "$name setup timed out." }
    if ($process.ExitCode -ne 0) { Get-Content $log -Tail 70; throw "$name setup failed: $($process.ExitCode)" }
}
function Service-Image { (Get-CimInstance Win32_Service -Filter "Name='WeaveCore'").PathName }

$gui = $null
$data = Join-Path $results ('upgrade-from-release-user-' + [Guid]::NewGuid().ToString('N'))
try {
    Invoke-Setup $released 'previous'
    $previous = Service-Image
    $executable = Join-Path (Split-Path (Split-Path $previous.Trim('"') -Parent) -Parent) 'Weave.Windows.exe'
    New-Item -ItemType Directory $data | Out-Null
    $env:WEAVE_DATA_ROOT = $data
    $env:WEAVE_UI_CAPTURE = Join-Path $data 'released.png'
    $gui = Start-Process -FilePath $executable -WorkingDirectory (Split-Path $executable -Parent) -PassThru
    $null = $gui.Handle
    $env:WEAVE_DATA_ROOT = $null
    $env:WEAVE_UI_CAPTURE = $null
    $ready = Join-Path $data 'released.png.ready'
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    while (-not (Test-Path $ready) -and -not $gui.HasExited -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if ($gui.HasExited -or -not (Test-Path $ready)) { throw 'The released app did not start.' }
    $gui.Refresh()
    if (-not $gui.CloseMainWindow()) { throw 'The released app rejected the close request.' }
    # Without this the runner has no notification area and the run would prove nothing.
    if ($gui.WaitForExit(5000)) { throw 'The released app did not stay in the notification area.' }

    Invoke-Setup $packages[0].FullName 'new'
    if (-not $gui.WaitForExit(10000)) { throw 'The released app is still running after the upgrade.' }
    if ($gui.ExitCode -ne 0) { throw "The released app did not exit normally: $($gui.ExitCode)" }
    if ((Service-Image) -eq $previous) { throw 'The upgrade did not activate the new version.' }

    Invoke-Setup (Join-Path $install 'unins000.exe') 'uninstall'
    # Retained versions belong to this test; the following acceptance needs an unused folder.
    Move-Item $install (Join-Path $env:ProgramFiles ('Weave-upgraded-' + [Guid]::NewGuid().ToString('N')))
    'PASS: a released tray app exited normally and the new installer upgraded it.' |
        Set-Content (Join-Path $results 'upgrade-from-release.txt')
    Get-Content (Join-Path $results 'upgrade-from-release.txt')
}
finally {
    $env:WEAVE_DATA_ROOT = $null
    $env:WEAVE_UI_CAPTURE = $null
    if ($gui -and -not $gui.HasExited) { $gui.Kill($true); $gui.WaitForExit(10000) | Out-Null }
}
