$ErrorActionPreference = 'Continue'
New-Item -ItemType Directory -Force shots | Out-Null
try { Set-DisplayResolution -Width 1920 -Height 1080 -Force } catch { Write-Host "resolution: $_" }
Add-Type -AssemblyName System.Drawing, System.Windows.Forms
[System.Windows.Forms.Screen]::PrimaryScreen.Bounds
Get-Process | Where-Object { $_.MainWindowTitle } | Select-Object Name, MainWindowTitle
$exe = "$pwd\out\Weave.Windows.exe"
$only = '^(home-off.*|p[0-5]-.*|medium-home|compact-[02]|en-0|theme.*|open-exit|open-exit-dark|open-editor|open-import)$'
function Shot($name, $vars) {
  if ($name -notmatch $only) { return }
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
    if ($name -match '^(open-|dns)') { $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
    $bmp = New-Object System.Drawing.Bitmap $b.Width, $b.Height
    $g = [System.Drawing.Graphics]::FromImage($bmp); $g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size)
    $bmp.Save("$pwd\shots\$name.jpg", [System.Drawing.Imaging.ImageFormat]::Jpeg); $g.Dispose(); $bmp.Dispose(); Remove-Item "$pwd\shots\$name.png" }
    Stop-Process -Id $p.Id
  } else { Write-Host "$name exited $($p.ExitCode)"; if (Test-Path "$pwd\shots\$name.err.txt") { Get-Content "$pwd\shots\$name.err.txt" } }
}
foreach ($m in 'Light', 'Dark') {
  Shot "home-off-$m" @{ WEAVE_PREVIEW_MODE = $m; WEAVE_PREVIEW_PAGE = '0' }
  foreach ($page in 0..5) { Shot "p$page-$m" @{ WEAVE_PREVIEW_MODE = $m; WEAVE_PREVIEW_PAGE = "$page"; WEAVE_PREVIEW_STATE = 'connected'; WEAVE_PREVIEW_DIAGNOSTICS = '1' } }
}
$on = @{ WEAVE_PREVIEW_STATE = 'connected' }
Shot 'medium-home' (@{ WEAVE_PREVIEW_WIDTH = '900'; WEAVE_PREVIEW_PAGE = '0' } + $on)
foreach ($page in 0..5) { Shot "compact-$page" (@{ WEAVE_PREVIEW_COMPACT = '1'; WEAVE_PREVIEW_PAGE = "$page" } + $on) }
foreach ($page in 0..5) { Shot "en-$page" (@{ WEAVE_PREVIEW_LANGUAGE = 'en'; WEAVE_PREVIEW_PAGE = "$page" } + $on) }
foreach ($theme in 2, 5) { foreach ($m in 'Light', 'Dark') { Shot "theme$theme-$m" (@{ WEAVE_PREVIEW_THEME = "$theme"; WEAVE_PREVIEW_MODE = $m; WEAVE_PREVIEW_PAGE = '0' } + $on) } }
foreach ($o in @('exit',0),@('exit2',2),@('mode',0),@('more',1),@('editor',2),@('domain',2),@('chain',2),@('import',1),@('code',5),@('share',5),@('weaving',0)) {
  Shot "open-$($o[0])" @{ WEAVE_PREVIEW_OPEN = $o[0]; WEAVE_PREVIEW_PAGE = "$($o[1])" } }
Shot 'open-exit-dark' @{ WEAVE_PREVIEW_OPEN = 'exit'; WEAVE_PREVIEW_PAGE = '0'; WEAVE_PREVIEW_MODE = 'Dark' }
Shot 'dns' @{ WEAVE_PREVIEW_OPEN = 'code'; WEAVE_PREVIEW_PAGE = '3' }
Shot 'empty-home' @{ WEAVE_PREVIEW_DEMO = '0'; WEAVE_PREVIEW_PAGE = '0' }
Shot 'empty-library' @{ WEAVE_PREVIEW_DEMO = '0'; WEAVE_PREVIEW_PAGE = '1' }
Get-ChildItem shots -Filter *.ready | Remove-Item
exit 0
