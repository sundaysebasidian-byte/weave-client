$ErrorActionPreference = 'Continue'
New-Item -ItemType Directory -Force shots | Out-Null
try { Set-DisplayResolution -Width 1920 -Height 1080 -Force } catch { Write-Host "resolution: $_" }
Add-Type -AssemblyName System.Drawing, System.Windows.Forms, UIAutomationClient, UIAutomationTypes
[System.Windows.Forms.Screen]::PrimaryScreen.Bounds
Get-Process | Where-Object { $_.MainWindowTitle } | Select-Object Name, MainWindowTitle
$exe = "$pwd\out\Weave.Windows.exe"
function Act($p, $step) {
  $verb, $arg = $step -split ':', 2
  $A = [System.Windows.Automation.AutomationElement]
  $window = $A::FromHandle((Get-Process -Id $p.Id).MainWindowHandle)
  if ($verb -eq 'click' -or $verb -eq 'right') {
    $mine = $A::RootElement.FindAll('Children', (New-Object System.Windows.Automation.PropertyCondition($A::ProcessIdProperty, $p.Id)))
    $all = @($mine | ForEach-Object { $_.FindAll('Descendants', (New-Object System.Windows.Automation.PropertyCondition($A::NameProperty, $arg))) } | ForEach-Object { $_ })
    foreach ($e in $all) {
      $pat = $null
      if ($e.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern, [ref]$pat)) { try { $pat.ScrollIntoView() } catch {} }
      if ($e.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$pat)) { $pat.Invoke(); Start-Sleep -Milliseconds 1500; return }
      if ($e.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern, [ref]$pat)) { $pat.Expand(); Start-Sleep -Milliseconds 1500; return }
    }
    Write-Host "no invokable '$arg' among $($all.Count)"
  }
  if ($verb -eq 'scroll') {
    $all = $window.FindAll('Descendants', (New-Object System.Windows.Automation.PropertyCondition($A::IsScrollPatternAvailableProperty, $true)))
    $best = $all | Sort-Object { -$_.Current.BoundingRectangle.Height * $_.Current.BoundingRectangle.Width } | Select-Object -First 1
    try { $best.GetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern).SetScrollPercent(-1, [double]$arg) } catch { Write-Host "scroll: $_" }
    Start-Sleep -Milliseconds 900
  }
}
function Shot($name, $vars, $steps = @()) {
  Get-ChildItem Env:WEAVE_* | Remove-Item
  $env:WEAVE_DATA_ROOT = "$env:RUNNER_TEMP\d-$name"
  $env:WEAVE_PREVIEW_DEMO = '1'; $env:WEAVE_PREVIEW_LANGUAGE = 'zh-CN'; $env:WEAVE_PREVIEW_THEME = '0'
  $env:WEAVE_STARTUP_DIAGNOSTIC = "$pwd\shots\$name.err.txt"
  $env:WEAVE_UI_CAPTURE = "$pwd\shots\$name.png"
  foreach ($k in $vars.Keys) { Set-Item "Env:$k" $vars[$k] }
  $p = Start-Process $exe -PassThru
  $until = (Get-Date).AddSeconds(30)
  while ((Get-Date) -lt $until -and -not (Test-Path "$pwd\shots\$name.png.ready") -and -not $p.HasExited) { Start-Sleep -Milliseconds 250 }
  Start-Sleep -Milliseconds 500
  if (-not $p.HasExited) {
    foreach ($step in $steps) { try { Act $p $step } catch { Write-Host "$name $step : $_" } }
    $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
    $bmp = New-Object System.Drawing.Bitmap $b.Width, $b.Height
    $g = [System.Drawing.Graphics]::FromImage($bmp); $g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size)
    $bmp.Save("$pwd\shots\$name.screen.png"); $g.Dispose(); $bmp.Dispose()
    Stop-Process -Id $p.Id
  } else { Write-Host "$name exited $($p.ExitCode)"; if (Test-Path "$pwd\shots\$name.err.txt") { Get-Content "$pwd\shots\$name.err.txt" } }
}

Shot 'home-more' @{ WEAVE_PREVIEW_PAGE = '0'; WEAVE_PREVIEW_STATE = 'connected' } @('click:更多')
Shot 'home-timer' @{ WEAVE_PREVIEW_PAGE = '0'; WEAVE_PREVIEW_STATE = 'connected' } @('click:更多', 'click:定时断开')
Shot 'route-groups' @{ WEAVE_PREVIEW_PAGE = '2' } @('click:网站分组')
Shot 'route-en' @{ WEAVE_PREVIEW_PAGE = '2'; WEAVE_PREVIEW_LANGUAGE = 'en' } @('click:Website groups', 'click:Streaming')
Shot 'route-compact' @{ WEAVE_PREVIEW_PAGE = '2'; WEAVE_PREVIEW_COMPACT = '1' } @('click:网站分组')
Shot 'set' @{ WEAVE_PREVIEW_PAGE = '3' }
Shot 'set-names' @{ WEAVE_PREVIEW_PAGE = '3'; WEAVE_PREVIEW_MODE = 'Dark' } @('click:域名解析')
Shot 'sync-dav' @{ WEAVE_PREVIEW_PAGE = '5'; WEAVE_PREVIEW_MODE = 'Dark' } @('scroll:100', 'click:WebDAV')
Shot 'sync-en-compact' @{ WEAVE_PREVIEW_PAGE = '5'; WEAVE_PREVIEW_LANGUAGE = 'en'; WEAVE_PREVIEW_COMPACT = '1' } @('click:Export backup')
Shot 'subs-more' @{ WEAVE_PREVIEW_PAGE = '1' } @('click:订阅工具')
Shot 'subs-edit' @{ WEAVE_PREVIEW_PAGE = '1' } @('click:订阅工具', 'click:编辑', 'click:更多')
Get-ChildItem shots -Filter *.ready | Remove-Item
exit 0
