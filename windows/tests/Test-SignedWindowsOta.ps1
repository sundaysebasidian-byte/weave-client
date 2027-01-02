#Requires -Version 7.4
# Real old signed client and public update on a fresh hosted Windows runner.
# No preview hooks, personal profile, real subscriptions or direct route changes.
param(
 [Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$PriorVersion,
 [Parameter(Mandatory)][ValidateRange(1,536870912)][long]$PriorBytes,
 [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$PriorSha,
 [Parameter(Mandatory)][ValidatePattern('^[A-F0-9]{40}$')][string]$PriorSigner,
 [Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$CurrentVersion,
 [Parameter(Mandatory)][ValidateRange(1,536870912)][long]$CurrentBytes,
 [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$CurrentSha,
 [Parameter(Mandatory)][ValidatePattern('^[A-F0-9]{40}$')][string]$CurrentSigner,
 [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$FeedSha
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
function Need([bool]$ok,[string]$why){if(!$ok){throw $why}}
Need ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_REPOSITORY-ceq'sundaysebasidian-byte/weave-client'-and$env:WEAVE_ISOLATED_SIGNED_OTA_TEST-ceq'1') 'Only explicitly disposable hosted Windows OTA acceptance.'
Need ([version]$CurrentVersion-gt[version]$PriorVersion) 'Increasing stable versions required.'
$root=Split-Path $PSScriptRoot -Parent
Need (((Get-Content -LiteralPath (Join-Path $root 'RELEASE') -Raw).Trim())-ceq$CurrentVersion) 'Exact candidate source version.'
$install=Join-Path $env:ProgramFiles 'Weave'
$data=Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Weave'
$out=Join-Path $root 'artifacts\signed-ota'
Need (!(Test-Path -LiteralPath $install)-and!(Test-Path -LiteralPath $data)-and!(Test-Path -LiteralPath $out)-and$null-eq(Get-Service WeaveCore -ErrorAction SilentlyContinue)) 'Fresh machine and default test profile required.'
Need (@(Get-Process Weave.Windows -ErrorAction SilentlyContinue).Count-eq0) 'An existing GUI must never be changed.'
foreach($name in @('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_PREVIEW_DEMO','WEAVE_PREVIEW_LIBRARY','WEAVE_PREVIEW_STATE','WEAVE_UI_SELF_TEST','WEAVE_PREVIEW_LANGUAGE')){
 Need ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name))) 'No preview or profile override.'
}
New-Item -ItemType Directory -Path $out,$data|Out-Null
$rows=[Collections.Generic.List[object]]::new()
function Mark([string]$stage,[hashtable]$values=@{}){
 $row=[ordered]@{stage=$stage;utc=[DateTime]::UtcNow.ToString('o')}
 foreach($key in $values.Keys){$row[$key]=$values[$key]}
 $rows.Add([pscustomobject]$row)
 ConvertTo-Json -InputObject @($rows.ToArray()) -Depth 5|Set-Content -LiteralPath (Join-Path $out 'receipt.json')
}
function Verify-Signed([string]$path,[long]$length,[string]$sha,[string]$thumbprint){
 Need ((Get-Item -LiteralPath $path).Length-eq$length-and(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()-ceq$sha) 'Exact signed installer bytes required.'
 $sig=Get-AuthenticodeSignature -LiteralPath $path
 Need ($null-ne$sig.SignerCertificate-and$sig.SignerCertificate.Thumbprint-eq$thumbprint) 'Exact signed installer signer identity.'
}
function Invoke-FixtureSetup([string]$path,[string]$label){
 $log=Join-Path $out "$label.log"
 $arg=@('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART','/SP-',('/LOG="' + $log + '"'))
 $p=Start-Process -FilePath $path -WorkingDirectory (Split-Path $path -Parent) -ArgumentList $arg -PassThru
 Need ($p.WaitForExit(240000)) 'Disposable fixture setup timed out.'
 Need ($p.ExitCode-eq0) 'Disposable fixture setup failed.'
}
function Active-Gui([string]$version){
 $svc=Get-CimInstance Win32_Service -Filter "Name='WeaveCore'"
 Need ($null-ne$svc) 'Expected core service.'
 $exe=Join-Path (Split-Path (Split-Path $svc.PathName.Trim('"') -Parent) -Parent) 'Weave.Windows.exe'
 Need ($exe.StartsWith($install+'\versions\',[StringComparison]::OrdinalIgnoreCase)) 'Exact owned installed GUI path.'
 $actual=(Get-Item -LiteralPath $exe).VersionInfo.ProductVersion.Split('+')[0]
 Need ($actual-in@($version,($version+'.0'))) 'Wrong installed GUI version.'
 return $exe
}
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
$U=[System.Windows.Automation.AutomationElement];$T=[System.Windows.Automation.ControlType];$S=[System.Windows.Automation.TreeScope]
function Window([Diagnostics.Process]$p){
 try{
  $p.Refresh()
  if($p.HasExited-or$p.MainWindowHandle-eq[IntPtr]::Zero){return $null}
  $handle=$p.MainWindowHandle
 }catch [InvalidOperationException]{return $null}
 $w=$U::FromHandle($handle)
 Need ($null-ne$w-and$w.Current.ProcessId-eq$p.Id) 'Exact owned GUI window.'
 return $w
}
function Wait-Peer([Diagnostics.Process]$p,$property,[string]$value,[bool]$enabled,[int]$seconds=45,[bool]$scroll=$false,[string]$control=''){
 $deadline=[DateTime]::UtcNow.AddSeconds($seconds);$scrolled=$false
 while([DateTime]::UtcNow-lt$deadline){
  try{
   $w=Window $p
   if($w){
    $condition=[System.Windows.Automation.PropertyCondition]::new($property,$value)
    $matches=@($w.FindAll($S::Descendants,$condition)|Where-Object {$_.Current.ProcessId-eq$p.Id-and(!$enabled-or$_.Current.IsEnabled)-and([string]::IsNullOrEmpty($control)-or$_.Current.ControlType.ProgrammaticName-ceq$control)})
    $visible=@($matches|Where-Object {!$_.Current.IsOffscreen})
    if($visible.Count-ge1-and!$enabled){return $visible[0]} # read-only existence check
    if($visible.Count-eq1){return $visible[0]}
    if($visible.Count-gt1){
     $same=$true
     foreach($item in $visible){if(![System.Windows.Automation.Automation]::Compare($visible[0],$item)){$same=$false}}
     if($same){return $visible[0]}
    }
    Need ($visible.Count-le1) ('Ambiguous actual UI peer: '+$value)
    if($scroll-and!$scrolled-and$matches.Count-eq1){
     $raw=$null
     if($matches[0].TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$raw)){
      $null=$p.Handle
      Need (!$p.HasExited-and$matches[0].Current.ProcessId-eq$p.Id-and$matches[0].Current.IsEnabled) 'Owned scroll peer changed.'
      ([System.Windows.Automation.ScrollItemPattern]$raw).ScrollIntoView();$scrolled=$true
     }
    }
   }
  }catch [System.Windows.Automation.ElementNotAvailableException]{}
  Start-Sleep -Milliseconds 100
 }
 throw ('Owned native peer did not appear: '+$value)
}
function Assert-OwnedLivePeer($peer,[Diagnostics.Process]$p){
 # Retain the process handle and recheck the live UI peer immediately before
 # input. A retired UI element or PID must not acquire a later process.
 $null=$p.Handle
 Need (!$p.HasExited-and$peer.Current.ProcessId-eq$p.Id-and$peer.Current.IsEnabled-and!$peer.Current.IsOffscreen) 'Native input owner is no longer current.'
}
function Invoke-OwnedPeer($peer,[Diagnostics.Process]$p){
 Assert-OwnedLivePeer $peer $p
 ([System.Windows.Automation.InvokePattern]$peer.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)).Invoke()
}
function Select-Nav([Diagnostics.Process]$p,[string]$id){
 $peer=Wait-Peer $p $U::AutomationIdProperty $id $true 45 $false 'ControlType.RadioButton'
 Assert-OwnedLivePeer $peer $p
 $pattern=[System.Windows.Automation.SelectionItemPattern]$peer.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern)
 $pattern.Select();Need ($pattern.Current.IsSelected) 'Owned native navigation failed.'
}
$oldGui=$null;$newGui=$null;$installerActive=$false
try{
 # The old client separately fetches and verifies the same public pointer with its embedded key.
 $feed=Join-Path $out 'public-feed.txt'
 Invoke-WebRequest 'https://raw.githubusercontent.com/sundaysebasidian-byte/weave-client/windows-feed/stable-v2.txt' -OutFile $feed
 Need ((Get-Item -LiteralPath $feed).Length-le4096-and(Get-FileHash -LiteralPath $feed -Algorithm SHA256).Hash.ToLowerInvariant()-ceq$FeedSha) 'Current public feed mismatch.'
 $priorName="Weave-Windows-$PriorVersion-x64-Setup.exe"
 $prior=Join-Path $env:RUNNER_TEMP $priorName
 Need (!(Test-Path -LiteralPath $prior)) 'Fresh prior download path.'
 Invoke-WebRequest "https://github.com/sundaysebasidian-byte/weave-client/releases/download/windows-v$PriorVersion/$priorName" -OutFile $prior
 Verify-Signed $prior $PriorBytes $PriorSha $PriorSigner
 Invoke-FixtureSetup $prior 'prior'
 $oldExe=Active-Gui $PriorVersion
 Mark 'prior-signed-installed' @{version=$PriorVersion;sha256=$PriorSha;bytes=$PriorBytes}
 # Only the disposable runner's fresh default profile; never an existing or personal profile.
 $seed=Join-Path $env:RUNNER_TEMP ('ota-seed-'+[Guid]::NewGuid().ToString('N'))
 dotnet publish (Join-Path $root 'tests\Weave.MeasureSeed\Weave.MeasureSeed.csproj') -c Release -r win-x64 --self-contained false -o $seed
 Need ($LASTEXITCODE-eq0) 'Synthetic library seeder build failed.'
 & (Join-Path $seed 'Weave.MeasureSeed.exe') $data 9 0 proxy idle
 Need ($LASTEXITCODE-eq0) 'Synthetic idle library seeding failed.'
 [IO.File]::WriteAllText((Join-Path $data 'windows-update-preference'),'0')
 [IO.File]::WriteAllText((Join-Path $data 'language.txt'),'en')
 [IO.File]::WriteAllText((Join-Path $data 'appearance.txt'),'v3:0:light')
 [IO.File]::WriteAllText((Join-Path $data 'close-behavior.txt'),'exit')
 $vault=Join-Path $data 'subscriptions.bin'
 $oldGui=Start-Process -FilePath $oldExe -WorkingDirectory (Split-Path $oldExe -Parent) -PassThru
 $null=$oldGui.Handle
 Select-Nav $oldGui 'Nav1'
 $null=Wait-Peer $oldGui $U::NameProperty '性能测量' $false
 $vaultHash=(Get-FileHash -LiteralPath $vault -Algorithm SHA256).Hash.ToLowerInvariant()
 Select-Nav $oldGui 'Nav3'
 # The update row is at the bottom of the real settings page. Scroll only
 # its exact named owner if the native UIA peer offers the standard pattern.
 $settingsWindow=Window $oldGui
 $scrollCondition=[System.Windows.Automation.PropertyCondition]::new($U::AutomationIdProperty,'ContentScroll')
 $scrollPeers=@($settingsWindow.FindAll($S::Descendants,$scrollCondition)|Where-Object {$_.Current.ProcessId-eq$oldGui.Id-and!$_.Current.IsOffscreen})
 if($scrollPeers.Count-eq1){
  $raw=$null
  if($scrollPeers[0].TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$raw)){
   $scrollPattern=[System.Windows.Automation.ScrollPattern]$raw
   if($scrollPattern.Current.VerticallyScrollable){
    Assert-OwnedLivePeer $scrollPeers[0] $oldGui
    $scrollPattern.SetScrollPercent([System.Windows.Automation.ScrollPattern]::NoScroll,100)
   }
  }
 }
 $check=Wait-Peer $oldGui $U::AutomationIdProperty 'ManualWindowsUpdateButton' $true 45 $true 'ControlType.Button'
 Invoke-OwnedPeer $check $oldGui
 $null=Wait-Peer $oldGui $U::NameProperty "Update available: $CurrentVersion" $false
 $confirm=Wait-Peer $oldGui $U::NameProperty 'Download and install' $true 45 $false 'ControlType.Button'
 Mark 'old-client-offered-current' @{version=$CurrentVersion}
 $downloadAt=Get-Date
 $installerActive=$true # handoff may now be in flight, even if not yet observed
 Invoke-OwnedPeer $confirm $oldGui

 # Prove the actual old client's staged public payload and its owned launch.
 $cache=Join-Path $data 'windows-updates'
 $until=[DateTime]::UtcNow.AddMinutes(11)
 $stage=$null;$installerRoot=$null
 while([DateTime]::UtcNow-lt$until){
  if(Test-Path -LiteralPath $cache){
   $dirs=@(Get-ChildItem -LiteralPath $cache -Directory)
   Need ($dirs.Count-le1) 'Unexpected multiple stage directories.'
   if($dirs.Count-eq1){
    $guid=[Guid]::Empty
    Need ([Guid]::TryParseExact($dirs[0].Name,'N',[ref]$guid)) 'Invalid stage directory.'
    $stage=Join-Path $dirs[0].FullName 'Weave-Setup.exe'
    if(Test-Path -LiteralPath $stage){
     $found=@(Get-CimInstance Win32_Process -Filter "Name='Weave-Setup.exe'"|Where-Object {$_.ExecutablePath-ieq$stage-and$_.CreationDate-ge$downloadAt})
     Need ($found.Count-le1) 'Ambiguous owned staged installer.'
     if($found.Count-eq1){$installerRoot=$found[0];break}
    }
   }
  }
  Start-Sleep -Milliseconds 250
 }
 Need ($null-ne$installerRoot-and$null-ne$stage) 'Old client did not launch the exact staged installer.'
 $installerActive=$true
 Need ($installerRoot.CommandLine-match '(?i)(?:^|\s)/WEAVEUPDATE(?:\s|$)') 'Not the actual update invocation.'
 Verify-Signed $stage $CurrentBytes $CurrentSha $CurrentSigner
 Mark 'old-client-public-download-and-launch' @{version=$CurrentVersion;sha256=$CurrentSha;bytes=$CurrentBytes}
 # Only the exact staged executable and contemporaneous descendant processes
 # can own wizard input. Do not interact with UAC, unknown windows or global UI.
 # The Win32 launch PID can be a stub. A process-scoped top-level UIA window
 # is authoritative even if Process.MainWindowHandle has not selected it.
 $owned=@{};$owned[[uint32]$installerRoot.ProcessId]=$installerRoot.CreationDate
 $seenNative=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
 $currentUser=[Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
 $runnerSession=[Diagnostics.Process]::GetCurrentProcess().SessionId
 Mark 'owned-wizard-context' @{runnerSession=$runnerSession;runnerAdminToken=$currentUser.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator);launchPid=$installerRoot.ProcessId;launchSession=$installerRoot.SessionId}
 function Observe-OwnedWizard([string]$category,[hashtable]$facts){
  $key=$category+' '+(ConvertTo-Json -InputObject $facts -Depth 4 -Compress)
  if($seenNative.Count-lt60-and$seenNative.Add($key)){Mark $category $facts}
 }
 function Get-OwnedTopWindows([Diagnostics.Process]$p){
  $null=$p.Handle
  if($p.HasExited){return @()}
  $condition=[System.Windows.Automation.PropertyCondition]::new($U::ProcessIdProperty,$p.Id)
  @($U::RootElement.FindAll($S::Children,$condition)|Where-Object {$_.Current.ProcessId-eq$p.Id-and!$_.Current.IsOffscreen})
 }
 $invoked=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
 $until=[DateTime]::UtcNow.AddMinutes(5)
 while([DateTime]::UtcNow-lt$until){
  $processes=@(Get-CimInstance Win32_Process)
  do{
   $added=$false
   foreach($proc in $processes){
    $pidKey=[uint32]$proc.ProcessId;$parentKey=[uint32]$proc.ParentProcessId
    # Only link a child to a currently observed parent with unchanged creation time.
    if(!$owned.ContainsKey($pidKey)-and$owned.ContainsKey($parentKey)-and
       $proc.Name-in@('Weave-Setup.exe','Weave-Setup.tmp','Weave.Setup.exe')){
     $parent=@($processes|Where-Object {$_.ProcessId-eq$parentKey-and$_.CreationDate-eq$owned[$parentKey]})
     if($parent.Count-eq1-and$proc.CreationDate-ge$parent[0].CreationDate){
      $owned[$pidKey]=$proc.CreationDate;$added=$true
     }
    }
   }
  }while($added)
  $live=@($processes|Where-Object {$owned.ContainsKey([uint32]$_.ProcessId)-and$owned[[uint32]$_.ProcessId]-eq$_.CreationDate})
  # Diagnostic only: report direct, contemporaneous child names of an exact
  # live owner even if the child is not eligible for native input.
  foreach($child in $processes){
   $parentKey=[uint32]$child.ParentProcessId
   if(!$owned.ContainsKey($parentKey)){continue}
   $parent=@($live|Where-Object {$_.ProcessId-eq$parentKey-and$_.CreationDate-eq$owned[$parentKey]})
   if($parent.Count-eq1-and$child.CreationDate-ge$parent[0].CreationDate){
    Observe-OwnedWizard 'owned-wizard-child' @{name=$child.Name;pid=$child.ProcessId;parentPid=$parentKey;session=$child.SessionId;eligible=$owned.ContainsKey([uint32]$child.ProcessId)}
   }
  }
  if($live.Count-eq0){$installerActive=$false;break}
  $actions=@()
  foreach($proc in $live){
   $p=Get-Process -Id $proc.ProcessId -ErrorAction SilentlyContinue
   if(!$p){continue}
   try{
    # Only UIA top-level windows of the exact owned, still-live process.
    # No input to other processes, secure desktop or any unrecognized caption.
    $windows=@(Get-OwnedTopWindows $p)
    $main=Window $p
    if($main-and!(@($windows|Where-Object {[System.Windows.Automation.Automation]::Compare($_,$main)}).Count)){$windows+=@($main)}
    Observe-OwnedWizard 'owned-wizard-windows' @{name=$proc.Name;pid=$p.Id;session=$p.SessionId;mainHandle=($p.MainWindowHandle-ne[IntPtr]::Zero);captions=@($windows|ForEach-Object {$_.Current.Name}|Select-Object -First 8)}
    $eligible=@($windows|Where-Object {$_.Current.Name-match 'Weave'-and$_.Current.Name-match 'Setup'-and$_.Current.ProcessId-eq$p.Id})
    if($eligible.Count-ne1){continue}
    $w=$eligible[0]
    $condition=[System.Windows.Automation.PropertyCondition]::new($U::ControlTypeProperty,$T::Button)
    $buttons=@($w.FindAll($S::Descendants,$condition)|Where-Object {$_.Current.ProcessId-eq$p.Id})
    Observe-OwnedWizard 'owned-wizard-buttons' @{pid=$p.Id;buttons=@($buttons|Select-Object -First 16|ForEach-Object {@{name=$_.Current.Name;enabled=$_.Current.IsEnabled;visible=!$_.Current.IsOffscreen}})}
    foreach($button in $buttons){
     if($button.Current.ProcessId-ne$p.Id-or!$button.Current.IsEnabled-or$button.Current.IsOffscreen){continue}
     $label=$button.Current.Name.Replace('&','').Trim()
     if($label-in@('Next >','Next','Install','Finish')){
      $key=if($label-in@('Next','Next >')){'Next'}else{$label}
      if(!$invoked.Contains($key)){$actions+=@{peer=$button;action=$key;process=$p;created=$proc.CreationDate}}
     }
    }
   }catch [System.Windows.Automation.ElementNotAvailableException]{}
  }
  Need ($actions.Count-le1) 'Ambiguous owned installer wizard action.'
  if($actions.Count-eq1){
   $action=$actions[0]
   $null=$invoked.Add($action.action)
   $pidKey=[uint32]$action.process.Id
   $null=$action.process.Handle
   $identity=@(Get-CimInstance Win32_Process -Filter "ProcessId=$pidKey")
   Need ($identity.Count-eq1-and$identity[0].CreationDate-eq$action.created-and
         $owned.ContainsKey($pidKey)-and$owned[$pidKey]-eq$action.created) 'Installer input process identity changed.'
   Invoke-OwnedPeer $action.peer $action.process
   Mark 'owned-wizard-action' @{action=$action.action}
  }
  Start-Sleep -Milliseconds 250
 }
 Mark 'owned-wizard-terminal-observation' @{installerActive=$installerActive;invoked=@($invoked);oldGuiExited=$oldGui.HasExited}
 Need (!$installerActive-and$invoked.Contains('Install')) 'Owned interactive update wizard did not complete.'
 Need ($oldGui.WaitForExit(30000)-and$oldGui.ExitCode-eq0) 'Released app did not exit normally for update.'
 $newExe=Active-Gui $CurrentVersion
 Need ($newExe-ine$oldExe) 'Active installed path did not change.'
 $until=[DateTime]::UtcNow.AddSeconds(45)
 while([DateTime]::UtcNow-lt$until){
  $found=@(Get-Process Weave.Windows -ErrorAction SilentlyContinue|Where-Object {$_.Path-ieq$newExe})
  Need ($found.Count-le1) 'Ambiguous new GUI relaunch.'
  if($found.Count-eq1-and(Window $found[0])){$newGui=$found[0];$null=$newGui.Handle;break}
  Start-Sleep -Milliseconds 250
 }
 Need ($null-ne$newGui) 'Committed update did not relaunch the exact new GUI.'
 Select-Nav $newGui 'Nav1'
 $null=Wait-Peer $newGui $U::NameProperty '性能测量' $false
 Need ((Get-FileHash -LiteralPath $vault -Algorithm SHA256).Hash.ToLowerInvariant()-ceq$vaultHash) 'Synthetic encrypted library did not remain byte-identical.'
 Need ((Get-Content -LiteralPath (Join-Path $data 'language.txt') -Raw).Trim()-ceq'en'-and
       (Get-Content -LiteralPath (Join-Path $data 'appearance.txt') -Raw).Trim()-ceq'v3:0:light') 'Synthetic preferences changed.'
 Mark 'current-installed-relaunched-and-data-preserved' @{prior=$PriorVersion;current=$CurrentVersion;libraryByteIdentical=$true}
 Need ($newGui.CloseMainWindow()-and$newGui.WaitForExit(30000)) 'New owned GUI did not close.'
 Invoke-FixtureSetup (Join-Path $install 'unins000.exe') 'cleanup'
 Mark 'SIGNED_OLD_CLIENT_OTA_PASS'
}catch{
 Mark 'SIGNED_OLD_CLIENT_OTA_HOLD' @{errorType=$_.Exception.GetType().Name}
 throw
}finally{
 # The standard hosted VM is disposable. Never force another installer
 # or uninstall while an actual update operation may still be running.
 if(!$installerActive){
  foreach($p in @($oldGui,$newGui)){
   if($p-and!$p.HasExited){$null=$p.CloseMainWindow();$null=$p.WaitForExit(10000)}
  }
 }
}
