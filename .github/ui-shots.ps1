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
  if ($verb -eq 'pick') {
    $item = $A::RootElement.FindAll('Descendants', (New-Object System.Windows.Automation.AndCondition((New-Object System.Windows.Automation.PropertyCondition($A::ProcessIdProperty, $p.Id)), (New-Object System.Windows.Automation.PropertyCondition($A::NameProperty, $arg))))) | Where-Object { $_.Current.ControlType -eq [System.Windows.Automation.ControlType]::ListItem } | Select-Object -First 1
    $item.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select(); Start-Sleep -Milliseconds 900
  }
  if ($verb -eq 'wait') { Start-Sleep -Seconds ([int]$arg) }
  if ($verb -eq 'set') {
    $field, $value = $arg -split '=', 2
    $e = $window.FindAll('Descendants', (New-Object System.Windows.Automation.PropertyCondition($A::NameProperty, $field))) | Where-Object { $_.Current.ControlType -eq [System.Windows.Automation.ControlType]::Edit } | Select-Object -First 1
    $e.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).SetValue($value); Start-Sleep -Milliseconds 400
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

$url = 'https://raw.githubusercontent.com/Loyalsoldier/clash-rules/release/reject.txt'
$add = @('click:网站分组', 'click:添加规则列表', 'set:名称=广告')
$all = @('click:订阅', 'pick:全部订阅')
Shot 'all-open' @{ WEAVE_PREVIEW_PAGE = '2' } @('click:网站分组', 'click:添加网站分组', 'click:订阅')
Shot 'bad2' @{ WEAVE_PREVIEW_PAGE = '2' } ($add + @('set:列表链接=https://example.com/', 'click:保存', 'wait:8'))
Shot 'edit2' @{ WEAVE_PREVIEW_PAGE = '2' } ($add + @("set:列表链接=$url", 'click:保存', 'wait:15', 'click:广告 · 222,487 条，自动测速：主订阅'))
Shot 'all-done' @{ WEAVE_PREVIEW_PAGE = '2' } (@('click:网站分组', 'click:AI，跟随默认出口', 'click:出口', 'pick:自动测速') + $all + @('set:只用名称含这些词的节点，可不填=香港', 'click:保存', 'wait:2'))
