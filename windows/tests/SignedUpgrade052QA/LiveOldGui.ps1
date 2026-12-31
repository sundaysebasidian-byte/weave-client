# Source-only fixture until incorporated into exact signed upgrade controller.
function Start-LiveOldGui($old,[string]$output){
 Must ($env:GITHUB_ACTIONS-ceq'true' -and $env:WEAVE_ISOLATED_SIGNED_UPGRADE-ceq'1') 'Disposable hosted live-old GUI only'
 $root=Child (Join-Path $output 'live-old-gui') $output;Must (!(Test-Path -LiteralPath $root)) 'Fresh exact live-old root';New-Item -ItemType Directory -Path $root|Out-Null
 $data=Child (Join-Path $root 'data') $root;New-Item -ItemType Directory -Path $data|Out-Null
 $close=Child (Join-Path $data 'close-behavior.txt') $data;[IO.File]::WriteAllText($close,'tray',[Text.UTF8Encoding]::new($false))
 $marker=Child (Join-Path $data 'live-old-acceptance.txt') $data;[IO.File]::WriteAllText($marker,'isolated live-old GUI',[Text.UTF8Encoding]::new($false))
 $before=Hash $marker;$prefBefore=Hash $close
 $names=@('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE','WEAVE_UI_SELF_TEST','WEAVE_APPEARANCE_UPDATE_SELF_TEST');$previous=@{}
 foreach($n in $names){$previous[$n]=[Environment]::GetEnvironmentVariable($n)}
 $gui=Safe $old.gui;$p=$null
 try{
  $env:WEAVE_DATA_ROOT=$data;$env:WEAVE_UI_CAPTURE=Join-Path $root 'actual-before.png';$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $root 'error.txt';$env:WEAVE_PREVIEW_LANGUAGE='en';$env:WEAVE_PREVIEW_PAGE='0';$env:WEAVE_UI_SELF_TEST=$null;$env:WEAVE_APPEARANCE_UPDATE_SELF_TEST=$null
  $p=Start-Process -FilePath $gui -WorkingDirectory (Split-Path $gui -Parent) -PassThru;$sw=[Diagnostics.Stopwatch]::StartNew()
  do{$p.Refresh();Must (!$p.HasExited) 'Exact live installed old GUI alive';if((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and$p.MainWindowHandle-ne0){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt30000)
  Must ((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and$p.MainWindowHandle-ne0-and$p.MainModule.FileName-ieq$gui-and!(Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC)-and[IO.File]::ReadAllText($close)-ceq'tray') 'Actual live old GUI rendered with original default tray preference in isolated profile'
  $row=[ordered]@{pid=$p.Id;birthUTC=$p.StartTime.ToUniversalTime().ToString('o');exe=$gui;sha256=(Hash $gui);hwnd=$p.MainWindowHandle.ToInt64();rendered=$true;closeMode='tray';markerSHA256=$before;closeSHA256=$prefBefore;actualCaptureSHA256=(Hash $env:WEAVE_UI_CAPTURE)}
  WriteReceipt (Join-Path $root 'before.json') $row
  return [ordered]@{process=$p;root=$root;marker=$marker;close=$close;pid=$p.Id;birthUTC=$row.birthUTC;before=$before;prefBefore=$prefBefore;verifiedExit=$false}
 }catch{if($p){if(!$p.HasExited){$p.Kill();$null=$p.WaitForExit(10000)};$p.Dispose()};throw}
 finally{foreach($n in $names){[Environment]::SetEnvironmentVariable($n,$previous[$n])}}
}
function Assert-LiveOldClosed($live){
 $p=$live.process;Must ($p.Id-eq$live.pid-and$p.StartTime.ToUniversalTime().ToString('o')-ceq$live.birthUTC) 'Exact old process identity retained'
 $exited=$p.WaitForExit(15000);$code=if($exited){$p.ExitCode}else{$null}
 $markers=((Hash $live.marker)-ceq$live.before-and(Hash $live.close)-ceq$live.prefBefore)
 WriteReceipt (Join-Path $live.root 'after.json') ([ordered]@{pid=$live.pid;birthUTC=$live.birthUTC;exited=$exited;exitCode=$code;markerAndTrayPreferenceUnchanged=$markers;testDidNotCloseBeforeUpgrade=$false;legacyExplicitTrayExit=$true})
 Must ($exited-and$code-eq0-and$markers) 'Actual old tray explicit native menu must close normally and preserve exact isolated user data'
 $live.verifiedExit=$true
}
function Retire-LiveOld($live){
 if($null-eq$live){return}
 $p=$live.process
 try{
  if(!$p.HasExited){Write-Host "Exact old hosted process still alive after RED; no forced exit; disposable runner will retire"}
 }finally{$p.Dispose()}
}
