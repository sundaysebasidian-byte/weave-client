# Fresh actual hosted WinUI workflow, no demo/seed/test-specific product hook.
#Requires -Version 7.4
param([Parameter(Mandatory)][string]$AppPath,[Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
function Need([bool]$ok,[string]$why){if(!$ok){throw $why}}
Need ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_REPOSITORY-ceq'sundaysebasidian-byte/weave-client') 'Only exact disposable hosted Windows repo'
$exe=(Get-Item -LiteralPath $AppPath).FullName
Need ((Get-Item -LiteralPath $exe).VersionInfo.ProductVersion.Split('+')[0] -in @('0.5.15','0.5.15.0')) 'Exact new portable product GUI'
$install=Split-Path $exe -Parent;$workspace=[IO.Path]::GetFullPath($env:GITHUB_WORKSPACE)
Need ($install-ieq(Join-Path $workspace 'windows\artifacts\x64')) 'Exact hosted portable binary'
$out=[IO.Path]::GetFullPath($OutputDirectory)
Need ($out-ieq(Join-Path $workspace 'windows\artifacts\named-group-journey')-and!(Test-Path -LiteralPath $out)) 'Fresh exact synthetic evidence folder'
$root=Join-Path $env:RUNNER_TEMP ('weave-named-journey-'+[Guid]::NewGuid().ToString('N'))
Need (!(Test-Path -LiteralPath $root)) 'Fresh synthetic local data root'
New-Item -ItemType Directory -Path $out,$root|Out-Null
[IO.File]::WriteAllText((Join-Path $root 'close-behavior.txt'),'exit')
[IO.File]::WriteAllText((Join-Path $root 'windows-update-preference'),'0')
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes,WindowsBase,System.Windows.Forms,System.Drawing
$U=[System.Windows.Automation.AutomationElement];$Type=[System.Windows.Automation.ControlType]
$ButtonType=$Type::Button;$EditType=$Type::Edit;$ListItemType=$Type::ListItem
Add-Type -Namespace WeaveDogfood -Name Native -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(System.IntPtr hwnd,out uint pid);
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern System.IntPtr GetForegroundWindow();
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern bool SetForegroundWindow(System.IntPtr hwnd);
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern bool SetWindowPos(System.IntPtr h,System.IntPtr after,int x,int y,int cx,int cy,uint flags);
'@
$names=@('WEAVE_DATA_ROOT','WEAVE_PREVIEW_LANGUAGE','WEAVE_UI_CAPTURE','WEAVE_PREVIEW_DEMO','WEAVE_PREVIEW_LIBRARY','WEAVE_PREVIEW_STATE','WEAVE_UI_SELF_TEST','WEAVE_PREVIEW_PAGE')
$before=@{};foreach($n in $names){$before[$n]=[Environment]::GetEnvironmentVariable($n)}
$gui=$null;$stage='initial';$success=$false;$results=[Collections.Generic.List[object]]::new()
function Mark([string]$name,[hashtable]$fields=@{}){
 $row=[ordered]@{stage=$name;utc=[DateTime]::UtcNow.ToString('o')}
 foreach($k in $fields.Keys){$row[$k]=$fields[$k]}
 $results.Add([pscustomobject]$row)
 ConvertTo-Json -InputObject @($results.ToArray()) -Depth 6|Set-Content -LiteralPath (Join-Path $out 'named-group-rows.json')
}
function ReadWindow{
 $gui.Refresh();Need (!$gui.HasExited -and $gui.MainWindowHandle-ne [IntPtr]::Zero) 'Owned application window unavailable'
 $w=$U::FromHandle($gui.MainWindowHandle)
 Need ($null-ne $w -and $w.Current.ProcessId-eq $gui.Id) 'Exact owned native GUI window'
 $w
}
function PeerSignature($e){
 $r=$e.Current.BoundingRectangle
 return [ordered]@{pid=$e.Current.ProcessId;id=[string]$e.Current.AutomationId;name=[string]$e.Current.Name;type=$e.Current.ControlType.ProgrammaticName;enabled=$e.Current.IsEnabled;offscreen=$e.Current.IsOffscreen;x=$r.X;y=$r.Y;w=$r.Width;h=$r.Height}
}
function SamePeerShape($a,$b){
 foreach($k in @('pid','id','name','type','enabled','offscreen','x','y','w','h')){if($a[$k]-cne$b[$k]){return $false}}
 return $true
}
$peerEvidence=[Collections.Generic.List[object]]::new()
function ResolvePeer($peers,[string]$label){
 $rows=@($peers);Need ($rows.Count-gt0) 'Actual native peer resolution requires candidates'
 $first=$rows[0];$sig=PeerSignature $first
 Need ($sig.pid-eq$gui.Id-and!$sig.offscreen) 'Actual owned visible native peer'
 if($rows.Count-eq1){return $first}
 # WinUI may project the same popup descendants twice in Raw UIA. Do not
 # infer identity from a matching label alone. Only an exact owned runtime
 # identity or one physically coincident same-semantic screen hit may pass.
 $sameIdentity=$true
 foreach($e in $rows){$s=PeerSignature $e;Need (SamePeerShape $sig $s) ('Ambiguous distinct live native peers: '+$label);if(![System.Windows.Automation.Automation]::Compare($first,$e)){$sameIdentity=$false}}
 $mode='same-runtime-identity';$chosen=$first
 if(!$sameIdentity){
  Need ($sig.w-gt0-and$sig.h-gt0) ('Ambiguous native geometry: '+$label)
  $p=[Windows.Point]::new($sig.x+$sig.w/2,$sig.y+$sig.h/2)
  $hit=$U::FromPoint($p);$walk=[System.Windows.Automation.TreeWalker]::RawViewWalker;$chosen=$null
  for($i=0;$i-lt32-and$null-ne$hit;$i++){
   if($hit.Current.ProcessId-ne$gui.Id){break}
   if(SamePeerShape $sig (PeerSignature $hit)){$chosen=$hit;break}
   $hit=$walk.GetParent($hit)
  }
  Need ($null-ne$chosen) ('No unique owned physical native hit: '+$label)
  $mode='coincident-owned-physical-hit'
 }
 $peerEvidence.Add([ordered]@{label=$label;candidateCount=$rows.Count;mode=$mode;shape=$sig})
 [IO.File]::WriteAllText((Join-Path $out 'named-group-peer-readbacks.json'),(ConvertTo-Json -InputObject @($peerEvidence.ToArray()) -Depth 8),[Text.UTF8Encoding]::new($false))
 return $chosen
}
function WaitElement([string]$property,[string]$value,$control=$null,[int]$ms=10000,[bool]$enabled=$true){
 $deadline=[DateTime]::UtcNow.AddMilliseconds($ms)
 do{
  try{
   $rootElement=ReadWindow
   $prop=if($property-ceq'Id'){$U::AutomationIdProperty}else{$U::NameProperty}
   $condition=[System.Windows.Automation.PropertyCondition]::new($prop,$value)
   $rows=@($rootElement.FindAll([System.Windows.Automation.TreeScope]::Descendants,$condition))
   if(!$rows.Count){
    # Popup menus/dialogs can have separate native roots. Enumerate only
    # this installed process's top-level UIA owners, never unrelated apps.
    $owned=[System.Windows.Automation.PropertyCondition]::new($U::ProcessIdProperty,$gui.Id)
    $tops=$U::RootElement.FindAll([System.Windows.Automation.TreeScope]::Children,$owned)
    $rows=@(foreach($top in $tops){$top.FindAll([System.Windows.Automation.TreeScope]::Descendants,$condition)|ForEach-Object{$_}})
   }
   $matches=@($rows| Where-Object { $_.Current.ProcessId -eq $gui.Id -and (!$enabled -or $_.Current.IsEnabled) -and ($null-eq$control -or $_.Current.ControlType -eq $control) })
   $visible=@($matches|Where-Object {-not $_.Current.IsOffscreen})
   if($visible.Count-gt0){return (ResolvePeer $visible $value)}
   if($matches.Count-eq 1){
    $scroll=$null
    if($matches[0].TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$scroll)){$scroll.ScrollIntoView()}
    else{
     $walk=[System.Windows.Automation.TreeWalker]::RawViewWalker;$ancestor=$matches[0];$ownedContent=$null
     for($i=0;$i-lt 32-and$null-ne$ancestor;$i++){
      Need ($ancestor.Current.ProcessId-eq$gui.Id) 'Foreign scroll ancestor rejected'
      if($ancestor.Current.AutomationId-cin@('ContentScroll','NamedGroupEditorScroll')){$ownedContent=$ancestor;break}
      $ancestor=$walk.GetParent($ancestor)
     }
     if($null-ne$ownedContent-and$ownedContent.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$scroll)){
      if($scroll.Current.VerticallyScrollable){
       $r=$matches[0].Current.BoundingRectangle;$v=$ownedContent.Current.BoundingRectangle
       $delta=if(($r.Height-gt0-and$r.Bottom-le$v.Top)-or($r.Height-le0-and$scroll.Current.VerticalScrollPercent-ge99)){[System.Windows.Automation.ScrollAmount]::SmallDecrement}else{[System.Windows.Automation.ScrollAmount]::SmallIncrement}
       $scroll.Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,$delta)
      }
     }
    }
   }
  }catch [System.Windows.Automation.ElementNotAvailableException] {}
  Start-Sleep -Milliseconds 50
 }while([DateTime]::UtcNow-lt $deadline)
 throw ('Expected native control not found: '+$property+' '+$value)
}
function Pattern($element,$pattern){
 $v=$null;Need ($element.TryGetCurrentPattern($pattern,[ref]$v)) ('UIA pattern absent: '+$pattern.ProgrammaticName)
 return ,$v
}
function InvokePeer($e){(Pattern $e ([System.Windows.Automation.InvokePattern]::Pattern)).Invoke()}
function Navigate([string]$id){(Pattern (WaitElement Id $id $null) ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()}
$inputEvidence=[Collections.Generic.List[object]]::new()
function InputCanonical([string]$content,[bool]$multiline){
 if(!$multiline){return $content}
 $text=$content.Replace("`r`n","`n").Replace("`r","`n")
 # WinUI's native multiline provider may expose one terminal line separator.
 # Preserve every interior character and every nonterminal separator.
 if($text.EndsWith("`n",[StringComparison]::Ordinal)){$text=$text.Substring(0,$text.Length-1)}
 return $text
}
function ValuePeer([string]$id,[string]$value,[bool]$multiline=$false){
 $p=Pattern (WaitElement Id $id $EditType) ([System.Windows.Automation.ValuePattern]::Pattern)
 Need (!$p.Current.IsReadOnly) 'Actual native editable text field'
 $expected=InputCanonical $value $multiline;$actual='';$mode='value';$matched=$false
 # One explicit write, never repeatedly overwrite while polling. UIA may
 # return its pre-write cache until the WinUI dispatcher commits the edit.
 $inputValue=if($multiline){$value.Replace("`r`n","`n").Replace("`r","`n").Replace("`n","`r`n")}else{$value}
 $p.SetValue($inputValue)
 $until=[DateTime]::UtcNow.AddSeconds(5)
 do{
  $fresh=WaitElement Id $id $EditType 1000
  $v=Pattern $fresh ([System.Windows.Automation.ValuePattern]::Pattern)
  $actual=InputCanonical ([string]$v.Current.Value) $multiline
  if($actual-ceq$expected){$matched=$true;break}
  if($multiline){
   $tp=$null
   if($fresh.TryGetCurrentPattern([System.Windows.Automation.TextPattern]::Pattern,[ref]$tp)){
    $text=InputCanonical ([string]$tp.DocumentRange.GetText(-1)) $true
    if($text-ceq$expected){$matched=$true;$mode='text-pattern';$actual=$text;break}
   }
  }
  Start-Sleep -Milliseconds 50
 }while([DateTime]::UtcNow-lt$until)
 $sha={param([string]$v)[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($v))).ToLowerInvariant()}
 $inputEvidence.Add([ordered]@{field=$id;multiline=$multiline;readback=$mode;matched=$matched;expectedChars=$expected.Length;actualChars=$actual.Length;expectedSHA256=(&$sha $expected);actualSHA256=(&$sha $actual)})
 [IO.File]::WriteAllText((Join-Path $out 'named-group-input-readbacks.json'),(ConvertTo-Json -InputObject @($inputEvidence.ToArray()) -Depth 6),[Text.UTF8Encoding]::new($false))
 Need $matched ('Actual native field content did not match: '+$id+' expected/observed chars '+$expected.Length+'/'+$actual.Length)
}
function Frame([string]$name){
 # Actual normal installed window, no synthetic rendering or scene override.
 $w=ReadWindow;$r=$w.Current.BoundingRectangle;$handle=$gui.MainWindowHandle
 [uint32]$owner=0
 Need ([WeaveDogfood.Native]::GetWindowThreadProcessId($handle,[ref]$owner)-ne 0-and$owner-eq$gui.Id) 'Owned actual screenshot window'
 if([WeaveDogfood.Native]::GetForegroundWindow()-ne$handle){$null=[WeaveDogfood.Native]::SetForegroundWindow($handle);Start-Sleep -Milliseconds 150}
 # A black/wrong desktop must not be treated as actual optics. UIA and data
 # observations still remain available if the hosted desktop will not focus.
 if([WeaveDogfood.Native]::GetForegroundWindow()-ne$handle){return @{observed=$false;reason='owned-window-not-foreground'}}
 Need ($r.Width-ge 200-and$r.Height-ge 200) 'Actual native window bounds'
 $bm=[Drawing.Bitmap]::new([int]$r.Width,[int]$r.Height);$g=[Drawing.Graphics]::FromImage($bm)
 try{$g.CopyFromScreen([int]$r.X,[int]$r.Y,0,0,$bm.Size);$p=Join-Path $out ('named-group-'+$name+'.png');$bm.Save($p);return @{observed=$true;sha256=(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant();width=$bm.Width;height=$bm.Height}}
 catch [System.ComponentModel.Win32Exception]{return @{observed=$false;reason='native-capture-failed'}}
 finally {$g.Dispose();$bm.Dispose()}
}

function NewGui{
 $env:WEAVE_DATA_ROOT=$root;$env:WEAVE_PREVIEW_LANGUAGE='en';$env:WEAVE_UI_CAPTURE=Join-Path $out ('ready-'+[Guid]::NewGuid().ToString('N')+'.png')
 foreach($n in ('WEAVE_PREVIEW_DEMO','WEAVE_PREVIEW_LIBRARY','WEAVE_PREVIEW_STATE','WEAVE_UI_SELF_TEST','WEAVE_PREVIEW_PAGE')){[Environment]::SetEnvironmentVariable($n,$null)}
 $p=Start-Process -FilePath $exe -WorkingDirectory $install -PassThru
 $d=[DateTime]::UtcNow.AddSeconds(30)
 do{
  $p.Refresh();Need (!$p.HasExited) 'Normal named group app exited prematurely'
  if($p.MainWindowHandle-ne[IntPtr]::Zero-and(Test-Path -LiteralPath ($env:WEAVE_UI_CAPTURE+'.ready'))){
   [uint32]$ownerPid=0;$null=[WeaveDogfood.Native]::GetWindowThreadProcessId($p.MainWindowHandle,[ref]$ownerPid)
   Need ($ownerPid-eq$p.Id) 'Exact own portable GUI before hosted fit'
   $area=[System.Windows.Forms.Screen]::FromHandle($p.MainWindowHandle).WorkingArea
   $w=[Math]::Min($area.Width-24,980);$h=[Math]::Min($area.Height-24,680)
   Need ($w-ge760-and$h-ge600) 'Actual hosted work area is sufficient'
   $null=[WeaveDogfood.Native]::SetWindowPos($p.MainWindowHandle,[IntPtr]::Zero,$area.X+12,$area.Y+12,$w,$h,0x14)
   Start-Sleep -Milliseconds 250;return $p
  }
  Start-Sleep -Milliseconds 100
 }while([DateTime]::UtcNow-lt$d)
 if(!$p.HasExited){$p.Kill($true);$null=$p.WaitForExit(10000)};throw 'Actual GUI not ready'
}
function SelectItem($e){(Pattern $e ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()}
$comboEvidence=[Collections.Generic.List[object]]::new()
function ChooseCombo([string]$id,[string]$option){
 $e=WaitElement Id $id;$p=Pattern $e ([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
 if($p.Current.ExpandCollapseState-ne[System.Windows.Automation.ExpandCollapseState]::Expanded){$p.Expand()}
 # Direct also exists in the page-level routing control. Match only the
 # expanded route picker and retain the same ownership and alias checks.
 if($id-ceq'RouteTargetModeComboBox'){
  $deadline=[DateTime]::UtcNow.AddSeconds(8)
  $condition=[System.Windows.Automation.PropertyCondition]::new($U::NameProperty,$option)
  do{
   $owner=WaitElement Id $id $Type::ComboBox 1500
   $rows=@($owner.FindAll([System.Windows.Automation.TreeScope]::Descendants,$condition) | Where-Object {
    $_.Current.ProcessId-eq$gui.Id-and$_.Current.ControlType-eq$ListItemType-and$_.Current.IsEnabled-and!$_.Current.IsOffscreen
   })
   if($rows.Count){break}
   Start-Sleep -Milliseconds 80
  }while([DateTime]::UtcNow-lt$deadline)
  Need ($rows.Count-gt0) ('Missing option in expanded exit picker: '+$option)
  SelectItem (ResolvePeer $rows $option)
 }else{SelectItem (WaitElement Name $option $ListItemType)}
 $until=[DateTime]::UtcNow.AddSeconds(6);$actual='';$matched=$false
 do{
  try{
   $fresh=WaitElement Id $id $Type::ComboBox 1000
   $selection=Pattern $fresh ([System.Windows.Automation.SelectionPattern]::Pattern)
   $selected=@($selection.Current.GetSelection())
   if($selected.Count-eq1-and$selected[0].Current.ProcessId-eq$gui.Id){$actual=[string]$selected[0].Current.Name;if($actual-ceq$option){$matched=$true;break}}
  }catch [System.Windows.Automation.ElementNotAvailableException]{}
  Start-Sleep -Milliseconds 60
 }while([DateTime]::UtcNow-lt$until)
 $comboEvidence.Add([ordered]@{field=$id;expected=$option;observed=$actual;matched=$matched})
 [IO.File]::WriteAllText((Join-Path $out 'named-group-combo-readbacks.json'),(ConvertTo-Json -InputObject @($comboEvidence.ToArray()) -Depth 5),[Text.UTF8Encoding]::new($false))
 Need $matched ('Actual native selected option readback mismatch: '+$id)
 # SelectionItem may select without closing the actual popup; ensure the
 # owned control is collapsed before another list/click and re-observe state.
 $fresh=WaitElement Id $id $Type::ComboBox
 $expand=Pattern $fresh ([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
 if($expand.Current.ExpandCollapseState-eq[System.Windows.Automation.ExpandCollapseState]::Expanded){$expand.Collapse()}
 $deadline=[DateTime]::UtcNow.AddSeconds(5)
 do{
  $fresh=WaitElement Id $id $Type::ComboBox 1000
  $expand=Pattern $fresh ([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
  if($expand.Current.ExpandCollapseState-eq[System.Windows.Automation.ExpandCollapseState]::Collapsed){return}
  Start-Sleep -Milliseconds 60
 }while([DateTime]::UtcNow-lt$deadline)
 throw ('Actual native dropdown did not close: '+$id)
}
function ExactRow([string]$list,[string]$label,[bool]$prefix=$false){
 $deadline=[DateTime]::UtcNow.AddSeconds(10)
 do{
  try{
   $parent=WaitElement Id $list;$condition=[System.Windows.Automation.PropertyCondition]::new($U::ControlTypeProperty,$ListItemType)
   $rows=@($parent.FindAll([System.Windows.Automation.TreeScope]::Descendants,$condition)|Where-Object{$_.Current.ProcessId-eq$gui.Id})
   $matches=@(foreach($r in $rows){
    $names=@($r.Current.Name)
    $texts=$r.FindAll([System.Windows.Automation.TreeScope]::Descendants,[System.Windows.Automation.PropertyCondition]::new($U::ControlTypeProperty,$Type::Text))
    foreach($textPeer in $texts){if($textPeer.Current.ProcessId-eq$gui.Id){$names+=@($textPeer.Current.Name)}}
    if(@($names|Where-Object{if($prefix){!([string]::IsNullOrEmpty($_))-and$_.StartsWith($label,[StringComparison]::Ordinal)}else{$_-ceq$label}}).Count){$r}
   })
   $visibleRows=@($matches|Where-Object {-not $_.Current.IsOffscreen})
   if($visibleRows.Count-gt0){return (ResolvePeer $visibleRows ($list+' / '+$label))}
   Need ($matches.Count-le1) 'Exact offscreen named group list item ambiguity'
   if($matches.Count-eq1){
    $row=$matches[0]
    if($row.Current.IsOffscreen){
     $scroll=$null
     if($row.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$scroll)){$scroll.ScrollIntoView()}
     # Scrolling an item within its list cannot reveal an offscreen outer
     # editor. On the exact own editor, use its viewport direction too.
     $outer=$null
     $c=[System.Windows.Automation.PropertyCondition]::new($U::AutomationIdProperty,'NamedGroupEditorScroll')
     $outer=(ReadWindow).FindFirst([System.Windows.Automation.TreeScope]::Descendants,$c)
     if($outer-and$outer.Current.ProcessId-eq$gui.Id-and$outer.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$scroll)-and$scroll.Current.VerticallyScrollable){
      $r=$row.Current.BoundingRectangle;$v=$outer.Current.BoundingRectangle
      $delta=if(($r.Height-gt0-and$r.Bottom-le$v.Top)-or($r.Height-le0-and$scroll.Current.VerticalScrollPercent-ge99)){[System.Windows.Automation.ScrollAmount]::SmallDecrement}else{[System.Windows.Automation.ScrollAmount]::SmallIncrement}
      $scroll.Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,$delta)
     }
    }else{return $row}
   }
  }catch [System.Windows.Automation.ElementNotAvailableException]{}
  Start-Sleep -Milliseconds 80
 }while([DateTime]::UtcNow-lt$deadline)
 throw ('Exact native list-row label missing: '+$list+' / '+$label)
}
function FileDigest($file){
 if(!(Test-Path -LiteralPath $file -PathType Leaf)){return ''}
 $stream=$null
 try{
  $stream=[IO.FileStream]::new($file,[IO.FileMode]::Open,[IO.FileAccess]::Read,([IO.FileShare]::ReadWrite-bor[IO.FileShare]::Delete))
  return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stream)).ToLowerInvariant()
 }catch [IO.IOException]{return ''}
 finally{if($stream){$stream.Dispose()}}
}
function WaitHome{
 $d=[DateTime]::UtcNow.AddSeconds(12)
 do{try{$e=WaitElement Id 'ExitButton' $ButtonType 1000
  if($e.Current.Name.Contains('QA cross policy')){return $e}
 }catch{}
 Start-Sleep -Milliseconds 100
 }while([DateTime]::UtcNow-lt$d)
 throw 'Expected actual named group Home selection'
}
function VerifyOrder{
 $b=ExactRow 'NamedGroupMembers' '✓ QA Provider B / Node B'
 $a=ExactRow 'NamedGroupMembers' 'QA Provider A / Node A'
 Need ($b.Current.BoundingRectangle.Y-lt$a.Current.BoundingRectangle.Y) 'Actual ordered B above A'
 return @{manualSelected='B';memberA=$true;Btop=$b.Current.BoundingRectangle.Y;Atop=$a.Current.BoundingRectangle.Y}
}
function IsVisibleOwned([string]$id){
 $cond=[System.Windows.Automation.PropertyCondition]::new($U::AutomationIdProperty,$id)
 foreach($e in (ReadWindow).FindAll([System.Windows.Automation.TreeScope]::Descendants,$cond)){
  if($e.Current.ProcessId-ne$gui.Id-or$e.Current.IsOffscreen){continue};$r=$e.Current.BoundingRectangle
  if([double]::IsFinite($r.X)-and[double]::IsFinite($r.Y)-and$r.Width-gt0-and$r.Height-gt0){return $true}
 }
 return $false
}
$routeModeEvidence=[Collections.Generic.List[object]]::new()
function VerifyRouteMode([bool]$named,[string]$step){
 $deadline=[DateTime]::UtcNow.AddSeconds(8);$ok=$false;$group=$false;$sub=$false;$node=$false
 do{
  try{
   $group=IsVisibleOwned 'RouteNamedGroupComboBox';$sub=IsVisibleOwned 'RouteSubscriptionComboBox';$node=IsVisibleOwned 'RouteNodeComboBox'
   if($group-eq$named-and$sub-eq(-not $named)-and$node-eq(-not $named)){
    if($named){$g=WaitElement Id 'RouteNamedGroupComboBox' $Type::ComboBox 1000;$ok=$g.Current.IsEnabled}
    else{$a=WaitElement Id 'RouteSubscriptionComboBox' $Type::ComboBox 1000;$b=WaitElement Id 'RouteNodeComboBox' $Type::ComboBox 1000;$ok=$a.Current.IsEnabled-and$b.Current.IsEnabled}
    if($ok){break}
   }
  }catch [System.Windows.Automation.ElementNotAvailableException]{}
  Start-Sleep -Milliseconds 60
 }while([DateTime]::UtcNow-lt$deadline)
 $routeModeEvidence.Add([ordered]@{step=$step;named=$named;groupVisible=$group;subscriptionVisible=$sub;nodeVisible=$node;correct=$ok})
 [IO.File]::WriteAllText((Join-Path $out 'named-group-route-mode-readbacks.json'),(ConvertTo-Json -InputObject @($routeModeEvidence.ToArray()) -Depth 5),[Text.UTF8Encoding]::new($false))
 Need $ok ('Actual named route picker layout did not match: '+$step)
}
function VerifyRoute{
 $null=WaitElement Name 'Policy group: QA cross policy' $Type::Text 12000
 $null=WaitElement Name 'synthetic-qa.exe' $Type::Text 12000
}
function WaitChanged($file,$old){
 $d=[DateTime]::UtcNow.AddSeconds(20)
 do{$v=FileDigest $file;if($v-and$v-cne$old){return $v};Start-Sleep -Milliseconds 100}while([DateTime]::UtcNow-lt$d)
 throw ('Expected actual DPAPI persistence: '+(Split-Path $file -Leaf))
}
function ImportOne([string]$name,[string]$node,[int]$port,[bool]$first,[bool]$formOpen=$true){
 if($first){InvokePeer (WaitElement Id 'ConnectButton' $ButtonType)}
 else{
  Navigate 'Nav1'
  # ImportText deliberately keeps the existing form open and retains its
  # draft. The header AddSubscriptionButton is intentionally hidden while
  # open. Perform the actual close/reopen workflow before the next import.
  if($formOpen){InvokePeer (WaitElement Id 'CloseImportButton' $ButtonType)}
  InvokePeer (WaitElement Id 'AddSubscriptionButton' $ButtonType)
 }
 $exp=WaitElement Id 'PasteConfigurationExpander';$ep=Pattern $exp ([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
 if($ep.Current.ExpandCollapseState-ne[System.Windows.Automation.ExpandCollapseState]::Expanded){$ep.Expand()}
 ValuePeer 'SubscriptionNameBox' $name
 $yaml='proxies:'+[char]10+'- {name: '+$node+', type: http, server: 127.0.0.1, port: '+$port+'}'+[char]10
 ValuePeer 'SubscriptionTextBox' $yaml $true
 $old=FileDigest (Join-Path $root 'subscriptions.bin')
 InvokePeer (WaitElement Name 'Import text' $ButtonType)
 return (WaitChanged (Join-Path $root 'subscriptions.bin') $old)
}
function Quit{
 $h=$gui.MainWindowHandle;[uint32]$ownerPid=0;Need ([WeaveDogfood.Native]::GetWindowThreadProcessId($h,[ref]$ownerPid)-ne0-and$ownerPid-eq$gui.Id) 'Exact owner before normal GUI retirement'
 Need ($gui.CloseMainWindow()-and$gui.WaitForExit(15000)-and$gui.ExitCode-eq0) 'Actual normal own GUI retirement'
}
$store=Join-Path $root 'named-exit-groups.bin'
try{
 $gui=NewGui;$stage='actual-import-two-profiles'
 Need ((WaitElement Id 'ConnectButton' $ButtonType).Current.Name-ceq'Import subscription') 'Actual first launch empty'
 $v1=ImportOne 'QA Provider A' 'Node A' 1 $true
 $v2=ImportOne 'QA Provider B' 'Node B' 2 $false
 InvokePeer (WaitElement Id 'CloseImportButton' $ButtonType)
 Need ($v1-cne$v2) 'Two actual distinct persisted synthetic provider imports'
 Mark 'two-imports' @{firstVaultSHA256=$v1;secondVaultSHA256=$v2}
 $stage='home-quick-search'
 Navigate 'Nav0'
 InvokePeer (WaitElement Id 'ExitButton' $ButtonType)
 SelectItem (ExactRow 'ExitSubscriptions' 'QA Provider B')
 ValuePeer 'ExitSearchBox' 'missing-node-xyz'
 $null=WaitElement Id 'ExitSearchEmpty' $Type::Text
 ValuePeer 'ExitSearchBox' 'Node B'
 $result=ExactRow 'QuickNodes' 'Node B'
 Mark 'quick-search' @{frame=Frame 'node-search'}
 SelectItem $result

 $stage='actual-native-group-create'
 Navigate 'Nav3'
 $row=WaitElement Id 'NamedGroupsRow' $ButtonType
 Need $row.Current.IsEnabled 'Real settings group row re-enabled after both imports'
 $settingsRowEnabled=$row.Current.IsEnabled
 InvokePeer $row
 InvokePeer (WaitElement Id 'NamedGroupCreate' $ButtonType)
 ValuePeer 'NamedGroupName' 'QA cross policy'
 ChooseCombo 'NamedGroupStrategy' 'Manual'
 SelectItem (ExactRow 'NamedGroupCandidates' 'QA Provider A / Node A')
 InvokePeer (WaitElement Id 'NamedGroupAdd' $ButtonType)
 SelectItem (ExactRow 'NamedGroupCandidates' 'QA Provider B / Node B')
 InvokePeer (WaitElement Id 'NamedGroupAdd' $ButtonType)
 SelectItem (ExactRow 'NamedGroupMembers' 'QA Provider B / Node B')
 InvokePeer (WaitElement Id 'NamedGroupUp' $ButtonType)
 SelectItem (ExactRow 'NamedGroupMembers' 'QA Provider B / Node B')
 InvokePeer (WaitElement Id 'NamedGroupSelect' $ButtonType)
 $null=VerifyOrder
 ChooseCombo 'NamedGroupStrategy' 'Failover'
 ChooseCombo 'NamedGroupStrategy' 'Manual'

 $order=VerifyOrder
 $order.manualRoundTrip=(WaitElement Name 'Save' $ButtonType).Current.IsEnabled
 Need $order.manualRoundTrip 'Manual strategy restores the chosen member and allows saving'
 $order.settingsRowEnabledAfterImports=$settingsRowEnabled
 $order.frame=Frame 'manual-group'
 Need $order.frame.observed 'Actual normal native group edit screenshot'
 Mark 'actual-group-edit' $order
 InvokePeer (WaitElement Name 'Save' $ButtonType)
 $groupSHA=WaitChanged $store ''
 InvokePeer (WaitElement Id 'NamedGroupCreate' $ButtonType)
 ValuePeer 'NamedGroupName' 'QA CROSS POLICY'
 SelectItem (ExactRow 'NamedGroupCandidates' 'QA Provider A / Node A')
 InvokePeer (WaitElement Id 'NamedGroupAdd' $ButtonType)
 InvokePeer (WaitElement Name 'Save' $ButtonType)
 $warning=WaitElement Id 'NamedGroupValidation' $Type::Text
 Need ($warning.Current.Name-ceq'A policy group already has this name. Choose a different name.') 'Exact actionable duplicate warning'
 $null=ExactRow 'NamedGroupMembers' 'QA Provider A / Node A'
 Need ((FileDigest $store)-ceq$groupSHA) 'Duplicate draft must stay open without persisting'
 Mark 'duplicate-draft-retained' @{frame=Frame 'duplicate-draft'}
 InvokePeer (WaitElement Name 'Cancel' $ButtonType)
 SelectItem (ExactRow 'NamedGroupCatalogList' 'QA cross policy' $true)
 InvokePeer (WaitElement Name 'Use selected group' $ButtonType)
 Navigate 'Nav0'
 $null=WaitHome
 Mark 'actual-home-group' @{storeSHA256=$groupSHA;frame=Frame 'home-policy-group'}
 $stage='actual-named-route-save'
 Navigate 'Nav2';InvokePeer (WaitElement Id 'AddRouteRuleButton' $ButtonType)
 ValuePeer 'ProcessNameBox' 'synthetic-qa.exe'
 ChooseCombo 'RouteTargetModeComboBox' 'Specific node'
 VerifyRouteMode $false 'fixed-before'
 ChooseCombo 'RouteSubscriptionComboBox' 'QA Provider A'
 ChooseCombo 'RouteNodeComboBox' 'Node A'
 foreach($modeName in @('Direct','Block','Lowest latency')){
   ChooseCombo 'RouteTargetModeComboBox' $modeName
   $expectedProfile=$modeName-ceq'Lowest latency'
   $until=[DateTime]::UtcNow.AddSeconds(6)
   do{
     $correct=((IsVisibleOwned 'RouteSubscriptionComboBox')-eq$expectedProfile)-and!(IsVisibleOwned 'RouteNodeComboBox')-and!(IsVisibleOwned 'RouteNamedGroupComboBox')
     if(!$correct){Start-Sleep -Milliseconds 120}
   }while(!$correct-and[DateTime]::UtcNow-lt$until)
   Need $correct ("Only relevant selectors in "+$modeName)
 }
 Mark 'route-mode-fields' @{direct=$true;block=$true;automatic=$true;frame=Frame 'automatic-fields'}
 ChooseCombo 'RouteTargetModeComboBox' 'Policy group'
 VerifyRouteMode $true 'named-first'
 ChooseCombo 'RouteTargetModeComboBox' 'Specific node'
 VerifyRouteMode $false 'fixed-return'
 ChooseCombo 'RouteTargetModeComboBox' 'Policy group'
 VerifyRouteMode $true 'named-return'
 ChooseCombo 'RouteNamedGroupComboBox' 'QA cross policy'
 $previousRoute=FileDigest (Join-Path $root 'app-routes.bin')
 InvokePeer (WaitElement Id 'RouteSaveButton' $ButtonType)
 $routeSHA=WaitChanged (Join-Path $root 'app-routes.bin') $previousRoute
 # Saving deliberately leaves the editor expanded. Close the real form
 # before observing the actual saved row underneath.
 InvokePeer (WaitElement Name 'Close the form' $ButtonType)
 VerifyRoute
 Mark 'actual-saved-named-route' @{routeStoreSHA256=$routeSHA;frame=Frame 'named-route'}
 $stage='actual-normal-exit-reopen';$pidBefore=$gui.Id;Quit;$gui.Dispose();$gui=$null
 $gui=NewGui
 Need ($gui.Id-ne$pidBefore) 'Separate real app lifetime'
 $null=WaitHome
 Need ((FileDigest $store)-ceq$groupSHA-and(FileDigest (Join-Path $root 'app-routes.bin'))-ceq$routeSHA) 'Exact persisted group and route on normal reopen'
 Navigate 'Nav3';InvokePeer (WaitElement Id 'NamedGroupsRow' $ButtonType)
 SelectItem (ExactRow 'NamedGroupCatalogList' 'QA cross policy' $true)
 InvokePeer (WaitElement Id 'NamedGroupEdit' $ButtonType)
 $restored=VerifyOrder
 $restored.oldPid=$pidBefore;$restored.newPid=$gui.Id;$restored.storeSHA256=$groupSHA;$restored.routeStoreSHA256=$routeSHA
 $restored.frame=Frame 'reopened-group'
 Need $restored.frame.observed 'Actual normal native reopened group screenshot'
 Mark 'actual-restored-group' $restored
 $stage='manual-removal'
 ValuePeer 'NamedGroupMemberSearch' 'nothing-here'
 ValuePeer 'NamedGroupName' 'Rename draft only'
 $null=VerifyOrder
 SelectItem (ExactRow 'NamedGroupMembers' '✓ QA Provider B / Node B')
 InvokePeer (WaitElement Id 'NamedGroupRemove' $ButtonType)
 ChooseCombo 'NamedGroupStrategy' 'Failover'
 $null=WaitElement Name 'Save' $ButtonType
 ChooseCombo 'NamedGroupStrategy' 'Manual'
 $save=WaitElement Name 'Save' $ButtonType 6000 $false
 Need (!$save.Current.IsEnabled) 'Removing the selected member disables manual save'
 $null=ExactRow 'NamedGroupMembers' 'QA Provider A / Node A'
 Mark 'removed' @{frame=Frame 'selection-removed'}
 InvokePeer (WaitElement Name 'Cancel' $ButtonType)
 $null=WaitElement Id 'NamedGroupCatalogList'
 InvokePeer (WaitElement Name 'Cancel' $ButtonType)
 Navigate 'Nav2';VerifyRoute
 $stage='additional-import-after-group'
 $v3=ImportOne 'QA Provider C' 'Node C' 3 $false $false
 InvokePeer (WaitElement Id 'CloseImportButton' $ButtonType)
 Navigate 'Nav0'
 $button=WaitHome
 InvokePeer $button
 $third=ExactRow 'ExitSubscriptions' 'QA Provider C'
 $picked=(Pattern $third ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Current.IsSelected
 Need (!$picked) 'Import did not select C behind the active policy group'
 Need ((FileDigest $store)-ceq$groupSHA) 'Discarded changes did not overwrite the saved group'
 Mark 'group-still-selected' @{frame=Frame 'group-after-import';unselectedNewProvider=(!$picked)}
 SelectItem $third
 SelectItem (ExactRow 'QuickNodes' 'Node C')
 Quit;Mark 'normal-exit' @{exitCode=0}
 $success=$true;$stage='complete'
}catch{
 # Failure is not hidden: capture only the exact owned synthetic application's
 # current visible native peers (never another process, user data or registry).
 $why=$_.Exception.Message;$sourceLine=[int]$_.InvocationInfo.ScriptLineNumber
 $diag=[Collections.Generic.List[object]]::new()
 try{
  if($gui-and!$gui.HasExited){
   $cond=[System.Windows.Automation.PropertyCondition]::new($U::ProcessIdProperty,$gui.Id)
   foreach($e in (ReadWindow).FindAll([System.Windows.Automation.TreeScope]::Descendants,$cond)){
    if($diag.Count-ge220){break}
    try{
     if($e.Current.IsOffscreen-or$e.Current.ProcessId-ne$gui.Id){continue}
     $name=[string]$e.Current.Name;if($name.Length-gt120){$name=$name.Substring(0,120)}
     $r=$e.Current.BoundingRectangle
     $diag.Add([ordered]@{id=$e.Current.AutomationId;name=$name;type=$e.Current.ControlType.ProgrammaticName;enabled=$e.Current.IsEnabled;x=$r.X;y=$r.Y;width=$r.Width;height=$r.Height;runtimeId=@($e.GetRuntimeId())})
    }catch [System.Windows.Automation.ElementNotAvailableException]{}
   }
   $failureFrame=Frame 'failure'
  }else{$failureFrame=@{observed=$false;reason='owned-process-absent'}}
 }catch{$failureFrame=@{observed=$false;reason='owned-native-diagnostic-unavailable'}}
 [ordered]@{stage=$stage;actualError=$why;sourceLine=$sourceLine;peerCount=$diag.Count;peers=@($diag.ToArray());frame=$failureFrame}|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out 'named-group-failure.json')
 throw
}finally{
 $retired=$true;$forced=$false;$cleanup=$false
 if($gui){if(!$gui.HasExited){$forced=$true;$gui.Kill($true);$null=$gui.WaitForExit(10000)};$retired=$gui.HasExited;$gui.Dispose()}
 foreach($n in $names){[Environment]::SetEnvironmentVariable($n,$before[$n])}
 $item=Get-Item -LiteralPath $root -Force
 if($retired-and$item.FullName-ieq$root-and$item.FullName.StartsWith([IO.Path]::GetFullPath($env:RUNNER_TEMP)+'\',[StringComparison]::OrdinalIgnoreCase)-and!$item.Attributes.HasFlag([IO.FileAttributes]::ReparsePoint)-and!(@(Get-ChildItem -LiteralPath $root -Recurse -Force|Where-Object{$_.Attributes.HasFlag([IO.FileAttributes]::ReparsePoint)}).Count)){
  Remove-Item -LiteralPath $root -Recurse -Force
  $cleanup=!(Test-Path -LiteralPath $root)
 }
 [ordered]@{scope='Actual hosted portable named group UI journey, three synthetic imports; no product network connection';allPassed=($success-and$retired-and!$forced-and$cleanup);stage=$stage;steps=$results.Count;ownedProcessesRetired=$retired;forcedRetirement=$forced;syntheticRootRemoved=$cleanup;syntheticOnly=$true}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $out 'named-group-terminal.json')
}
Need ($success-and$retired-and!$forced-and$cleanup) 'Actual named group journey HOLD'
