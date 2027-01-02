param([Parameter(Mandatory)][string] $AppPath, [Parameter(Mandatory)][string] $OutputDirectory)
$ErrorActionPreference = 'Stop'
$AppPath = (Resolve-Path -LiteralPath $AppPath).Path
New-Item -ItemType Directory -Force $OutputDirectory | Out-Null
$OutputDirectory = (Resolve-Path -LiteralPath $OutputDirectory).Path
$data = Join-Path $OutputDirectory ('user-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $data | Out-Null
Set-Content -LiteralPath (Join-Path $data 'close-behavior.txt') -Value 'exit'
[IO.File]::WriteAllText((Join-Path $data 'appearance.txt'), 'v3:0:light', [Text.UTF8Encoding]::new($false))
$names = @('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_UI_SELF_TEST','WEAVE_APPEARANCE_UPDATE_SELF_TEST')
$saved = @{}
foreach ($name in $names) { $saved[$name] = [Environment]::GetEnvironmentVariable($name) }
$process = $null
try {
    $env:WEAVE_DATA_ROOT = $data
    $env:WEAVE_UI_CAPTURE = Join-Path $OutputDirectory 'interaction.png'
    $env:WEAVE_STARTUP_DIAGNOSTIC = Join-Path $data 'startup.txt'
    $env:WEAVE_UI_SELF_TEST = '1'
    if ($env:GITHUB_ACTIONS -eq 'true') { $env:WEAVE_APPEARANCE_UPDATE_SELF_TEST = '1' }
    $process = if ($env:GITHUB_ACTIONS -eq 'true') {
        Start-Process -FilePath $AppPath -WorkingDirectory (Split-Path $AppPath -Parent) -PassThru
    } else {
        Start-Process -FilePath $AppPath -WorkingDirectory (Split-Path $AppPath -Parent) -WindowStyle Hidden -PassThru
    }
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    while (-not (Test-Path ($env:WEAVE_UI_CAPTURE + '.ready')) -and -not $process.HasExited -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if ($process.HasExited -or -not (Test-Path ($env:WEAVE_UI_CAPTURE + '.ready'))) { throw 'Interaction startup did not complete' }
    Add-Type -AssemblyName UIAutomationClient
    $process.Refresh()
    $window = [System.Windows.Automation.AutomationElement]::FromHandle($process.MainWindowHandle)
    foreach ($id in @('Nav1','Nav2','Nav4','Nav5','Nav3','Nav0')) {
        $condition = [System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::AutomationIdProperty, $id)
        $element = $window.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $condition)
        if (-not $element -or -not $element.Current.IsEnabled) { throw "Navigation unavailable: $id" }
        $selection = [System.Windows.Automation.SelectionItemPattern]$element.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern)
        $selection.Select()
        if (-not $selection.Current.IsSelected) { throw "Navigation did not select: $id" }
    }
    if ($env:GITHUB_ACTIONS -eq 'true') {
        foreach ($name in @('.theme-recovery.json','.theme-before.png','.theme-dark.png','.theme-light.png','.theme-retry.json','.update-recovery.json')) {
            if (-not (Test-Path ($env:WEAVE_UI_CAPTURE + $name))) { throw "Missing actual scoped recovery proof $name" }
        }
        $theme = Get-Content ($env:WEAVE_UI_CAPTURE + '.theme-recovery.json') -Raw | ConvertFrom-Json
        $update = Get-Content ($env:WEAVE_UI_CAPTURE + '.update-recovery.json') -Raw | ConvertFrom-Json
        $retry = Get-Content ($env:WEAVE_UI_CAPTURE + '.theme-retry.json') -Raw | ConvertFrom-Json
        if ($retry.HResult -cnotin @(-2147024891,-2147024864,-2147024863) -or $retry.share -cne 'ReadWrite, Delete' -or
            $retry.retained -cne 'v3:0:dark' -or $retry.visibleModeBeforeRelease -cne 'Light' -or
            $retry.themeBeforeRelease -cne 'Light' -or $retry.attempts -lt 3 -or $retry.failures -ne 0 -or $retry.final -cne 'v3:0:light') {
            throw 'Native actual same-share latest preference retry HOLD'
        }
        if ($theme.uiThread -eq $theme.writerThread -or $theme.writes -ne 2 -or $theme.final -ne 'v3:0:light' -or
            -not $update.blockedLive -or -not $update.processExited -or -not $update.blockedMachine -or -not $update.cleared -or
            -not $update.released -or -not $update.stageRemoved -or $update.installerRequiresExitAfter -or
            -not $update.activeInspectable -or -not $update.retainedInspectable -or -not $update.machineInspectable -or
            -not $update.restartBlocked -or -not $update.unknownInspectable -or -not $update.idleNoClaim) { throw 'Native recovery proof HOLD' }
    }
    # The user's binary switch now has a native Toggle peer, not a stateless
    # Invoke. Record every actual transition even if the following one fails.
    $condition = [System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::AutomationIdProperty, 'ThemeToggleButton')
    # WinUI can temporarily retire the accessibility peer while a theme is
    # re-applied. Reacquire only the exact owned native peer; never retry input.
    function Read-ThemePeer {
        $process.Refresh()
        if ($process.HasExited) { throw 'Native theme app exited' }
        $hwnd = $process.MainWindowHandle
        if ($hwnd -eq [IntPtr]::Zero) { throw 'Native theme peer wait: main-hwnd' }
        $root = [System.Windows.Automation.AutomationElement]::FromHandle($hwnd)
        if (-not $root) { throw 'Native theme peer wait: root-missing' }
        if ($root.Current.ProcessId -ne $process.Id) { throw 'Native theme root owner mismatch' }
        $matches = $root.FindAll([System.Windows.Automation.TreeScope]::Descendants, $condition)
        if (-not $matches -or $matches.Count -eq 0) { throw 'Native theme peer wait: id-missing' }
        $live = @()
        foreach ($candidate in $matches) {
            if ($candidate.Current.ProcessId -ne $process.Id) { throw 'Native theme peer owner mismatch' }
            if ($candidate.Current.IsEnabled -and -not $candidate.Current.IsOffscreen) { $live += $candidate }
        }
        if ($live.Count -eq 0) { throw 'Native theme peer wait: not-visible-enabled' }
        if ($live.Count -ne 1) { throw 'Native theme peer ambiguity' }
        $element = $live[0]
        $raw = $null
        if (-not $element.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern, [ref]$raw)) { throw 'Native theme peer wait: toggle-pattern' }
        $pattern = [System.Windows.Automation.TogglePattern]$raw
        $state = $pattern.Current.ToggleState.ToString()
        if ($state -cnotin @('Off','On')) { throw 'Native theme peer non-binary state' }
        return @{ element=$element; pattern=$pattern; state=$state }
    }
    function Get-ThemePeerWaitKind {
        param($errorRecord)
        $exception = $errorRecord.Exception
        while ($null -ne $exception) {
            $message = $exception.Message
            foreach ($kind in @('main-hwnd','root-missing','id-missing','not-visible-enabled','toggle-pattern')) {
                if ($message -ceq "Native theme peer wait: $kind") { return $kind }
            }
            if ($exception -is [System.Windows.Automation.ElementNotAvailableException]) { return 'element-retired' }
            $exception = $exception.InnerException
        }
        return $null
    }
    function Wait-ThemePeerBeforeInput {
        param([Collections.IDictionary]$row)
        $ready = [Diagnostics.Stopwatch]::StartNew()
        do {
            try {
                $peer = Read-ThemePeer
                $row.preActionReadyMs = $ready.Elapsed.TotalMilliseconds
                return $peer
            } catch {
                $kind = Get-ThemePeerWaitKind $_
                if (-not $kind) { throw }
                $row.preActionProbeErrors++
                $row.preActionLastReason = $kind
            }
            Start-Sleep -Milliseconds 20
        } while ($ready.ElapsedMilliseconds -lt 6000)
        throw "Exact native theme button unavailable before action $($row.index): $($row.preActionLastReason)"
    }
    function Read-Appearance {
        try {
            $fs = [IO.File]::Open((Join-Path $data 'appearance.txt'), 'Open', 'Read', ([IO.FileShare]::ReadWrite -bor [IO.FileShare]::Delete))
            try { $reader = [IO.StreamReader]::new($fs); try { return $reader.ReadToEnd() } finally { $reader.Dispose() } } finally { $fs.Dispose() }
        } catch [IO.IOException] { return '' }
    }
    $physical = $env:GITHUB_ACTIONS -eq 'true'
    if ($physical) {
        Add-Type @'
using System;
using System.Runtime.InteropServices;
using System.Threading;
public static class WeaveThemeOwnedInput {
    [StructLayout(LayoutKind.Sequential)] public struct Point { public int X, Y; }
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] static extern IntPtr WindowFromPoint(Point pt);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [DllImport("user32.dll")] public static extern bool GetCursorPos(out Point p);
    [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
    // Windows cascades a new window; on the 768 px runner screen its lower edge, and the rail's switch, can start off screen.
    public static void MoveToOrigin(IntPtr owner) {
        if (!SetWindowPos(owner,IntPtr.Zero,0,0,0,0,0x0015)) throw new InvalidOperationException("Physical test window could not be moved on screen.");
        Thread.Sleep(300);
    }
    [DllImport("user32.dll")] static extern void mouse_event(uint flags, uint dx, uint dy, uint data, UIntPtr extra);
    public static void Click(IntPtr owner, uint pid, Point point) {
        if (GetWindowThreadProcessId(owner, out uint ownerPid)==0 || ownerPid!=pid)
            throw new InvalidOperationException("Physical test window owner mismatch.");
        if (GetForegroundWindow()!=owner) SetForegroundWindow(owner);
        if (GetForegroundWindow()!=owner || GetWindowThreadProcessId(WindowFromPoint(point), out uint hitPid)==0 || hitPid!=pid)
            throw new InvalidOperationException("Physical test foreground/hit is not the exact owned process.");
        // An off-screen target is silently clamped to the screen edge, and the click then lands elsewhere.
        if (!SetCursorPos(point.X,point.Y) || !GetCursorPos(out Point placed) || placed.X!=point.X || placed.Y!=point.Y || GetForegroundWindow()!=owner)
            throw new InvalidOperationException("Physical test pointer placement failed.");
        mouse_event(2,0,0,0,UIntPtr.Zero);
        Thread.Sleep(35);
        mouse_event(4,0,0,0,UIntPtr.Zero);
    }
}
'@
    }
    if ($physical) { [WeaveThemeOwnedInput]::MoveToOrigin($process.MainWindowHandle) }
    $rows = [Collections.Generic.List[object]]::new()
    $count = if ($physical) { 36 } else { 32 }
    $rowsPath=Join-Path $OutputDirectory 'actual-theme-toggle-input.json'
    try {
        for ($i=0; $i -lt $count; $i++) {
            $pre = if ($i % 2 -eq 0) { 'Off' } else { 'On' }
            $want = if ($pre -ceq 'Off') { 'On' } else { 'Off' }
            $expected = if ($want -ceq 'On') { 'v3:0:dark' } else { 'v3:0:light' }
            $inputKind = if ($i -lt 32) { 'UIA.Toggle' } else { 'physical-owned-click' }
            $row = [ordered]@{ index=$i; owner=$process.Id; input=$inputKind; pre=$null; expectedState=$want; expected=$expected; observedState=$null; actual=$null; preActionReadyMs=$null; preActionProbeErrors=0; preActionLastReason=$null; dispatchMs=$null; observedMs=$null; persistedMs=$null; peerProbeErrors=0; passed=$false }
            $rows.Add($row)
            $peer = Wait-ThemePeerBeforeInput $row
            $row.pre=$peer.state
            $row.observedState=$peer.state
            $row.actual=Read-Appearance
            if ($peer.state -cne $pre) { throw "Native theme action $i incorrect starting state" }
            $watch = [Diagnostics.Stopwatch]::StartNew()
            $point=$null
            $moved=$false
            try {
                if ($i -lt 32) { $peer.pattern.Toggle() }
                else {
                    $point=[WeaveThemeOwnedInput+Point]::new()
                    if (-not [WeaveThemeOwnedInput]::GetCursorPos([ref]$point)) { throw 'Physical cursor read failed' }
                    $rect=$peer.element.Current.BoundingRectangle
                    if ($rect.IsEmpty -or $rect.Width -le 0 -or $rect.Height -le 0) { throw 'Physical theme button bounds invalid' }
                    $target=[WeaveThemeOwnedInput+Point]::new();$target.X=[int][Math]::Round($rect.X+$rect.Width/2);$target.Y=[int][Math]::Round($rect.Y+$rect.Height/2)
                    $moved=$true
                    [WeaveThemeOwnedInput]::Click($process.MainWindowHandle,[uint32]$process.Id,$target)
                }
                $row.dispatchMs=$watch.Elapsed.TotalMilliseconds
                do {
                    if ($process.HasExited) { throw 'Theme action exited the app' }
                    $freshPeer = $false
                    try { $row.observedState=(Read-ThemePeer).state; $freshPeer=$true } catch {
                        if (-not (Get-ThemePeerWaitKind $_)) { throw }
                        $row.peerProbeErrors++
                    }
                    $row.actual=Read-Appearance
                    if ($freshPeer -and $null -eq $row.observedMs -and $row.observedState -ceq $want) { $row.observedMs=$watch.Elapsed.TotalMilliseconds }
                    if ($null -eq $row.persistedMs -and $row.actual -ceq $expected) { $row.persistedMs=$watch.Elapsed.TotalMilliseconds }
                    if ($freshPeer -and $row.actual -ceq $expected -and $row.observedState -ceq $want) { break }
                    Start-Sleep -Milliseconds 20
                } while ($watch.ElapsedMilliseconds -lt 6000)
                $row.passed=$freshPeer -and $row.actual -ceq $expected -and $row.observedState -ceq $want
            } finally { if ($moved) { [WeaveThemeOwnedInput]::SetCursorPos($point.X,$point.Y)|Out-Null } }
            if (-not $row.passed) { throw "Native theme action $i ($inputKind) did not reach $want / $expected; observed $($row.observedState) / $($row.actual)" }
        }
    } finally { $rows.ToArray() | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $rowsPath -Encoding utf8 }
    # Selecting through UI Automation works even where a pointer hits nothing, so every part of a theme's cell gets a real click.
    if ($physical) {
        $automation = [System.Windows.Automation.AutomationElement]
        $find = { param($from, $property, $value) $from.FindAll([System.Windows.Automation.TreeScope]::Descendants, [System.Windows.Automation.PropertyCondition]::new($property, $value)) }
        $settings = (& $find $window $automation::AutomationIdProperty 'Nav3')[0]
        ([System.Windows.Automation.SelectionItemPattern]$settings.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()
        Start-Sleep -Milliseconds 800
        $gallery = (& $find $window $automation::AutomationIdProperty 'ThemeGallery')[0]
        $before = [WeaveThemeOwnedInput+Point]::new()
        [WeaveThemeOwnedInput]::GetCursorPos([ref]$before) | Out-Null
        try {
            foreach ($try in @(
                @{ part='picture'; cell=1; x=0.5; y=0.35 }, @{ part='corner of the picture'; cell=2; x=0.9; y=0.15 },
                @{ part='gap beside the name'; cell=3; x=0.06; y=0.88 }, @{ part='name'; cell=0; x=0.5; y=0.88 })) {
                $cell = (& $find $gallery $automation::ControlTypeProperty ([System.Windows.Automation.ControlType]::ListItem))[$try.cell]
                ([System.Windows.Automation.ScrollItemPattern]$cell.GetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern)).ScrollIntoView()
                Start-Sleep -Milliseconds 400
                $rect = $cell.Current.BoundingRectangle
                $target = [WeaveThemeOwnedInput+Point]::new()
                $target.X = [int]($rect.X + $rect.Width * $try.x); $target.Y = [int]($rect.Y + $rect.Height * $try.y)
                [WeaveThemeOwnedInput]::Click($process.MainWindowHandle, [uint32]$process.Id, $target)
                $expected = "v3:$($try.cell):light"
                $deadline = [DateTime]::UtcNow.AddSeconds(6)
                while ((Read-Appearance) -cne $expected -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 50 }
                if ((Read-Appearance) -cne $expected) { throw "A click on the $($try.part) did not choose theme $($try.cell); saved: $(Read-Appearance)" }
            }
        } finally { [WeaveThemeOwnedInput]::SetCursorPos($before.X, $before.Y) | Out-Null }
        'PASS: a pointer chooses a theme anywhere in its cell.' | Tee-Object (Join-Path $OutputDirectory 'desktop-theme-gallery.txt')
    }
    if (-not $process.CloseMainWindow()) { throw 'Window rejected WM_CLOSE' }
    if (-not $process.WaitForExit(10000)) { throw 'Exit preference was ignored; the app remained in the tray' }
    if ($process.ExitCode -ne 0) { throw "Desktop exit failed: $($process.ExitCode)" }
    if (Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC) { throw 'Desktop wrote a startup failure diagnostic' }
    Get-Content ($env:WEAVE_UI_CAPTURE + '.interaction.txt')
    'PASS: UI Automation navigated all six pages; saved close-to-exit preference exits cleanly.' | Tee-Object (Join-Path $OutputDirectory 'desktop-interaction.txt')

    # A setting is on disk shortly after it changes, and the end of the Windows session closes the app in order.
    $preferences = Join-Path $data 'preferences.bin'
    if (Test-Path $preferences) { Remove-Item -LiteralPath $preferences }
    foreach ($name in @('WEAVE_UI_SELF_TEST','WEAVE_APPEARANCE_UPDATE_SELF_TEST')) { [Environment]::SetEnvironmentVariable($name, $null) }
    $env:WEAVE_UI_CAPTURE = Join-Path $OutputDirectory 'session-end.png'
    $process.Dispose()
    $process = Start-Process -FilePath $AppPath -WorkingDirectory (Split-Path $AppPath -Parent) -PassThru
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    while (-not (Test-Path ($env:WEAVE_UI_CAPTURE + '.ready')) -and -not $process.HasExited -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if ($process.HasExited -or -not (Test-Path ($env:WEAVE_UI_CAPTURE + '.ready'))) { throw 'Second startup did not complete' }
    $process.Refresh()
    $handle = $process.MainWindowHandle
    $window = [System.Windows.Automation.AutomationElement]::FromHandle($handle)
    function Find-Control([string] $id) {
        $window.FindFirst([System.Windows.Automation.TreeScope]::Descendants,
            [System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::AutomationIdProperty, $id))
    }
    ([System.Windows.Automation.SelectionItemPattern](Find-Control 'Nav3').GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()
    Start-Sleep -Milliseconds 500
    # Real accessibility invoke after a fresh process, without any previous installer handle.
    $inspect = Find-Control 'InspectWindowsInstallerButton'
    if (-not $inspect -or -not $inspect.Current.IsEnabled) { throw 'Installer status action missing after restart' }
    ([System.Windows.Automation.InvokePattern]$inspect.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)).Invoke()
    $statusDeadline = [DateTime]::UtcNow.AddSeconds(5)
    do {
        $status = Find-Control 'WindowsInstallerStatusText'
        if ($status -and $status.Current.Name -cin @('No Weave installation lock is detected now. If you just installed an update, verify the current version.','当前未检测到 Weave 安装锁。若刚完成安装，请核对当前版本。')) { break }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $statusDeadline)
    if (-not $status -or $status.Current.Name -cnotin @('No Weave installation lock is detected now. If you just installed an update, verify the current version.','当前未检测到 Weave 安装锁。若刚完成安装，请核对当前版本。')) { throw 'Fresh installer status made no exact idle observation' }
    'PASS: fresh process installer-status accessibility action observed idle without claiming installation.' | Tee-Object (Join-Path $OutputDirectory 'installer-status-restart.txt')
    ([System.Windows.Automation.TogglePattern](Find-Control 'StunToggle').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern)).Toggle()
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    while (-not (Test-Path $preferences) -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (-not (Test-Path $preferences)) { throw 'A changed setting was not saved while the app kept running' }
    Add-Type -Namespace WeaveTest -Name Session -MemberDefinition '[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern System.IntPtr SendMessageTimeout(System.IntPtr window, uint message, System.IntPtr w, System.IntPtr l, uint flags, uint timeout, out System.IntPtr result);'
    $result = [IntPtr]::Zero
    [WeaveTest.Session]::SendMessageTimeout($handle, 0x16, [IntPtr]::new(1), [IntPtr]::Zero, 2, 8000, [ref]$result) | Out-Null
    if (-not $process.WaitForExit(10000)) { throw 'The end of the Windows session did not close the app' }
    if ($process.ExitCode -ne 0) { throw "Session end failed: $($process.ExitCode)" }
    'PASS: a changed setting is saved while running; the end of the Windows session closes the app cleanly.' | Tee-Object (Join-Path $OutputDirectory 'desktop-session-end.txt')

    # Started by Windows after signing in, Weave stays in the tray until it is opened.
    $env:WEAVE_UI_CAPTURE = $null
    $process.Dispose()
    $process = Start-Process -FilePath $AppPath -ArgumentList '--background' -WorkingDirectory (Split-Path $AppPath -Parent) -PassThru
    Start-Sleep -Seconds 8
    $process.Refresh()
    if ($process.HasExited) { throw 'The background start ended by itself' }
    if ($process.MainWindowHandle -ne [IntPtr]::Zero) { throw 'The background start showed a window' }
    $second = Start-Process -FilePath $AppPath -WorkingDirectory (Split-Path $AppPath -Parent) -PassThru
    if (-not $second.WaitForExit(15000)) { $second.Kill(); throw 'A second start did not hand over to the running app' }
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    do { Start-Sleep -Milliseconds 200; $process.Refresh() } while ($process.MainWindowHandle -eq [IntPtr]::Zero -and [DateTime]::UtcNow -lt $deadline)
    if ($process.MainWindowHandle -eq [IntPtr]::Zero) { throw 'The app in the tray could not be opened' }
    if (-not $process.CloseMainWindow() -or -not $process.WaitForExit(10000)) { throw 'The opened window did not close the app' }
    if ($process.ExitCode -ne 0) { throw "Exit after a background start failed: $($process.ExitCode)" }
    if (Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC) { throw 'The background start wrote a failure diagnostic' }
    'PASS: a background start stays in the tray and opens on the next start.' | Tee-Object (Join-Path $OutputDirectory 'desktop-background-start.txt')
} finally {
    if ($process) {
        if (-not $process.HasExited) { $process.Kill(); $process.WaitForExit(10000) | Out-Null }
        $process.Dispose()
    }
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
}
