param([Parameter(Mandatory)][string]$OldGui,[Parameter(Mandatory)][string]$NewGui,[Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
function Must([bool]$v,[string]$why){if(!$v){throw $why}}
Must ($env:GITHUB_ACTIONS -ceq 'true' -and $env:RUNNER_OS -ceq 'Windows' -and $env:WEAVE_ISOLATED_SIGNED_UPGRADE -ceq '1') 'Disposable hosted signed-upgrade proof only'
$root=[IO.Path]::GetFullPath($OutputDirectory)
Must (!(Test-Path -LiteralPath $root)) 'Fresh pair output only'
New-Item -ItemType Directory -Path $root|Out-Null
$old=(Resolve-Path -LiteralPath $OldGui).Path;$new=(Resolve-Path -LiteralPath $NewGui).Path
Must ($old -ine $new -and [Diagnostics.FileVersionInfo]::GetVersionInfo($old).FileVersion.Trim()-ceq'0.5.5.0' -and [Diagnostics.FileVersionInfo]::GetVersionInfo($new).FileVersion.Trim()-ceq'0.5.6.0') 'Exact old installed and new ordinary candidate GUI versions'
Add-Type -AssemblyName UIAutomationClient
function Hash([string]$p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function WriteReceipt($v,[string]$path){Must (!(Test-Path -LiteralPath $path)) 'Immutable pair receipt';[IO.File]::WriteAllText($path,($v|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))}
function FindOwned($w,[string]$id,[int]$pidValue){
 $c=[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::AutomationIdProperty,$id)
 $e=$w.FindFirst([System.Windows.Automation.TreeScope]::Descendants,$c)
 Must ($null-ne$e-and$e.Current.ProcessId-eq$pidValue-and$e.Current.IsEnabled-and!$e.Current.IsOffscreen) ('Actual visible owned UI element required: '+$id)
 return $e
}
function ReadMode($w,[int]$pidValue){
 $e=FindOwned $w 'ModeSelector' $pidValue
 $p=[System.Windows.Automation.SelectionPattern]$e.GetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern)
 $selected=@($p.Current.GetSelection());Must ($selected.Count-eq1-and$selected[0].Current.ProcessId-eq$pidValue) 'Exact owned current mode selection'
 $name=[string]$selected[0].Current.Name
 Must ($name -cin @('Light','Dark')) 'Expected actual visible Light/Dark mode'
 return $name
}
function ReadPreference([string]$path){
 try{
  $s=[IO.File]::Open($path,'Open','Read',([IO.FileShare]::ReadWrite-bor[IO.FileShare]::Delete))
  try{$r=[IO.StreamReader]::new($s);try{return $r.ReadToEnd()}finally{$r.Dispose()}}finally{$s.Dispose()}
 }catch [IO.IOException]{return ''}
}
$envNames=@('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_UI_SELF_TEST','WEAVE_APPEARANCE_UPDATE_SELF_TEST','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE','WEAVE_PREVIEW_MODE','WEAVE_PREVIEW_THEME','WEAVE_PREVIEW_COMPACT','WEAVE_PREVIEW_WIDE','WEAVE_STARTUP_DIAGNOSTIC')
$saved=@{};foreach($n in $envNames){$saved[$n]=[Environment]::GetEnvironmentVariable($n)}
$all=[Collections.Generic.List[object]]::new()
try{
 foreach($label in @('A1','B1','B2','A2')){
  $isOld=$label.StartsWith('A');$gui=if($isOld){$old}else{$new}
  $out=Join-Path $root $label;$data=Join-Path $out 'data';New-Item -ItemType Directory -Path $out,$data|Out-Null
  $pref=Join-Path $data 'appearance.txt';[IO.File]::WriteAllText($pref,'v3:0:light',[Text.UTF8Encoding]::new($false));[IO.File]::WriteAllText((Join-Path $data 'close-behavior.txt'),'exit',[Text.UTF8Encoding]::new($false))
  $env:WEAVE_DATA_ROOT=$data;$env:WEAVE_UI_CAPTURE=Join-Path $out 'actual-start.png';$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $out 'startup-error.txt'
  $env:WEAVE_PREVIEW_LANGUAGE='en';$env:WEAVE_PREVIEW_PAGE='3';$env:WEAVE_UI_SELF_TEST=$null;$env:WEAVE_APPEARANCE_UPDATE_SELF_TEST=$null
  $env:WEAVE_PREVIEW_MODE=$null;$env:WEAVE_PREVIEW_THEME=$null;$env:WEAVE_PREVIEW_COMPACT=$null;$env:WEAVE_PREVIEW_WIDE=$null
  $process=$null;$rows=[Collections.Generic.List[object]]::new();$admitted=$false;$closed=$false;$errorType=$null;$h=0;$procId=0;$birth=$null
  try{
   $process=Start-Process -FilePath $gui -WorkingDirectory (Split-Path $gui -Parent) -PassThru;$procId=$process.Id;$birth=$process.StartTime.ToUniversalTime().ToString('o')
   $deadline=[Diagnostics.Stopwatch]::StartNew()
   do{$process.Refresh();if($process.HasExited){throw 'Owned app exited during startup'};if((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and$process.MainWindowHandle-ne 0){break};Start-Sleep -Milliseconds 100}while($deadline.ElapsedMilliseconds-lt30000)
   Must ((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and$process.MainWindowHandle-ne0-and$process.MainModule.FileName-ieq$gui-and!(Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC)) 'Exact actual owner startup'
   $h=$process.MainWindowHandle.ToInt64();$w=[System.Windows.Automation.AutomationElement]::FromHandle($process.MainWindowHandle);Must ($w.Current.ProcessId-eq$procId) 'Actual UIA root owner'
   Must ((ReadMode $w $procId)-ceq'Light' -and (ReadPreference $pref)-ceq'v3:0:light') 'Actual initial light mode'
   $admitted=$true
   for($i=0;$i-lt16;$i++){
    $pre=ReadMode $w $procId;$expect=if($pre-ceq'Light'){'Dark'}else{'Light'};$want='v3:0:'+$expect.ToLowerInvariant()
    $button=FindOwned $w 'ThemeToggleButton' $procId
    $watch=[Diagnostics.Stopwatch]::StartNew()
    if ($isOld) { $button.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() }
    else {
        $toggle=[System.Windows.Automation.TogglePattern]$button.GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern)
        Must (($toggle.Current.ToggleState.ToString() -ceq 'On') -eq ($pre-ceq'Dark')) 'Actual new peer agrees with visible current mode'
        $toggle.Toggle()
    }
    $invoke=$watch.Elapsed.TotalMilliseconds
    $selected=$null;$durable=$null;$mode=$pre;$onDisk=ReadPreference $pref
    do{
     Must (!$process.HasExited) 'Owned app exited during theme action'
     try{$mode=ReadMode $w $procId}catch {}
     $onDisk=ReadPreference $pref
     if($null-eq$selected-and$mode-ceq$expect){$selected=$watch.Elapsed.TotalMilliseconds}
     if($null-eq$durable-and$onDisk-ceq$want){$durable=$watch.Elapsed.TotalMilliseconds}
     if($null-ne$selected-and$null-ne$durable){break}
     Start-Sleep -Milliseconds 15
    }while($watch.ElapsedMilliseconds-lt3000)
    $rows.Add([ordered]@{index=$i;pid=$procId;hwnd=$h;input=if($isOld){'UIA.Invoke'}else{'UIA.Toggle'};pre=$pre;expected=$expect;observed=$mode;disk=$onDisk;invokeMs=$invoke;selectionMs=$selected;durableMs=$durable;passed=($mode-ceq$expect-and$onDisk-ceq$want)})
   }
   Must ($process.CloseMainWindow()-and$process.WaitForExit(15000)-and$process.ExitCode-eq0) 'Exact owned ordinary normal exit'
   $closed=$true
  }catch{$errorType=$_.Exception.GetType().Name;Write-Host "Pair $label actual HOLD: $errorType"}
  finally {if($process){if(!$process.HasExited){$process.Kill();$null=$process.WaitForExit(10000)};$process.Dispose()}}
  $result=[ordered]@{label=$label;version=if($isOld){'0.5.5'}else{'0.5.6'};sha256=(Hash $gui);pid=$procId;birthUTC=$birth;hwnd=$h;admitted=$admitted;normalExit=$closed;errorType=$errorType;rows=$rows.ToArray();passCount=@($rows|Where-Object {$_.passed}).Count;actualInitialCapture=if(Test-Path $env:WEAVE_UI_CAPTURE){Hash $env:WEAVE_UI_CAPTURE}else{$null}}
  WriteReceipt $result (Join-Path $out 'actual.json');$all.Add($result)
 }
}finally{foreach($n in $envNames){[Environment]::SetEnvironmentVariable($n,$saved[$n])}}
$A=@($all|Where-Object {$_.label.StartsWith('A')});$B=@($all|Where-Object {$_.label.StartsWith('B')})
$ok=(@($A|Where-Object {$_.admitted-and$_.normalExit-and$_.rows.Count-eq16}).Count-eq2-and @($B|Where-Object {$_.admitted-and$_.normalExit-and$_.rows.Count-eq16-and$_.passCount-eq16}).Count-eq2)
function PairTotals($runs){
 $passed=0;$times=[Collections.Generic.List[double]]::new()
 foreach($run in $runs){
  $count=0
  foreach($row in $run['rows']){
   if($row['passed']){Must ($null-ne$row['selectionMs']) 'actual passed row timing required';$times.Add([double]$row['selectionMs']);$count++}
  }
  Must ($count-eq$run['passCount']) 'actual per-run row/pass count parity'
  $passed+=$count
 }
 return [ordered]@{passed=$passed;times=$times.ToArray()}
}
$oldTotals=PairTotals $A;$newTotals=PairTotals $B;$before=$oldTotals.times;$after=$newTotals.times
function Median($rows){$r=@($rows|Sort-Object);if(!$r.Count){return $null};$i=[int][Math]::Floor($r.Count/2);if($r.Count%2){return $r[$i]};return ($r[$i-1]+$r[$i])/2}
WriteReceipt ([ordered]@{scope='Actual owned UIA theme button and mode selection + durable readback on existing signed .55 installed and exact ordinary .56 portable; same runner ABBA; not global CPU/RAM';sequence=@('A1','B1','B2','A2');oldAttempted=32;newAttempted=32;oldPassed=$oldTotals.passed;newPassed=$newTotals.passed;oldSelectionMedianMS=(Median $before);newSelectionMedianMS=(Median $after);allPassed=$ok;noUpdateFeedOrNetworkAction=$true;oldFailureNotSuppressed=$true}) (Join-Path $root 'pair-summary.json')
Must $ok 'Actual candidate theme action/owner or baseline admission HOLD'
