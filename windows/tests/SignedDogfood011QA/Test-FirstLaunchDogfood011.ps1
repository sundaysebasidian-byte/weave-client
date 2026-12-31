# Exact standalone disposable hosted ordinary-user task journey. No product
# test hooks, real user configuration, system/TUN takeover, or public listener.
# Invoke from the separate disposable signed-QA ordinary account after new install;
# the real previous profile is separate and unchanged.
#Requires -Version 7.4
[CmdletBinding()]
param(
 [Parameter(Mandatory)][string]$AppDirectory,
 [Parameter(Mandatory)][string]$OutputDirectory,
 [Parameter(Mandatory)][string]$ExpectedSid,
 [Parameter(Mandatory)][string]$RelayExecutable,
 [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$RelaySHA256
)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
function Need([bool]$ok,[string]$why){if(-not $ok){throw $why}}
$id=[Security.Principal.WindowsIdentity]::GetCurrent()
$principal=[Security.Principal.WindowsPrincipal]::new($id)
Need ($env:GITHUB_ACTIONS -ceq 'true' -and $id.User.Value -ceq $ExpectedSid -and $id.Name.Split('\')[-1] -cmatch '^Weave[0-9a-f]{12}$' -and -not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'Designated disposable ordinary hosted account required'
$install=(Get-Item -LiteralPath $AppDirectory).FullName
Need ($install.StartsWith(($env:ProgramFiles+'\Weave\versions\'),[StringComparison]::OrdinalIgnoreCase)) 'Exact installed candidate directory required'
$exe=Join-Path $install 'Weave.Windows.exe';$core=Join-Path $install 'runtime\mihomo.exe'
Need ((Get-Item -LiteralPath $exe).VersionInfo.ProductVersion.Split('+')[0] -in @('0.5.11','0.5.11.0')) 'Installed exact candidate version'
Need ((Get-FileHash -LiteralPath $core -Algorithm SHA256).Hash.ToLowerInvariant() -ceq 'cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6') 'Exact published pinned runtime'
$out=(Get-Item -LiteralPath $OutputDirectory).FullName
$ordinaryHome=[Environment]::GetFolderPath('LocalApplicationData')
Need ($ordinaryHome -and [IO.Path]::IsPathFullyQualified($ordinaryHome)-and!$ordinaryHome.StartsWith($env:SystemRoot+'\',[StringComparison]::OrdinalIgnoreCase)) 'Actual ordinary account local profile'
$root=Join-Path $ordinaryHome ('Weave-Dogfood-'+[Guid]::NewGuid().ToString('N'))
Need (!(Test-Path -LiteralPath $root)) 'Fresh isolated profile; no seeded subscription or hardcoded preferences'
New-Item -ItemType Directory -Path $root|Out-Null
# Standard child process credentials can inherit administrator TEMP (R1 actual
# RED). Use a new task-owned directory inside the actual ordinary profile.
$temp=Join-Path $root 'temp';New-Item -ItemType Directory $temp|Out-Null
$oldTemp=@($env:TEMP,$env:TMP);$env:TEMP=$temp;$env:TMP=$temp
$relayFile=(Get-Item -LiteralPath $RelayExecutable).FullName
$relayDir=Split-Path $relayFile -Parent
Need ((Split-Path $relayFile -Leaf)-ceq'Weave.PublicRelay.exe'-and(Split-Path $relayDir -Leaf)-ceq('Weave-CI-'+$id.Name.Split('\')[-1].Substring(5))-and$relayDir.StartsWith($env:ProgramFiles+'\',[StringComparison]::OrdinalIgnoreCase)-and(Get-FileHash -LiteralPath $relayFile -Algorithm SHA256).Hash.ToLowerInvariant()-ceq$RelaySHA256) 'Exact installed R5 QA relay for this ordinary isolated account'
Need ($env:WEAVE_ISOLATED_SERVICE_TEST-ceq '1') 'Existing isolated native relay flag'

Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes,System.Windows.Forms,System.Drawing
$U=[System.Windows.Automation.AutomationElement];$T=[System.Windows.Automation.TreeScope]
$Type=[System.Windows.Automation.ControlType];$ButtonType=$Type::Button;$EditType=$Type::Edit;$ListItemType=$Type::ListItem;$MenuItemType=$Type::MenuItem
Add-Type -Namespace WeaveDogfood -Name Native -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll",CharSet=System.Runtime.InteropServices.CharSet.Unicode)] public static extern uint RegisterWindowMessage(string name);
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(System.IntPtr hwnd,out uint pid);
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern bool PostMessage(System.IntPtr hwnd,uint msg,System.IntPtr w,System.IntPtr l);
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern System.IntPtr GetForegroundWindow();
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern bool SetForegroundWindow(System.IntPtr hwnd);
[System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
public struct POINT { public int X,Y; }
[System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
struct MOUSEINPUT { public int dx,dy; public uint data,flags,time; public System.UIntPtr extra; }
[System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
struct INPUT { public uint type; public INPUTUNION input; }
[System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
struct KEYBDINPUT { public ushort vk,scan; public uint flags,time; public System.UIntPtr extra; }
[System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Explicit)]
struct INPUTUNION {
 [System.Runtime.InteropServices.FieldOffset(0)] public MOUSEINPUT mouse;
 [System.Runtime.InteropServices.FieldOffset(0)] public KEYBDINPUT key;
}
[System.Runtime.InteropServices.DllImport("user32.dll",SetLastError=true)] static extern System.IntPtr WindowFromPoint(POINT point);
[System.Runtime.InteropServices.DllImport("user32.dll",SetLastError=true)] static extern bool SetCursorPos(int x,int y);
[System.Runtime.InteropServices.DllImport("user32.dll",SetLastError=true)] static extern uint SendInput(uint count,INPUT[] inputs,int size);
static bool Owned(System.IntPtr hwnd,uint expected) { uint pid;return hwnd!=System.IntPtr.Zero&&GetWindowThreadProcessId(hwnd,out pid)!=0&&pid==expected; }
public static bool ClickOwnedMenu(int x,int y,uint pid) {
    var point=new POINT{X=x,Y=y};
    if(!Owned(GetForegroundWindow(),pid)||!Owned(WindowFromPoint(point),pid)||!SetCursorPos(x,y))return false;
    if(!Owned(GetForegroundWindow(),pid)||!Owned(WindowFromPoint(point),pid))return false;
    var size=System.Runtime.InteropServices.Marshal.SizeOf<INPUT>();
    var down=new INPUT{type=0,input=new INPUTUNION{mouse=new MOUSEINPUT{flags=2}}};
    var up=new INPUT{type=0,input=new INPUTUNION{mouse=new MOUSEINPUT{flags=4}}};
    uint sent=SendInput(2,new[]{down,up},size);
    if(sent==1)SendInput(1,new[]{up},size); // release an admitted partial down, never repeat click
    return sent==2;
}
public static bool ForegroundOwned(uint pid){return Owned(GetForegroundWindow(),pid);}
public static bool ActivateOwnedFocusedMenu(uint pid) {
    if(!ForegroundOwned(pid))return false;
    var size=System.Runtime.InteropServices.Marshal.SizeOf<INPUT>();
    var down=new INPUT{type=1,input=new INPUTUNION{key=new KEYBDINPUT{vk=13}}};
    var up=new INPUT{type=1,input=new INPUTUNION{key=new KEYBDINPUT{vk=13,flags=2}}};
    uint sent=SendInput(2,new[]{down,up},size);
    if(sent==1)SendInput(1,new[]{up},size);
    return sent==2;
}
public static int InputSize(){return System.Runtime.InteropServices.Marshal.SizeOf<INPUT>();}

'@
$results=[Collections.Generic.List[object]]::new()
$relays=[Collections.Generic.List[object]]::new();$gui=$null;$stage='initial';$success=$false
$keys=@('ProxyEnable','ProxyServer','ProxyOverride','AutoConfigURL')
function ProxyState{
 $keyPath='HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings'
 if(!(Test-Path -LiteralPath $keyPath)){return 'key-absent'}
 $k=Get-Item -LiteralPath $keyPath
 @($keys|ForEach-Object{if($k.GetValueNames() -contains $_){[ordered]@{name=$_;kind=[string]$k.GetValueKind($_);value=$k.GetValue($_,$null,[Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)}}else{[ordered]@{name=$_;kind='absent';value=$null}}})|ConvertTo-Json -Compress
}
$beforeProxy=ProxyState
function Mark([string]$name,[hashtable]$fields=@{}){
 $row=[ordered]@{stage=$name;utc=[DateTime]::UtcNow.ToString('o')}
 foreach($k in $fields.Keys){$row[$k]=$fields[$k]}
 $results.Add([pscustomobject]$row)
 ConvertTo-Json -InputObject @($results.ToArray()) -Depth 5|Set-Content -LiteralPath (Join-Path $out 'dogfood-011-rows.json') -Encoding utf8
}
function ReadWindow{
 $gui.Refresh();Need (!$gui.HasExited -and $gui.MainWindowHandle-ne [IntPtr]::Zero) 'Owned application window unavailable'
 $w=$U::FromHandle($gui.MainWindowHandle)
 Need ($null-ne $w -and $w.Current.ProcessId-eq $gui.Id) 'Exact owned native GUI window'
 $w
}
function WaitElement([string]$property,[string]$value,$control=$null,[int]$ms=10000,[bool]$enabled=$true){
 $deadline=[DateTime]::UtcNow.AddMilliseconds($ms)
 do{
  try{
   $rootElement=ReadWindow
   $prop=if($property-ceq'Id'){$U::AutomationIdProperty}else{$U::NameProperty}
   $condition=[System.Windows.Automation.PropertyCondition]::new($prop,$value)
   $rows=@($rootElement.FindAll($T::Descendants,$condition))
   if(!$rows.Count){
    # Popup menus/dialogs can have separate native roots. Enumerate only
    # this installed process's top-level UIA owners, never unrelated apps.
    $owned=[System.Windows.Automation.PropertyCondition]::new($U::ProcessIdProperty,$gui.Id)
    $tops=$U::RootElement.FindAll($T::Children,$owned)
    $rows=@(foreach($top in $tops){$top.FindAll($T::Descendants,$condition)|ForEach-Object{$_}})
   }
   $matches=@($rows| Where-Object { $_.Current.ProcessId -eq $gui.Id -and (!$enabled -or $_.Current.IsEnabled) -and ($null-eq$control -or $_.Current.ControlType -eq $control) })
   $visible=@($matches|Where-Object {-not $_.Current.IsOffscreen})
   if($visible.Count-gt 1){throw ('Ambiguous live native peer: '+$value)}
   if($visible.Count-eq 1){return $visible[0]}
   if($matches.Count-eq 1){
    $scroll=$null
    if($matches[0].TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$scroll)){$scroll.ScrollIntoView()}
    else{
     $walk=[System.Windows.Automation.TreeWalker]::RawViewWalker;$ancestor=$matches[0];$ownedContent=$null
     for($i=0;$i-lt 32-and$null-ne$ancestor;$i++){
      Need ($ancestor.Current.ProcessId-eq$gui.Id) 'Foreign scroll ancestor rejected'
      if($ancestor.Current.AutomationId-ceq'ContentScroll'){$ownedContent=$ancestor;break}
      $ancestor=$walk.GetParent($ancestor)
     }
     if($null-ne$ownedContent-and$ownedContent.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$scroll)){
      if($scroll.Current.VerticallyScrollable){$scroll.Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,[System.Windows.Automation.ScrollAmount]::SmallIncrement)}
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
function CaptureMenuRuntime($e){
 Need ($null-ne$e-and$e.Current.ProcessId-eq$gui.Id) 'foreign or missing capture menu peer'
 return ($e.GetRuntimeId()-join ',')
}
function CapturePointHits($e,$point){
 $bounds=$e.Current.BoundingRectangle
 if(!$point-or$bounds.IsEmpty-or$bounds.Width-le 0-or$bounds.Height-le 0){return $false}
 # Test the exact integer coordinates that would actually be supplied to user32.
 $x=[Math]::Floor($point.X);$y=[Math]::Floor($point.Y)
 if(![double]::IsFinite($x)-or![double]::IsFinite($y)-or$x-lt$bounds.Left-or$x-ge$bounds.Right-or$y-lt$bounds.Top-or$y-ge$bounds.Bottom){return $false}
 $runtime=CaptureMenuRuntime $e;Need ($runtime.Length-gt0) 'exact native menu identity'
 $hit=$U::FromPoint([System.Windows.Point]::new($x,$y));$walk=[System.Windows.Automation.TreeWalker]::RawViewWalker
 for($i=0;$i-lt12-and$null-ne$hit;$i++){
  if($hit.Current.ProcessId-ne$gui.Id){return $false}
  if(($hit.GetRuntimeId()-join ',')-ceq$runtime){return $true}
  $hit=$walk.GetParent($hit)
 }
 return $false
}
function SelectExactCaptureMenu{
 # R4 Invoke absent; R5 UIA GetClickablePoint threw. Wait for the actual
 # flyout layout once, then use a proven integer hit or exact keyboard focus.
 # Never send to an unverified rectangle, keyboard owner, or other process.
 $label='Local proxy only · Configure apps manually'
 $deadline=[DateTime]::UtcNow.AddMilliseconds(3000);$rounds=0;$method='';$e=$null
 $proof=[ordered]@{scope='actual isolated capture menu action';name=$label;ownedPid=$gui.Id;method='none';exactHit=$false;exactFocus=$false;physicalInputSent=$false;layoutAttempts=0;providerPatterns=@()}
 $proofPath=Join-Path $out 'dogfood-capture-menu.json'
 try{
  do{
   $e=WaitElement Name $label $MenuItemType 1000
   Need ($e.Current.ProcessId-eq$gui.Id-and$e.Current.Name-ceq$label-and$e.Current.IsEnabled-and!$e.Current.IsOffscreen) 'exact owned capture menu item'
   $proof.layoutAttempts=++$rounds
   $proof.providerPatterns=@($e.GetSupportedPatterns()|ForEach-Object ProgrammaticName)
   $points=[Collections.Generic.List[object]]::new()
   try{$points.Add($e.GetClickablePoint())}catch [System.Management.Automation.MethodInvocationException]{
    if($_.Exception.InnerException-isnot[System.Windows.Automation.NoClickablePointException]){throw}
   }
   $bounds=$e.Current.BoundingRectangle
   if(!$bounds.IsEmpty-and$bounds.Width-gt0-and$bounds.Height-gt0){$points.Add([System.Windows.Point]::new($bounds.Left+$bounds.Width/2,$bounds.Top+$bounds.Height/2))}
   foreach($point in $points){
    if((CapturePointHits $e $point)-and[WeaveDogfood.Native]::ForegroundOwned([uint32]$gui.Id)){
     $proof.method='exact-pointer-hit';$proof.exactHit=$true
     $proof.physicalInputSent=[WeaveDogfood.Native]::ClickOwnedMenu([int][Math]::Floor($point.X),[int][Math]::Floor($point.Y),[uint32]$gui.Id)
     Need $proof.physicalInputSent 'exact owned foreground popup click not admitted';return
    }
   }
   Start-Sleep -Milliseconds 100
  }while([DateTime]::UtcNow-lt$deadline)
  # This is a normal keyboard action; no coordinates or assumed selection.
  # Only admit Enter for an actually focused exact owned peer, reacquired
  # after SetFocus. No input if a platform-provided focus or owner is absent.
  $e=WaitElement Name $label $MenuItemType 1000
  $runtime=CaptureMenuRuntime $e
  Need ($runtime.Length-gt0-and[WeaveDogfood.Native]::ForegroundOwned([uint32]$gui.Id)-and$e.Current.IsKeyboardFocusable) 'capture menu cannot acquire exact owned keyboard focus'
  $e.SetFocus();$focusDeadline=[DateTime]::UtcNow.AddSeconds(2)
  do{
   $f=$U::FocusedElement
   if($null-ne$f-and$f.Current.ProcessId-eq$gui.Id-and$f.Current.HasKeyboardFocus-and$f.Current.IsEnabled-and$f.Current.Name-ceq$label-and($f.GetRuntimeId()-join ',')-ceq$runtime){break}
   Start-Sleep -Milliseconds 60
  }while([DateTime]::UtcNow-lt$focusDeadline)
  Need ($null-ne$f-and$f.Current.ProcessId-eq$gui.Id-and$f.Current.HasKeyboardFocus-and$f.Current.IsEnabled-and$f.Current.Name-ceq$label-and($f.GetRuntimeId()-join ',')-ceq$runtime-and[WeaveDogfood.Native]::ForegroundOwned([uint32]$gui.Id)) 'exact actual capture keyboard focus unavailable'
  $proof.method='exact-keyboard-focus';$proof.exactFocus=$true
  $proof.physicalInputSent=[WeaveDogfood.Native]::ActivateOwnedFocusedMenu([uint32]$gui.Id)
  Need $proof.physicalInputSent 'exact owned keyboard activation not admitted'
 }finally{$proof|ConvertTo-Json -Depth 4|Set-Content -LiteralPath $proofPath -Encoding utf8}
}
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
 [IO.File]::WriteAllText((Join-Path $out 'dogfood-input-readbacks.json'),(ConvertTo-Json -InputObject @($inputEvidence.ToArray()) -Depth 6),[Text.UTF8Encoding]::new($false))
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
 try{$g.CopyFromScreen([int]$r.X,[int]$r.Y,0,0,$bm.Size);$p=Join-Path $out ('dogfood-'+$name+'.png');$bm.Save($p);return @{observed=$true;sha256=(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant();width=$bm.Width;height=$bm.Height}}
 catch [System.ComponentModel.Win32Exception]{return @{observed=$false;reason='native-capture-failed'}}
 finally {$g.Dispose();$bm.Dispose()}
}
function StartRelay([string]$name,[ValidateSet('allow','reject')][string]$mode){
 # Reuse the exact already-source-pinned R5 PublicPathFixture implementation.
 # It re-resolves the one fixed host and rejects non-public/nonmatching IPs.
 $addresses=[Net.Dns]::GetHostAddressesAsync('raw.githubusercontent.com').WaitAsync([TimeSpan]::FromSeconds(5)).GetAwaiter().GetResult()
 $address=@($addresses|Where-Object AddressFamily -eq ([Net.Sockets.AddressFamily]::InterNetwork)|Select-Object -First 1)
 Need ($address.Count-eq 1) 'Fixed public host DNS has no IPv4 candidate'
 $si=[Diagnostics.ProcessStartInfo]::new($relayFile);$si.UseShellExecute=$false;$si.CreateNoWindow=$true;$si.RedirectStandardInput=$true;$si.RedirectStandardOutput=$true
 foreach($arg in @('public-relay',$address[0].ToString(),$mode)){$si.ArgumentList.Add($arg)}
 $proc=[Diagnostics.Process]::Start($si)
 try{
  $line=$proc.StandardOutput.ReadLineAsync().WaitAsync([TimeSpan]::FromSeconds(25)).GetAwaiter().GetResult()
  Need (!$proc.HasExited-and$line-cmatch '^LISTEN ([0-9]{1,5})$') 'Exact owned relay listening handshake'
  $port=[int]$Matches[1];Need ($port-ge 1-and$port-le 65535) 'Exact relay port'
  $read=$proc.StandardOutput.ReadToEndAsync()
  $obj=[pscustomobject]@{name=$name;mode=$mode;process=$proc;port=$port;output=$read}
  $relays.Add($obj)
  return $obj
 }catch{if(!$proc.HasExited){$proc.Kill($true);$null=$proc.WaitForExit(10000)};$proc.Dispose();throw}
}
function RetireRelays{
 $aggregate=[Collections.Generic.List[object]]::new();$bad=$false
 foreach($r in $relays){
  $p=$r.process;$normal=$false
  try{
   if(!$p.HasExited){$p.StandardInput.WriteLine('stop');$normal=$p.WaitForExit(10000)-and$p.ExitCode-eq0}
   if(!$normal){$bad=$true;if(!$p.HasExited){$p.Kill($true);$null=$p.WaitForExit(10000)}}
   $lines=$r.output.WaitAsync([TimeSpan]::FromSeconds(3)).GetAwaiter().GetResult().Split("`n",[StringSplitOptions]::RemoveEmptyEntries -bor [StringSplitOptions]::TrimEntries)
   $allowed=@('PEER_ACCEPTED','DATA_ATTEMPT','FORWARD','REJECT','REFUSED_OTHER','DNS_FORWARD','DATA_UPSTREAM_FAILED','DNS_UPSTREAM_FAILED')
   if(@($lines|Where-Object{$_-cnotin$allowed}).Count){$bad=$true}
   $aggregate.Add([pscustomobject]@{name=$r.name;normalExit=$normal;accepted=@($lines|Where-Object{$_-ceq'PEER_ACCEPTED'}).Count;attempted=@($lines|Where-Object{$_-ceq'DATA_ATTEMPT'}).Count;forwarded=@($lines|Where-Object{$_-ceq'FORWARD'}).Count;rejected=@($lines|Where-Object{$_-ceq'REJECT'}).Count;otherDenied=@($lines|Where-Object{$_-ceq'REFUSED_OTHER'}).Count})
  }catch{$bad=$true}
  finally{$p.Dispose()}
 }
 $aggregate|ConvertTo-Json -Depth 4|Set-Content -LiteralPath (Join-Path $out 'dogfood-relays.json') -Encoding utf8
 $relays.Clear()
 if($bad){throw 'Owned public relay abnormal retirement or malformed evidence'}
 return ,$aggregate.ToArray()
}
function NewGui{
 $env:WEAVE_DATA_ROOT=$root;$env:WEAVE_PREVIEW_LANGUAGE='en';$env:WEAVE_UI_CAPTURE=Join-Path $out ('dogfood-ready-'+[Guid]::NewGuid().ToString('N')+'.png')
 $p=Start-Process -FilePath $exe -WorkingDirectory $install -PassThru
 $d=[DateTime]::UtcNow.AddSeconds(30)
 do{$p.Refresh();Need (!$p.HasExited) 'Normal installed GUI exited prematurely';if($p.MainWindowHandle-ne [IntPtr]::Zero-and(Test-Path -LiteralPath ($env:WEAVE_UI_CAPTURE+'.ready'))){return $p};Start-Sleep -Milliseconds 100}while([DateTime]::UtcNow-lt$d)
 if(!$p.HasExited){$p.Kill($true);$null=$p.WaitForExit(10000)};throw 'Normal GUI not ready'
}
function ConnectState([string]$name,[int]$ms=90000){
 $d=[DateTime]::UtcNow.AddMilliseconds($ms)
 do {
  $e=WaitElement Id 'ConnectButton' $ButtonType 5000 $false
  if($e.Current.Name-ceq$name-and$e.Current.IsEnabled){return $e}
  Start-Sleep -Milliseconds 100
 }while([DateTime]::UtcNow-lt$d)
 throw ('Actual ConnectButton never reached '+$name)
}
function AttemptSnapshot{
 $p=Join-Path $root 'last-connection-attempt.json'
 if(!(Test-Path -LiteralPath $p -PathType Leaf)){return $null}
 try{
  $x=Get-Item -LiteralPath $p
  if($x.Length-le 0-or$x.Length-gt 2048-or$x.Attributes.HasFlag([IO.FileAttributes]::ReparsePoint)){throw 'Invalid isolated attempt diagnostic file'}
  $r=[IO.File]::ReadAllText($p)|ConvertFrom-Json -DateKind String
  $fields=@('Schema','Started','Updated','ElapsedMs','Mode','Tun','Phase','Outcome','Failure','Readiness','Recovery','SystemProxy')
  $names=@($r.PSObject.Properties|ForEach-Object Name)
  Need ($r.Schema -eq 2 -and $names.Count -eq 12 -and @($names|Where-Object {$_ -cnotin $fields}).Count -eq 0 -and $r.Tun -is [bool] -and !$r.Tun -and $r.SystemProxy -is [bool] -and !$r.SystemProxy) 'Typed redacted actual local-only attempt'
  return $r
 }catch [IO.IOException]{return $null}
}
function WaitAttempt([DateTimeOffset]$began){
 $d=[DateTime]::UtcNow.AddSeconds(75)
 do{
  $x=AttemptSnapshot
  if($null-ne$x-and[DateTimeOffset]::Parse($x.Started)-ge$began-and$x.Outcome-cne'Running'){return $x}
  Start-Sleep -Milliseconds 100
 }while([DateTime]::UtcNow-lt$d)
 throw 'Actual connection attempt did not reach typed terminal state'
}
function OwnedMixedPort{
 $d=[DateTime]::UtcNow.AddSeconds(25)
 do{
  $paths=@(Get-ChildItem -LiteralPath (Join-Path $root 'runtime-sessions') -Directory -ErrorAction SilentlyContinue | ForEach-Object {Join-Path $_.FullName 'config.yaml'} |Where-Object {Test-Path -LiteralPath $_})
  if($paths.Count-eq 1){
   # Generated test profile only. No secret/config content in evidence.
   $m=[regex]::Match([IO.File]::ReadAllText($paths[0]),'(?m)^mixed-port: (\d+)\s*$')
   if($m.Success){return [int]$m.Groups[1].Value}
  }
  Start-Sleep -Milliseconds 100
 }while([DateTime]::UtcNow-lt$d)
 throw 'Exact owned local proxy session did not expose port'
}
function FetchFixed([int]$mixed){
 $handler=[Net.Http.SocketsHttpHandler]::new();$handler.UseProxy=$true;$handler.Proxy=[Net.WebProxy]::new("http://127.0.0.1:$mixed");$handler.AllowAutoRedirect=$false;$handler.UseCookies=$false;$handler.ConnectTimeout=[TimeSpan]::FromSeconds(5)
 $client=[Net.Http.HttpClient]::new($handler);$client.Timeout=[TimeSpan]::FromSeconds(15)
 $limit=[Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(15))
 try{
  $resp=$client.GetAsync('https://raw.githubusercontent.com/sundaysebasidian-byte/weave-client/b3dc5e93f694aff3cc177eb4996358693fbc69e2/windows/README.md',[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$limit.Token).GetAwaiter().GetResult()
  try{
   if([int]$resp.StatusCode-ne 200){return @{good=$false;status=[int]$resp.StatusCode}}
   $stream=$resp.Content.ReadAsStreamAsync($limit.Token).GetAwaiter().GetResult()
   $body=[IO.MemoryStream]::new();$buf=[byte[]]::new(4096)
   try{
    do{
     $count=$stream.ReadAsync($buf,0,$buf.Length,$limit.Token).GetAwaiter().GetResult()
     if($body.Length+$count-gt 32768){return @{good=$false;status=200;reason='oversize'}}
     if($count-gt 0){$body.Write($buf,0,$count)}
    }while($count-gt 0)
    $bytes=$body.ToArray()
   }finally{$body.Dispose();$stream.Dispose()}
   $hash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
   return @{good=($hash-ceq '825ff2557eacbcd605a695bc3d925bb9432d09f8a2b214fbe00d6879e49f6cff' -and$bytes.Length-eq 16339);status=200;bytes=$bytes.Length;sha256=$hash}
  }finally{$resp.Dispose()}
 }catch{return @{good=$false;errorType=$_.Exception.GetType().Name}}
 finally{$client.Dispose();$limit.Dispose()}
}
try{
 $stage='fresh-first-launch'
 $aRelay=StartRelay 'A' 'allow';$bRelay=StartRelay 'B' 'allow';$cRelay=StartRelay 'C' 'reject'
 Need (@($relays.port|Select-Object -Unique).Count-eq 3) 'Three distinct real loopback fixture ports'
 $gui=NewGui
 $start=ConnectState 'Import subscription' 30000
 # No existing profile was copied or seeded; the actual button confirms the
 # genuine initial no-subscription journey regardless of an empty vault file.
 Mark 'first-launch' @{pid=$gui.Id;frame=Frame 'first-launch';actualImportControl=$true}
 InvokePeer $start
 $stage='paste-import'
 $exp=WaitElement Id 'PasteConfigurationExpander'
 (Pattern $exp ([System.Windows.Automation.ExpandCollapsePattern]::Pattern)).Expand()
 ValuePeer 'SubscriptionNameBox' 'Dogfood isolated'
 $payload="proxies:`n- {name: Dogfood A, type: http, server: 127.0.0.1, port: $($aRelay.port)}`n- {name: Dogfood B, type: http, server: 127.0.0.1, port: $($bRelay.port)}`n- {name: Dogfood C, type: http, server: 127.0.0.1, port: $($cRelay.port)}`n"
 ValuePeer 'SubscriptionTextBox' $payload $true
 InvokePeer (WaitElement Name 'Import text' $ButtonType)
 $d=[DateTime]::UtcNow.AddSeconds(20)
 do{if(Test-Path -LiteralPath (Join-Path $root 'subscriptions.bin')){break};Start-Sleep -Milliseconds 100}while([DateTime]::UtcNow-lt$d)
 Need (Test-Path -LiteralPath (Join-Path $root 'subscriptions.bin')) 'Actual import failed to persist'
 Mark 'import-real-ui' @{vaultWritten=$true;frame=Frame 'import'}
 $stage='curated-default-group';Navigate 'Nav3'
 InvokePeer (WaitElement Id 'DefaultGroupRow' $ButtonType)
 $a=WaitElement Name 'Dogfood A' $ListItemType;$b=WaitElement Name 'Dogfood B' $ListItemType
 (Pattern $a ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()
 (Pattern $b ([System.Windows.Automation.SelectionItemPattern]::Pattern)).AddToSelection()
 Need ((Pattern (WaitElement Name 'Dogfood A' $ListItemType) ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Current.IsSelected-and(Pattern (WaitElement Name 'Dogfood B' $ListItemType) ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Current.IsSelected) 'Actual two independent selections'
 Mark 'group-two-members' @{frame=Frame 'group-two-members'}
 InvokePeer (WaitElement Name 'Save' $ButtonType)
 # Reopen real chooser: assert A/B restored and C not selected, rather
 # than rely on the decorative text block being a separate UIA peer.
 $null=WaitElement Id 'DefaultGroupRow' $ButtonType
 InvokePeer (WaitElement Id 'DefaultGroupRow' $ButtonType)
 foreach($name in ('Dogfood A','Dogfood B','Dogfood C')){
  $selected=(Pattern (WaitElement Name $name $ListItemType) ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Current.IsSelected
  Need ($selected-eq($name-cne'Dogfood C')) ('Actual curated saved group '+$name)
 }
 Mark 'group-reopen-exact' @{frame=Frame 'group-reopened';selectedCount=2;otherExcluded=$true}
 InvokePeer (WaitElement Name 'Cancel' $ButtonType)
 $stage='local-only';Navigate 'Nav0'
 InvokePeer (WaitElement Id 'TunnelChip' $ButtonType)
 SelectExactCaptureMenu
 $begin=[DateTimeOffset]::UtcNow;InvokePeer (ConnectState 'Connect' 15000)
 $attempt=WaitAttempt $begin;$null=ConnectState 'Disconnect'
 $v=FetchFixed (OwnedMixedPort);Need $v.good 'Actual first real public TLS/content via own app local proxy'
 Need ((ProxyState)-ceq$beforeProxy) 'Local-only mode changed Windows OS proxy'
 Mark 'actual-public-connected' @{status=$v.status;bytes=$v.bytes;sha256=$v.sha256;frame=Frame 'connected';proxyUnchanged=$true;actualJournalOutcome=$attempt.Outcome}
 $stage='failure-reconnect';InvokePeer (ConnectState 'Disconnect');$null=ConnectState 'Connect'
 # An actual user selects a known failing fixed node, not a synthetic
 # process crash or hidden settings mutation. The previously saved group stays.
 InvokePeer (WaitElement Id 'ExitButton' $ButtonType)
 ValuePeer 'ExitSearchBox' 'Dogfood C'
 $quick=WaitElement Id 'QuickNodes'
 $row=$quick.FindAll($T::Descendants,[System.Windows.Automation.PropertyCondition]::new($U::ControlTypeProperty,$Type::ListItem))
 Need ($row.Count-eq 1-and$row[0].Current.ProcessId-eq$gui.Id) 'Exact single filtered failing proxy row'
 (Pattern $row[0] ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()
 $picked=WaitElement Id 'ExitButton' $ButtonType
 Need ($picked.Current.Name.EndsWith('Dogfood C',[StringComparison]::Ordinal)) 'Actual fixed failing member selected'
 $begin=[DateTimeOffset]::UtcNow;InvokePeer (ConnectState 'Connect' 15000);$attempt=WaitAttempt $begin
 Need ($attempt.Outcome-cne'Reachable') 'Actual no-upstream attempt falsely declared reachable'
 if($attempt.Outcome-in@('Failed','CancelledOrDeadline')){
  $null=ConnectState 'Connect'
  $bad=@{good=$false;scope='actual typed startup failure, no mixed session claimed'}
  $failedFrame=Frame 'failed'
 }else{
  $null=ConnectState 'Disconnect'
  $bad=FetchFixed (OwnedMixedPort);Need (!$bad.good) 'Unexpected direct fallback when selected synthetic upstream rejects content'
  $failedFrame=Frame 'failed'
  InvokePeer (ConnectState 'Disconnect');$null=ConnectState 'Connect'
 }
 Mark 'actual-public-failed-no-direct-fallback' @{frame=$failedFrame;journalOutcome=$attempt.Outcome;failure=$attempt.Failure;actualFetchGood=$bad.good}
 InvokePeer (WaitElement Id 'ExitButton' $ButtonType)
 (Pattern (WaitElement Name 'Automatic' $ListItemType) ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()
 $begin=[DateTimeOffset]::UtcNow;InvokePeer (ConnectState 'Connect' 15000);$attempt=WaitAttempt $begin;$null=ConnectState 'Disconnect'
 $v=FetchFixed (OwnedMixedPort);Need $v.good 'Actual public recovery failed';Need ((ProxyState)-ceq$beforeProxy) 'Recovered local-only changed original Windows proxy'
 Mark 'actual-public-recovered' @{bytes=$v.bytes;sha256=$v.sha256;frame=Frame 'recovered';actualJournalOutcome=$attempt.Outcome}
 InvokePeer (ConnectState 'Disconnect');$null=ConnectState 'Connect'
 $stage='ordinary-exit';Navigate 'Nav3'
 InvokePeer (WaitElement Id 'OpenSessionEvents' $ButtonType)
 $null=WaitElement Name 'Copy recent diagnosis' $ButtonType
 Mark 'session-events-opened' @{frame=Frame 'session-events';actualRecentDiagnostic=$true}
 InvokePeer (WaitElement Name 'Close' $ButtonType)
 function QuitGui{
  Navigate 'Nav3'
  (Pattern (WaitElement Name 'Quit' $ListItemType) ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()
  $p=Join-Path $root 'close-behavior.txt';$d=[DateTime]::UtcNow.AddSeconds(8)
  do{if((Test-Path -LiteralPath $p)-and[IO.File]::ReadAllText($p).Trim()-ceq 'exit'){break};Start-Sleep -Milliseconds 100}while([DateTime]::UtcNow-lt$d)
  Need ((Test-Path -LiteralPath $p)-and[IO.File]::ReadAllText($p).Trim()-ceq 'exit') 'Actual Quit preference persisted through native selector'
  $gui.Refresh();[uint32]$owner=0;$handle=$gui.MainWindowHandle
  Need ([WeaveDogfood.Native]::GetWindowThreadProcessId($handle,[ref]$owner)-ne 0-and$owner-eq$gui.Id) 'Owned window before exit'
  Need ($gui.CloseMainWindow()-and$gui.WaitForExit(15000)) 'Actual normal owned GUI exit'
  Need ($gui.ExitCode-eq 0-and(ProxyState)-ceq$beforeProxy) 'Exact normal exit and original Windows proxy'
 }
 QuitGui;Mark 'normal-exit' @{exitCode=0;proxyUnchanged=$true}
 $previousPid=$gui.Id;$gui.Dispose();$gui=$null
 $stage='persisted-ordinary-reopen';$gui=NewGui
 Need ($gui.Id-ne$previousPid) 'New ordinary app lifetime required'
 Navigate 'Nav3';InvokePeer (WaitElement Id 'DefaultGroupRow' $ButtonType)
 foreach($name in ('Dogfood A','Dogfood B','Dogfood C')){
  $selected=(Pattern (WaitElement Name $name $ListItemType) ([System.Windows.Automation.SelectionItemPattern]::Pattern)).Current.IsSelected
  Need ($selected-eq($name-cne'Dogfood C')) 'Actual persisted selected group after normal restart'
 }
 Mark 'ordinary-reopen-persisted-group' @{frame=Frame 'restart-group';ownPid=$gui.Id;previousPid=$previousPid;selectedCount=2}
 InvokePeer (WaitElement Name 'Cancel' $ButtonType)
 QuitGui;Mark 'reopened-normal-exit' @{exitCode=0;proxyUnchanged=$true}
 $r=RetireRelays
 $good=@($r|Where-Object {$_.name -in @('A','B')});$deny=@($r|Where-Object name -eq 'C')
 Need ($good.Count-eq 2-and$deny.Count-eq 1-and($good|Measure-Object forwarded -Sum).Sum-ge 2-and$deny[0].rejected-gt 0-and$deny[0].forwarded-eq 0) 'Real allow and reject selected relay observed, not direct substitution'
 Mark 'exact-relay-retirement' @{actualAllowedForwards=($good|Measure-Object forwarded -Sum).Sum;actualDenied=$deny[0].rejected}
 $success=$true
}
finally{
 if($gui-and!$gui.HasExited){$gui.Kill($true);$null=$gui.WaitForExit(10000)}
 if($gui){$gui.Dispose()}
 if($relays.Count){try{$null=RetireRelays}catch{$success=$false}}
 $env:WEAVE_DATA_ROOT=$null;$env:WEAVE_PREVIEW_LANGUAGE=$null;$env:WEAVE_UI_CAPTURE=$null;$env:TEMP=$oldTemp[0];$env:TMP=$oldTemp[1]
 [ordered]@{scope='actual isolated ordinary first launch+UI import+curated group+local mode public normal/failure/recovery';passed=$success;stage=$stage;exactProxyUnchanged=((ProxyState)-ceq$beforeProxy);rows=$results.Count}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $out 'dogfood-011-terminal.json') -Encoding utf8
}
Need $success 'Dogfood actual journey incomplete'
