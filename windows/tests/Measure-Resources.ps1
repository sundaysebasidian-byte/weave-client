<#
.SYNOPSIS
Memory and CPU of an installed Weave (window, core and core service together) in the states people leave it in.
Only for a disposable CI runner: it connects, and in TUN mode it takes over the machine's routes.
Memory is the private working set, the figure Task Manager shows as "Memory".
#>
param(
    [Parameter(Mandatory)][string] $AppDirectory,
    [Parameter(Mandatory)][string] $Seeder,
    [Parameter(Mandatory)][string] $Label,
    [Parameter(Mandatory)][string] $OutputDirectory,
    [ValidateSet('proxy', 'tun')][string] $Takeover = 'proxy',
    [hashtable] $RuntimeSettings = @{},
    [switch] $Quick
)
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'Only for a disposable GitHub Windows runner.' }
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms, System.Drawing
New-Item -ItemType Directory -Force $OutputDirectory | Out-Null
$exe = Join-Path $AppDirectory 'Weave.Windows.exe'
$core = Join-Path $AppDirectory 'runtime\mihomo.exe'
$upstreamPort = 17890
$upstreamHome = Join-Path $env:RUNNER_TEMP ('upstream-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $upstreamHome | Out-Null
Set-Content (Join-Path $upstreamHome 'config.yaml') "mixed-port: $upstreamPort`nmode: direct`nlog-level: silent`nipv6: false"
$rows = [Collections.Generic.List[object]]::new()

function Members($gui) {
    $all = Get-CimInstance Win32_Process
    $ids = @{ $gui.Id = 'window' }
    foreach ($service in $all | Where-Object Name -eq 'Weave.Core.Service.exe') { $ids[[int]$service.ProcessId] = 'service' }
    foreach ($child in $all | Where-Object Name -eq 'mihomo.exe') {
        if ($ids.ContainsKey([int]$child.ParentProcessId)) { $ids[[int]$child.ProcessId] = 'core' }
    }
    return $ids
}

function Sample($gui, $state) {
    $ids = Members $gui
    $before = @{}
    foreach ($id in $ids.Keys) { $before[$id] = (Get-Process -Id $id).TotalProcessorTime.TotalMilliseconds }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $memory = @{}; $commit = @{}
    for ($i = 0; $i -lt 4; $i++) {
        Start-Sleep -Seconds $(if ($Quick) { 3 } else { 6 })
        foreach ($counter in Get-CimInstance Win32_PerfRawData_PerfProc_Process) {
            $id = [int]$counter.IDProcess
            if ($ids.ContainsKey($id)) {
                $role = $ids[$id]
                $memory["$role/$i"] += [double]$counter.WorkingSetPrivate
                $commit["$role/$i"] += [double]$counter.PrivateBytes
            }
        }
    }
    $elapsed = $clock.Elapsed.TotalMilliseconds
    $row = [ordered]@{ label = $Label; takeover = $Takeover; state = $state }
    foreach ($role in 'window', 'core', 'service') {
        $values = @(0..3 | ForEach-Object { $memory["$role/$_"] } | Where-Object { $_ } | Sort-Object)
        $bytes = @(0..3 | ForEach-Object { $commit["$role/$_"] } | Where-Object { $_ } | Sort-Object)
        $row["$role MB"] = if ($values.Count) { [Math]::Round($values[[int]($values.Count / 2)] / 1MB, 1) } else { 0 }
        $row["$role commit MB"] = if ($bytes.Count) { [Math]::Round($bytes[[int]($bytes.Count / 2)] / 1MB, 1) } else { 0 }
    }
    $row['total MB'] = [Math]::Round($row['window MB'] + $row['core MB'] + $row['service MB'], 1)
    $row['total commit MB'] = [Math]::Round($row['window commit MB'] + $row['core commit MB'] + $row['service commit MB'], 1)
    $cpu = 0.0
    foreach ($id in $ids.Keys) {
        $process = Get-Process -Id $id -ErrorAction SilentlyContinue
        if ($process) { $cpu += $process.TotalProcessorTime.TotalMilliseconds - $before[$id] }
    }
    $row['cpu % of one core'] = [Math]::Round(100 * $cpu / $elapsed, 1)
    $rows.Add([pscustomobject]$row)
    Write-Host (($row.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join '  ')
    $area = [Windows.Forms.SystemInformation]::VirtualScreen
    $bitmap = [Drawing.Bitmap]::new($area.Width, $area.Height)
    $graphics = [Drawing.Graphics]::FromImage($bitmap)
    try { $graphics.CopyFromScreen($area.Location, [Drawing.Point]::Empty, $area.Size); $bitmap.Save((Join-Path $OutputDirectory "$Label-$Takeover-$state.png")) }
    catch { Write-Host "no screenshot: $($_.Exception.Message)" }
    finally { $graphics.Dispose(); $bitmap.Dispose() }
}

function Select-Page($gui, $name) {
    $gui.Refresh()
    $window = [Windows.Automation.AutomationElement]::FromHandle($gui.MainWindowHandle)
    $item = $window.FindFirst([Windows.Automation.TreeScope]::Descendants,
        [Windows.Automation.PropertyCondition]::new([Windows.Automation.AutomationElement]::AutomationIdProperty, $name))
    if (-not $item) { throw "Navigation item $name not found." }
    $item.GetCurrentPattern([Windows.Automation.SelectionItemPattern]::Pattern).Select()
    Start-Sleep -Seconds 3
}

function Start-Weave($data, $arguments) {
    $env:WEAVE_DATA_ROOT = $data
    foreach ($key in $RuntimeSettings.Keys) { Set-Item "env:$key" $RuntimeSettings[$key] }
    try { return Start-Process -FilePath $exe -WorkingDirectory $AppDirectory -PassThru }
    finally {
        $env:WEAVE_DATA_ROOT = $null
        foreach ($key in $RuntimeSettings.Keys) { Remove-Item "env:$key" }
    }
}

function Stop-Weave($gui) {
    if ($gui -and -not $gui.HasExited) {
        $children = @((Members $gui).Keys | Where-Object { $_ -ne $gui.Id })
        $gui.Kill($true); $gui.WaitForExit(10000) | Out-Null
    }
    # The core service ends its core when the window that asked for it is gone.
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    while ((Get-Process mihomo -ErrorAction SilentlyContinue | Where-Object Id -ne $upstream.Id) -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 300 }
}

$upstream = Start-Process -FilePath $core -ArgumentList @('-d', "`"$upstreamHome`"", '-f', "`"$upstreamHome\config.yaml`"") -PassThru -WindowStyle Hidden
$gui = $null
try {
    foreach ($session in 'idle', 'connected') {
        $data = Join-Path $env:RUNNER_TEMP ("measure-" + [Guid]::NewGuid().ToString('N'))
        # TUN takes over the runner's own routes, so it only measures with direct routing.
        $mode = if ($Takeover -eq 'tun') { 2 } else { 0 }
        & $Seeder $data $upstreamPort $mode $Takeover $(if ($session -eq 'connected') { 'connect' } else { 'idle' })
        if ($LASTEXITCODE -ne 0) { throw 'Seeding failed.' }
        $gui = Start-Weave $data
        $deadline = [DateTime]::UtcNow.AddSeconds(60)
        do { Start-Sleep -Milliseconds 500; $gui.Refresh() } while (($gui.MainWindowHandle -eq 0) -and -not $gui.HasExited -and [DateTime]::UtcNow -lt $deadline)
        if ($gui.HasExited) { throw "Weave exited: $($gui.ExitCode)" }
        Start-Sleep -Seconds $(if ($Quick) { 10 } else { 25 })
        if ($session -eq 'connected' -and -not ((Members $gui).Values -contains 'core')) { throw 'The core did not start.' }
        Sample $gui "$session-home"
        Select-Page $gui 'Nav1'
        Sample $gui "$session-nodes"
        foreach ($page in 'Nav2', 'Nav3', 'Nav4', 'Nav5', 'Nav0') { Select-Page $gui $page }
        Sample $gui "$session-home-after-all-pages"
        $gui.Refresh()
        if (-not $gui.CloseMainWindow()) { throw 'Close was refused.' }
        Start-Sleep -Seconds $(if ($Quick) { 10 } else { 30 })
        if ($gui.HasExited) { throw 'Closing the window ended Weave.' }
        Sample $gui "$session-tray"
        # A second start shows the window of the first.
        $second = Start-Weave $data
        $second.WaitForExit(30000) | Out-Null
        Start-Sleep -Seconds 10
        Sample $gui "$session-reopened"
        Stop-Weave $gui
    }
}
finally {
    Stop-Weave $gui
    if (-not $upstream.HasExited) { $upstream.Kill() }
    $rows | Export-Csv (Join-Path $OutputDirectory "$Label-$Takeover.csv") -NoTypeInformation -Encoding utf8
    $rows | Format-Table label, state, 'window MB', 'core MB', 'service MB', 'total MB', 'total commit MB', 'cpu % of one core' -AutoSize | Out-String -Width 200 | Write-Host
}
