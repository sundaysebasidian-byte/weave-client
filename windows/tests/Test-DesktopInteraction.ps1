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
    $process = Start-Process -FilePath $AppPath -WorkingDirectory (Split-Path $AppPath -Parent) -WindowStyle Hidden -PassThru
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
        foreach ($name in @('.theme-recovery.json','.theme-before.png','.theme-dark.png','.theme-light.png','.update-recovery.json')) {
            if (-not (Test-Path ($env:WEAVE_UI_CAPTURE + $name))) { throw "Missing actual scoped recovery proof $name" }
        }
        $theme = Get-Content ($env:WEAVE_UI_CAPTURE + '.theme-recovery.json') -Raw | ConvertFrom-Json
        $update = Get-Content ($env:WEAVE_UI_CAPTURE + '.update-recovery.json') -Raw | ConvertFrom-Json
        if ($theme.uiThread -eq $theme.writerThread -or $theme.writes -ne 2 -or $theme.final -ne 'v3:0:light' -or
            -not $update.blockedLive -or -not $update.processExited -or -not $update.blockedMachine -or -not $update.cleared -or
            -not $update.released -or -not $update.stageRemoved -or $update.installerRequiresExitAfter) { throw 'Native recovery proof HOLD' }
    }
    # Actual WinUI automation peer invocation, not direct private handler calls.
    $condition = [System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::AutomationIdProperty, 'ThemeToggleButton')
    $rows = @()
    for ($i=0; $i -lt 12; $i++) {
        $element = $window.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $condition)
        if (-not $element -or -not $element.Current.IsEnabled -or $element.Current.IsOffscreen -or
            $element.Current.ProcessId -ne $process.Id) { throw 'Exact native theme button unavailable' }
        $expected = if ($i % 2 -eq 0) { 'v3:0:dark' } else { 'v3:0:light' }
        $watch = [Diagnostics.Stopwatch]::StartNew()
        $element.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
        $invokeMs = $watch.Elapsed.TotalMilliseconds
        do {
            if ($process.HasExited) { throw 'Theme action exited the app' }
            $actual = ''
            try {
                $fs = [IO.File]::Open((Join-Path $data 'appearance.txt'), 'Open', 'Read', ([IO.FileShare]::ReadWrite -bor [IO.FileShare]::Delete))
                try { $reader = [IO.StreamReader]::new($fs); try { $actual = $reader.ReadToEnd() } finally { $reader.Dispose() } } finally { $fs.Dispose() }
            } catch [IO.IOException] { }
            if ($actual -ceq $expected) { break }
            Start-Sleep -Milliseconds 20
        } while ($watch.ElapsedMilliseconds -lt 6000)
        if ($actual -cne $expected) { throw "Native theme action $i did not persist $expected" }
        $rows += @{ index=$i; owner=$process.Id; expected=$expected; actual=$actual; invokeMs=$invokeMs; persistedMs=$watch.Elapsed.TotalMilliseconds }
    }
    $rows | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $OutputDirectory 'actual-theme-toggle-input.json') -Encoding utf8
    if (-not $process.CloseMainWindow()) { throw 'Window rejected WM_CLOSE' }
    if (-not $process.WaitForExit(10000)) { throw 'Exit preference was ignored; the app remained in the tray' }
    if ($process.ExitCode -ne 0) { throw "Desktop exit failed: $($process.ExitCode)" }
    if (Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC) { throw 'Desktop wrote a startup failure diagnostic' }
    Get-Content ($env:WEAVE_UI_CAPTURE + '.interaction.txt')
    'PASS: UI Automation navigated all six pages; saved close-to-exit preference exits cleanly.' | Tee-Object (Join-Path $OutputDirectory 'desktop-interaction.txt')
} finally {
    if ($process) {
        if (-not $process.HasExited) { $process.Kill(); $process.WaitForExit(10000) | Out-Null }
        $process.Dispose()
    }
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
}
