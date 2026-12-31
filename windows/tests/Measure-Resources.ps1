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
$handles = @{}
$registryPath = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings'
$proxyNames = @('ProxyEnable','ProxyServer','ProxyOverride','AutoConfigURL')
function Proxy-State {
    $key=Get-Item -LiteralPath $registryPath
    return @($proxyNames | ForEach-Object {
        if($key.GetValueNames() -contains $_) { [pscustomobject]@{name=$_;kind=[string]$key.GetValueKind($_);value=$key.GetValue($_,$null,[Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)} }
        else { [pscustomobject]@{name=$_;kind='absent';value=$null} }
    }) | ConvertTo-Json -Compress
}
$originalProxy = Proxy-State
if (-not ('WeavePerf.Window' -as [type])) {
    Add-Type -Namespace WeavePerf -Name Window -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll", CharSet=System.Runtime.InteropServices.CharSet.Unicode)] public static extern uint RegisterWindowMessage(string name);
[System.Runtime.InteropServices.DllImport("user32.dll", SetLastError=true)] public static extern uint GetWindowThreadProcessId(System.IntPtr handle,out uint processId);
[System.Runtime.InteropServices.DllImport("user32.dll", SetLastError=true)] public static extern bool PostMessage(System.IntPtr handle,uint message,System.IntPtr w,System.IntPtr l);
'@
}

function Members($gui) {
    $all = Get-CimInstance Win32_Process
    $ids = @{ $gui.Id = 'window' }
    $service=Get-CimInstance Win32_Service -Filter "Name='WeaveCore'"
    $expected=Join-Path $AppDirectory 'service\Weave.Core.Service.exe'
    if (-not $service -or $service.State -ne 'Running' -or $service.ProcessId -le 0 -or
        $service.PathName.Trim('"') -ne $expected) { throw 'Measurement service identity drifted.' }
    $ids[[int]$service.ProcessId]='service'
    foreach ($child in $all | Where-Object Name -eq 'mihomo.exe') {
        if ($ids.ContainsKey([int]$child.ParentProcessId)) { $ids[[int]$child.ProcessId] = 'core' }
    }
    return $ids
}

function Sample($gui, $state) {
    $ids = Members $gui
    if ($state.StartsWith('connected-') -and -not ($ids.Values -contains 'core')) { throw 'Connected measurement lost its actual core.' }
    if ($state.StartsWith('idle-') -and ($ids.Values -contains 'core')) { throw 'Idle measurement has an unexpected core.' }
    $before = @{}
    foreach ($id in $ids.Keys) { $before[$id] = (Get-Process -Id $id).TotalProcessorTime.TotalMilliseconds }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $memory = @{}; $commit = @{}
    for ($i = 0; $i -lt 4; $i++) {
        Start-Sleep -Seconds $(if ($Quick) { 3 } else { 6 })
        $sampled = [Collections.Generic.HashSet[int]]::new()
        foreach ($counter in Get-CimInstance Win32_PerfRawData_PerfProc_Process) {
            $id = [int]$counter.IDProcess
            if ($ids.ContainsKey($id)) {
                [void]$sampled.Add($id)
                $role = $ids[$id]
                $memory["$role/$i"] += [double]$counter.WorkingSetPrivate
                $commit["$role/$i"] += [double]$counter.PrivateBytes
            }
        }
        if ($sampled.Count -ne $ids.Count) { throw 'A measured process disappeared during sampling.' }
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
        if (-not $process) { throw 'A measured process exited before CPU readback.' }
        $cpu += $process.TotalProcessorTime.TotalMilliseconds - $before[$id]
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
        $handle=$handles[$gui.Id]; [uint32]$owner=0
        $message=[WeavePerf.Window]::RegisterWindowMessage('Weave.QuitForMaintenance.v1')
        $matches=$handle -and [WeavePerf.Window]::GetWindowThreadProcessId($handle,[ref]$owner) -ne 0 -and $owner -eq $gui.Id
        if (-not $matches -or $message -eq 0 -or
            -not [WeavePerf.Window]::PostMessage($handle,$message,[IntPtr]::Zero,[IntPtr]::Zero) -or
            -not $gui.WaitForExit(15000)) {
            # Only this disposable, owned PID may be forcibly retired after a
            # failed measurement. Never call a forced cleanup a good result.
            if(-not $gui.HasExited){$gui.Kill($true);$gui.WaitForExit(10000)|Out-Null}
            throw 'Normal measured GUI retirement failed.'
        }
        if($gui.ExitCode -ne 0){throw 'Measured GUI did not exit normally.'}
    }
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    while ((Get-Process mihomo -ErrorAction SilentlyContinue | Where-Object Id -ne $upstream.Id) -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 300 }
    if(Get-Process mihomo -ErrorAction SilentlyContinue | Where-Object Id -ne $upstream.Id){throw 'Measured core did not retire.'}
    if((Proxy-State) -ne $originalProxy){throw 'Normal measured GUI did not restore exact prior system proxy.'}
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
        if ($gui.HasExited -or $gui.MainWindowHandle -eq 0) { throw 'Weave did not render a window.' }
        $handles[$gui.Id]=$gui.MainWindowHandle
        if($session -eq 'connected' -and $Takeover -eq 'proxy'){
            $deadline=[DateTime]::UtcNow.AddSeconds(60)
            $ready=$false
            do {
                # This fixture's synthetic data directory only. Never print
                # configuration (it includes a controller secret even here).
                $configs=@(Get-ChildItem -LiteralPath (Join-Path $data 'runtime-sessions') -Directory -ErrorAction SilentlyContinue |
                    ForEach-Object { Join-Path $_.FullName 'config.yaml' } | Where-Object {Test-Path -LiteralPath $_})
                $settings=Get-ItemProperty -LiteralPath $registryPath
                foreach($config in $configs) {
                    $match=[regex]::Match([IO.File]::ReadAllText($config),'(?m)^mixed-port: (\d+)\s*$')
                    if ($match.Success -and $settings.ProxyEnable -eq 1 -and $settings.ProxyServer -eq ('127.0.0.1:'+$match.Groups[1].Value) -and
                        ((Members $gui).Values -contains 'core')) {$ready=$true;break}
                }
                if(-not $ready){Start-Sleep -Milliseconds 300}
            }while(-not $ready -and -not $gui.HasExited -and [DateTime]::UtcNow -lt $deadline)
            if(-not $ready){throw 'Measured connected session never acquired its exact owned Windows proxy/core.'}
        }
        Start-Sleep -Seconds $(if ($Quick) { 10 } else { 25 })
        if ($session -eq 'connected' -and -not ((Members $gui).Values -contains 'core')) { throw 'Measured connected session lost its core before sampling.' }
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
    try { Stop-Weave $gui }
    finally {
        if (-not $upstream.HasExited) { $upstream.Kill(); $upstream.WaitForExit(10000) | Out-Null }
        $rows | Export-Csv (Join-Path $OutputDirectory "$Label-$Takeover.csv") -NoTypeInformation -Encoding utf8
        $rows | Format-Table label, state, 'window MB', 'core MB', 'service MB', 'total MB', 'total commit MB', 'cpu % of one core' -AutoSize | Out-String -Width 200 | Write-Host
    }
}
