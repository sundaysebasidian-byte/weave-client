param([Parameter(Mandatory)][string] $ReleasedInstaller, [switch] $MeasureResources)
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

$seed = $null
$measureDir=Join-Path $results 'paired-resources'
if($MeasureResources) {
    $seedDir=Join-Path $env:RUNNER_TEMP ('weave-measure-seed-'+[Guid]::NewGuid().ToString('N'))
    dotnet publish (Join-Path $root 'tests\Weave.MeasureSeed\Weave.MeasureSeed.csproj') -c Release -r win-x64 --self-contained false -o $seedDir
    if($LASTEXITCODE -ne 0){throw 'Paired measurement seeder build failed.'}
    $seed=Join-Path $seedDir 'Weave.MeasureSeed.exe'
    if(-not(Test-Path -LiteralPath $seed)){throw 'Missing paired measurement seeder.'}
}
function Measure-Installed($version, $image) {
    $appDir=Split-Path (Split-Path $image.Trim('"') -Parent) -Parent
    $exe=Join-PATH $appDir 'Weave.Windows.exe'
    $actual=(Get-Item -LiteralPath $exe).VersionInfo.ProductVersion.Split('+')[0]
    if($actual -notin @($version,"${version}.0")){throw "Wrong measured version: $actual"}
    & (Join-Path $PSScriptRoot 'Measure-Resources.ps1') -AppDirectory $appDir -Seeder $seed -Label $version -OutputDirectory $measureDir -Takeover proxy -Quick
}
$gui = $null
$data = Join-Path $results ('upgrade-from-release-user-' + [Guid]::NewGuid().ToString('N'))
try {
    Invoke-Setup $released 'previous'
    $previous = Service-Image
    if($MeasureResources){Measure-Installed '0.5.14' $previous}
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
    $newImage=Service-Image
    if ($newImage -eq $previous) { throw 'The upgrade did not activate the new version.' }
    if($MeasureResources) {
        Measure-Installed '0.5.15' $newImage
        $older=@(Import-Csv (Join-Path $measureDir '0.5.14-proxy.csv'))
        $newer=@(Import-Csv (Join-Path $measureDir '0.5.15-proxy.csv'))
        $states=@('idle-home','idle-nodes','idle-home-after-all-pages','idle-tray','idle-reopened','connected-home','connected-nodes','connected-home-after-all-pages','connected-tray','connected-reopened')
        if($older.Count -ne 10 -or $newer.Count -ne 10){throw 'Paired measurement row count incomplete.'}
        $comparison=foreach($state in $states) {
            $o=@($older|Where-Object state -eq $state);$n=@($newer|Where-Object state -eq $state)
            if($o.Count -ne 1 -or $n.Count -ne 1 -or [double]$o[0].'total MB' -le 0 -or [double]$n[0].'total MB' -le 0){throw 'Invalid paired measurement row.'}
            [pscustomobject]@{state=$state;oldMB=[double]$o[0].'total MB';newMB=[double]$n[0].'total MB';oldCommitMB=[double]$o[0].'total commit MB';newCommitMB=[double]$n[0].'total commit MB';oldCpu=[double]$o[0].'cpu % of one core';newCpu=[double]$n[0].'cpu % of one core'}
        }
        $comparison | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $measureDir 'comparison.json')
    }

    $appDir=Split-Path (Split-Path $newImage.Trim('"') -Parent) -Parent
    $exe=Join-Path $appDir 'Weave.Windows.exe'
    $shipping=(git rev-parse HEAD^)
    if ((Split-Path $appDir -Leaf) -cnotmatch ('^'+$shipping+'-[0-9a-f]{16}$') -or (Get-Service WeaveCore).Status -ne 'Running') {throw 'Wrong installed build or service'}
    $guiSHA=(Get-FileHash -LiteralPath $exe).Hash.ToLowerInvariant()
    Write-Host "Installed GUI SHA256 $guiSHA"
    [ordered]@{product=$shipping;guiSHA256=$guiSHA;service='Running'} | ConvertTo-Json | Set-Content (Join-Path $root 'artifacts/signed-install.json')
    & (Join-Path $PSScriptRoot 'SignedUpgrade052QA/Invoke-FirstLaunchDogfood013.ps1') -AppDirectory $appDir -OutputDirectory (Join-Path $root 'artifacts/signed-upgrade-dogfood') -ExpectedShipping $shipping
    dotnet run --project windows/tests/Weave.BrowserPathProbe -c Release -- (Join-Path $appDir 'runtime/mihomo.exe') (Join-Path $root 'artifacts/browser-acceptance')
    if ($LASTEXITCODE) { throw 'Installed core browser check failed' }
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
