# Exact manifest-bound helper: only real owned UIA actions and bounded
# synthetic fixture source. No production/network/system interaction.
function ReviewQa-Menu([string]$Tag,[string]$Id,[string]$Name){
 Select-Profile $Tag
 $tools=Find-Id TypedQaTools;if($Mode -ceq 'reviewed-profile-reopen'){$tools=Ensure-HeldVisible $tools 'TypedQaTools' $true};Invoke-Owned $tools (Local 'Subscription tools' '订阅工具') ([System.Windows.Automation.ControlType]::Button)
 $item=Find-OwnedUniqueId $Id;$peer=Owned-HeldPeerProof $item
 Invoke-Owned $item $Name ([System.Windows.Automation.ControlType]::MenuItem)
 return $peer
}
function ReviewQa-Form([string]$Name,[string]$Url,[string]$Kind){
 Navigate-Owned Nav1
 $already=$false
 try{$e=Find-Id FeatureImportName $script:w 1;$e=Ensure-HeldVisible $e 'FeatureImportName' $true;$already=(-not $e.Current.IsOffscreen -and $e.Current.IsEnabled)}catch{if($script:unsafeCase){throw}}
 if(-not $already){$null=Feature-Button TypedQaAdd 'Import subscription'}
 $n=Network-SetInput FeatureImportName $Name
 if($Kind -ceq 'url'){
  $u=Network-SetInput CameraQaUrl $Url
  $b=Feature-Button ReviewQaUrlImport 'Import link'
  return [ordered]@{name=$n;url=$u;button=$b;kind=$Kind}
 }
 $b=Feature-Button ReviewQaFileImport 'File / Client export'
 return [ordered]@{name=$n;button=$b;kind=$Kind}
}
function ReviewQa-Choice([string]$Id){
 Navigate-Owned Nav0
 $a=Dashboard-Select $Id
 Navigate-Owned Nav1
 return $a
}
function ReviewQa-TextCandidate($Dialog,[string]$Expected){
 $desc=@($Dialog.FindAll($Depth,$allCondition));Assert-QA ($desc.Count -le 160) 'bounded owned review descendants'
 $all=@(foreach($e in $desc){
  Require-Owned $e
  if((Canonical-ReviewText $e.Current.Name) -ceq $Expected){Owned-HeldPeerProof $e}
 })
 $body=Select-ReviewContentProof $all $script:p.Id $Expected
 return [ordered]@{body=$body;candidates=$all}
}
function ReviewQa-ReviewView([string]$Expected,[string]$Button,[int]$Target){
 $dlg=Find-OwnedUniqueId 'TypedQaActualReviewDialog';Require-Owned $dlg
 Assert-QA ($dlg.Current.ControlType -eq [System.Windows.Automation.ControlType]::Window -and -not $dlg.Current.IsOffscreen) 'actual owned review ContentDialog'
 $title='Review subscription update'
 $titles=@(foreach($e in $dlg.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and $e.Current.Name -ceq $title -and -not $e.Current.IsOffscreen){Owned-HeldPeerProof $e}})
 Assert-QA ($dlg.Current.Name -ceq $title -or $titles.Count -eq 1) 'actual review title'
 $scroll=Find-Id ReviewQaScroll $dlg;Require-Owned $scroll;$pat=$null
 $can=$scroll.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$pat)
 $scrollable=$false;$pct=-1.0;$viewSize=100.0
 if($can){
  $axis=[System.Windows.Automation.ScrollPattern]$pat;$scrollable=$axis.Current.VerticallyScrollable
  if($scrollable){
   if([math]::Abs($axis.Current.VerticalScrollPercent-$Target)-gt 0.1){$axis.SetScrollPercent([System.Windows.Automation.ScrollPattern]::NoScroll,$Target)}
   $clock=[Diagnostics.Stopwatch]::StartNew()
   do{Start-Sleep -Milliseconds 65;$pct=$axis.Current.VerticalScrollPercent}while([math]::Abs($pct-$Target)-gt 0.1 -and $clock.ElapsedMilliseconds -lt 1700)
   $viewSize=$axis.Current.VerticalViewSize
   Assert-QA ([math]::Abs($pct-$Target)-le 0.1 -and $viewSize -gt 0 -and $viewSize -lt 100) 'actual bounded review scroll position'
  }
 }
 $raw=ReviewQa-TextCandidate $dlg $Expected
 $cancel=Inspector-Button $dlg 'Cancel' $true;$approve=Inspector-Button $dlg 'Confirm replacement' $true
 $d=Owned-HeldPeerProof $dlg;$pane=Owned-HeldPeerProof $scroll
 $p=@($d,$pane,(Owned-HeldPeerProof $cancel),(Owned-HeldPeerProof $approve))
 CameraQa-InModal $dlg $p
 # The whole Text peer must fit when no scroll is necessary. When it is
 # larger, preserve real scroll geometry & exact semantic body plus two
 # full frames, never pretend an offscreen block was wholly visible.
 if(-not $scrollable){
  Require-VisibleShotPeer $raw.body $script:heldInitialViewport.frame
  Assert-QA ($raw.body.left -ge $pane.left -and $raw.body.top -ge $pane.top -and $raw.body.left+$raw.body.width -le $pane.left+$pane.width+2 -and $raw.body.top+$raw.body.height -le $pane.top+$pane.height+2) 'actual unscrollable review text clipping'
  $p+=@($raw.body)
 }
 return [ordered]@{peers=$p;body=$raw.body;candidates=$raw.candidates;title=$title;titlePeers=$titles;scrollable=$scrollable;percent=$pct;viewSize=$viewSize;decision=if($Button -ceq 'Cancel'){$cancel}else{$approve}}
}
function ReviewQa-ReviewShot([string]$Label,[string]$Expected,[string]$Button,[int]$Target){
 $a=ReviewQa-ReviewView $Expected $Button $Target
 Save-Shot $Label $a.peers
 $b=ReviewQa-ReviewView $Expected $Button $Target
 $ra=[ordered]@{};$rb=[ordered]@{}
 foreach($k in @('peers','body','candidates','title','titlePeers','scrollable','percent','viewSize')){$ra[$k]=$a[$k];$rb[$k]=$b[$k]}
 Assert-QA (($ra|ConvertTo-Json -Depth 12 -Compress) -ceq ($rb|ConvertTo-Json -Depth 12 -Compress)) 'actual stable complete review peers and viewport'
 return [ordered]@{label=$Label;before=$ra;after=$rb}
}
function ReviewQa-Decision([string]$Stage,[bool]$Approve,[string]$Inject=''){
 $name=if($Stage -ceq 'legacy-named-update'){'feature-named-review'}else{'review-body-'+$Stage}
 $app=Read-CaseJson $name 10
 $expected=Canonical-ReviewText $app.text
 Assert-QA ($expected.Length -gt 40 -and -not $expected.Contains('qa-private-marker') -and -not $expected.Contains('192.0.2.') -and -not $expected.Contains('https://')) 'actual redacted review body'
 $button=if($Approve){'Confirm replacement'}else{'Cancel'}
 $top=ReviewQa-ReviewShot ('reviewed-'+$Stage+'-top') $expected $button 0
 $bottom=ReviewQa-ReviewShot ('reviewed-'+$Stage+'-bottom') $expected $button 100
 Assert-QA ($top.after.peers[0].runtimeId -ceq $bottom.after.peers[0].runtimeId -and $top.after.peers[1].runtimeId -ceq $bottom.after.peers[1].runtimeId -and $top.after.body.runtimeId -ceq $bottom.after.body.runtimeId -and $top.after.scrollable -eq $bottom.after.scrollable) 'actual same modal and complete body across scrolling'
 if($top.after.scrollable){
  $p=$top.after.peers[1];$b0=$top.after.body;$b1=$bottom.after.body;$dy=$b0.top-$b1.top
  # Full optical coverage requires the actual body to move, fit horizontal
  # bounds and have overlapping top/bottom visible regions. No synthetic viewport.
  Assert-QA ($dy -gt 0 -and $dy -le $p.height+2 -and $b0.top -ge $p.top-2 -and $b1.top+$b1.height -le $p.top+$p.height+2 -and
   $b0.height -eq $b1.height -and $b0.width -eq $b1.width -and $b0.left -ge $p.left-2 -and $b0.left+$b0.width -le $p.left+$p.width+2) 'actual review two-frame coverage unconfirmed'
 }
 if($Inject){
  Write-NewUtf8 (Join-Path $CaseRoot ($Inject+'.inject')) ($Inject+'-inject')
  $null=Read-CaseJson ($Inject+'-injected') 8
 }
 $last=ReviewQa-ReviewView $expected $button 100
 Assert-QA ($last.peers[0].runtimeId -ceq $bottom.after.peers[0].runtimeId -and $last.body.runtimeId -ceq $bottom.after.body.runtimeId) 'same reviewed body before actual decision'
 $p=Owned-HeldPeerProof $last.decision
 Assert-QA (@($bottom.after.peers|Where-Object {$_.runtimeId -ceq $p.runtimeId -and $_.name -ceq $button}).Count -eq 1) 'same exact reviewed decision peer'
 Invoke-Owned $last.decision $button ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{stage=$Stage;app=$app;top=$top;bottom=$bottom;decision=$p;approved=$Approve;injected=[bool]$Inject}
}
function ReviewQa-Undo([string]$Stage,[bool]$Approve,[string]$Inject=''){
 $menu=ReviewQa-Menu 'good' ReviewQaUndo 'Undo refresh'
 $app=Read-CaseJson ('review-undo-'+$Stage) 8
 $dlg=CameraQa-Modal ReviewQaUndoDialog 'Undo last profile update'
 $expected=Canonical-ReviewText $app.text
 $content=(ReviewQa-TextCandidate $dlg $expected).body
 $cancel=Inspector-Button $dlg 'Cancel' $true;$restore=Inspector-Button $dlg 'Restore' $true
 $peers=@((Owned-HeldPeerProof $dlg),$content,(Owned-HeldPeerProof $cancel),(Owned-HeldPeerProof $restore));CameraQa-InModal $dlg $peers
 Save-Shot ('undo-'+$Stage) $peers
 if($Inject){Write-NewUtf8 (Join-Path $CaseRoot ($Inject+'.inject')) ($Inject+'-inject');$null=Read-CaseJson ($Inject+'-injected') 8}
 $d=CameraQa-Modal ReviewQaUndoDialog 'Undo last profile update';$b=Inspector-Button $d $(if($Approve){'Restore'}else{'Cancel'}) $true
 $after=@((Owned-HeldPeerProof $d),(ReviewQa-TextCandidate $d $expected).body,(Owned-HeldPeerProof (Inspector-Button $d 'Cancel' $true)),(Owned-HeldPeerProof (Inspector-Button $d 'Restore' $true)))
 Assert-QA (($after|ConvertTo-Json -Depth 12 -Compress) -ceq ($peers|ConvertTo-Json -Depth 12 -Compress)) 'actual same undo dialog'
 $action=Owned-HeldPeerProof $b;Invoke-Owned $b $(if($Approve){'Restore'}else{'Cancel'}) ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{menu=$menu;app=$app;before=$peers;after=$after;decision=$action;approved=$Approve;injected=[bool]$Inject}
}
function ReviewQa-Edit {
 $menu=ReviewQa-Menu 'bad' ReviewQaEdit 'Edit'
 $dlg=CameraQa-Modal ReviewQaEditDialog 'Edit subscription'
 $input=Find-Id ReviewQaEditUrl $dlg;Require-Owned $input;$vp=$null
 Assert-QA ($input.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$vp) -and $input.Current.IsEnabled -and -not $input.Current.IsOffscreen) 'actual editable subscription URL'
 $v=[System.Windows.Automation.ValuePattern]$vp;Assert-QA ($v.Current.Value -ceq 'https://refresh-qa.invalid/bad') 'exact old synthetic source';$v.SetValue('https://refresh-qa.invalid/moved')
 Assert-QA ($v.Current.Value -ceq 'https://refresh-qa.invalid/moved') 'actual moved source edit'
 $button=Inspector-Button $dlg 'Save' $true;$peers=@((Owned-HeldPeerProof $dlg),(Owned-HeldPeerProof $input),(Owned-HeldPeerProof $button))
 CameraQa-InModal $dlg $peers;Save-Shot 'direct-move-edit' $peers
 Invoke-Owned $button 'Save' ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{menu=$menu;peers=$peers;value='https://refresh-qa.invalid/moved'}
}
function ReviewQa-OwnedEscape {
 $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [long]$h -eq $script:heldInitialViewport.ownedHwnd) 'actual owned Escape'
 $focus=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focus
 $tick=[Diagnostics.Stopwatch]::GetTimestamp();[Windows.Forms.SendKeys]::SendWait('{ESC}')
 return [ordered]@{ownedHwnd=[long]$h;ownedPid=$script:p.Id;focus=(Peer-Proof $focus);tick=$tick}
}
# Targeted native CUIAutomation8 read-only probe. Exact embedded C# is also
# compiled (without activation) in the standalone early QA preflight.
function ReviewQa-EnsureNativeUia8Hit {
 if(-not ('WeaveQaNativeUia8.HitGate' -as [type])){
  Add-Type -TypeDefinition @'
// Source-only V33 QA probe, never shipped. Official Microsoft WinSDK header
// 5a6e088a7e520ebb6688e2fb98dddd1e293c52fc UIAutomationClient.h; no input API.
// CUIAutomation8 intentionally selected (different modern proxy providers).
using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;

namespace WeaveQaNativeUia8 {
    [StructLayout(LayoutKind.Sequential)] internal struct POINT {
        internal int X, Y;
        internal POINT(int x,int y){X=x;Y=y;}
    }
    // Sequential IUnknown vtable prefixes, precisely the documented slots
    // through last used method. Unused pointer slots are never called.
    [ComImport, Guid("30cbe57d-d9d0-452a-ab13-7ac5ac4825ee"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IAutomationPrefix {
        [PreserveSig] int CompareElements(IntPtr el1,IntPtr el2,out int same);
        [PreserveSig] int CompareRuntimeIds(IntPtr id1,IntPtr id2,out int same);
        [PreserveSig] int GetRootElement(out IntPtr element);
        [PreserveSig] int ElementFromHandle(IntPtr hwnd,out IntPtr element);
        [PreserveSig] int ElementFromPoint(POINT pt,[MarshalAs(UnmanagedType.Interface)] out IElementPrefix element);
        [PreserveSig] int GetFocusedElement(out IntPtr element);
        [PreserveSig] int GetRootElementBuildCache(IntPtr cache,out IntPtr element);
        [PreserveSig] int ElementFromHandleBuildCache(IntPtr hwnd,IntPtr cache,out IntPtr element);
        [PreserveSig] int ElementFromPointBuildCache(POINT pt,IntPtr cache,out IntPtr element);
        [PreserveSig] int GetFocusedElementBuildCache(IntPtr cache,out IntPtr element);
        [PreserveSig] int CreateTreeWalker(IntPtr condition,out IntPtr walker);
        [PreserveSig] int get_ControlViewWalker(out IntPtr walker);
        [PreserveSig] int get_ContentViewWalker(out IntPtr walker);
        [PreserveSig] int get_RawViewWalker([MarshalAs(UnmanagedType.Interface)] out IWalkerPrefix walker);
    }
    [ComImport, Guid("d22108aa-8ac5-49a5-837b-37bbb3d7591e"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IElementPrefix {
        [PreserveSig] int SetFocus(); // Unused, never called.
        [PreserveSig] int GetRuntimeId([MarshalAs(UnmanagedType.SafeArray,SafeArraySubType=VarEnum.VT_I4)] out int[] ids);
        [PreserveSig] int FindFirst(int scope,IntPtr condition,out IntPtr element);
        [PreserveSig] int FindAll(int scope,IntPtr condition,out IntPtr array);
        [PreserveSig] int FindFirstBuildCache(int scope,IntPtr condition,IntPtr cache,out IntPtr element);
        [PreserveSig] int FindAllBuildCache(int scope,IntPtr condition,IntPtr cache,out IntPtr array);
        [PreserveSig] int BuildUpdatedCache(IntPtr cache,out IntPtr element);
        [PreserveSig] int GetCurrentPropertyValue(int propertyId,[MarshalAs(UnmanagedType.Struct)] out object value);
        [PreserveSig] int GetCurrentPropertyValueEx(int propertyId,int ignoreDefaultValue,[MarshalAs(UnmanagedType.Struct)] out object value);
    }
    [ComImport, Guid("4042c624-389c-4afc-a630-9df854a541fc"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IWalkerPrefix {
        [PreserveSig] int GetParentElement([MarshalAs(UnmanagedType.Interface)] IElementPrefix element,[MarshalAs(UnmanagedType.Interface)] out IElementPrefix parent);
    }
    // Official property constants only. No Name/HelpText/foreign strings.
    internal static class PropertyIds {
        internal const int ProcessId=30002,ControlType=30003,IsEnabled=30010,AutomationId=30011,IsOffscreen=30022;
    }
    public interface IHitElement {
        int? ProcessId();
        int[] RuntimeId();
        string AutomationId();
        int? ControlType();
        bool? IsEnabled();
        bool? IsOffscreen();
    }
    public interface IHitBackend:IDisposable {
        IHitElement FromPoint(int x,int y);
        IHitElement Parent(IHitElement element);
    }
    public sealed class HitRow {
        public int depth {get;set;}
        public int? pid {get;set;}
        public bool ownerCheckPassed {get;set;}
        public string runtimeId {get;set;}
        public string runtimeReadStatus {get;set;}="not-read";
        public bool runtimeMatches {get;set;}
        public bool? idMatches {get;set;}
        public bool? typeMatches {get;set;}
        public bool? visible {get;set;}
        public bool? enabled {get;set;}
    }
    public sealed class HitProof {
        public string schema {get;}="native-uia8-exact-hit-v1";
        public string provider {get;}="CUIAutomation8";
        public string phase {get;set;}="request";
        public int ownedPid {get;set;}
        public long ownedHwnd {get;set;}
        public int x {get;set;}
        public int y {get;set;}
        public string expectedRuntimeId {get;set;}
        public int expectedControlType {get;set;}
        public bool completed {get;set;}
        public int? errorHResult {get;set;}
        public List<HitRow> rows {get;}=new List<HitRow>();
    }
    public static class HitGate {
        private static bool Numeric(int[] ids)=>ids!=null&&ids.Length>0&&ids.Length<=32;
        private static string Key(int[] ids)=>Numeric(ids)?string.Join(":",Array.ConvertAll(ids,x=>x.ToString(CultureInfo.InvariantCulture))):null;
        private static int[] Parse(string key){
            if(string.IsNullOrEmpty(key)||key.Length>383)return null;
            string[] pieces=key.Split(':');if(pieces.Length<1||pieces.Length>32)return null;
            int[] values=new int[pieces.Length];
            for(int i=0;i<pieces.Length;i++)
                if(!int.TryParse(pieces[i],NumberStyles.AllowLeadingSign,CultureInfo.InvariantCulture,out values[i])||
                   values[i].ToString(CultureInfo.InvariantCulture)!=pieces[i])return null;
            return values;
        }
        // Only read-only backend methods. This narrow target is the original
        // synthetic QA Bad ListItem, numeric UIA_ControlTypeId = 50007.
        public static HitProof Evaluate(Func<IHitBackend> create,int pid,long hwnd,int x,int y,string targetRuntime,string targetId,int targetType) {
            int[] expected=Parse(targetRuntime);
            var result=new HitProof{ownedPid=pid,ownedHwnd=hwnd,x=x,y=y,expectedRuntimeId=Key(expected),expectedControlType=targetType};
            if(create==null||pid<=0||hwnd<=0||expected==null||targetId!="TypedQa-bad"||targetType!=50007)return result;
            IHitBackend backend=null;
            try {
                result.phase="activate";backend=create();if(backend==null)return result;
                result.phase="from-point";IHitElement element=backend.FromPoint(x,y);
                var seen=new HashSet<string>(StringComparer.Ordinal);
                for(int depth=0;element!=null&&depth<16;depth++) {
                    var row=new HitRow{depth=depth};result.rows.Add(row);result.phase="owner";
                    row.pid=element.ProcessId();
                    if(row.pid!=pid){
                        // Same bounded diagnostic as V32: one opaque numeric
                        // runtime ID from the adverse reference, no foreign
                        // semantic/name/children/parent reads and never admit.
                        try {row.runtimeId=Key(element.RuntimeId());row.runtimeReadStatus=row.runtimeId!=null?"numeric":"unavailable";}
                        catch {row.runtimeReadStatus="unavailable";}
                        return result;
                    }
                    row.ownerCheckPassed=true;result.phase="runtime";
                    int[] ids=element.RuntimeId();row.runtimeId=Key(ids);
                    row.runtimeReadStatus=row.runtimeId!=null?"numeric":"unavailable";
                    if(row.runtimeId==null)return result;
                    if(!seen.Add(row.runtimeId)){result.phase="repeated-id";return result;}
                    row.runtimeMatches=ids.SequenceEqual(expected);
                    if(row.runtimeMatches) {
                        result.phase="semantic";
                        row.idMatches=string.Equals(element.AutomationId(),targetId,StringComparison.Ordinal);
                        if(row.idMatches!=true)return result;
                        row.typeMatches=element.ControlType()==targetType;if(row.typeMatches!=true)return result;
                        row.visible=element.IsOffscreen()==false;if(row.visible!=true)return result;
                        row.enabled=element.IsEnabled()==true;if(row.enabled!=true)return result;
                        result.phase="matched";result.completed=true;return result;
                    }
                    result.phase="parent";element=backend.Parent(element);
                }
                result.phase=element==null?"no-element":"depth-limit";return result;
            }
            catch(Exception ex){result.errorHResult=ex.HResult;result.completed=false;return result;}
            finally {
                if(backend!=null) {
                    try{backend.Dispose();}
                    catch(Exception ex){result.phase="cleanup";result.errorHResult=ex.HResult;result.completed=false;}
                }
            }
        }
        [SupportedOSPlatform("windows")]
        public static HitProof ProbeWindows(int pid,long hwnd,int x,int y,string targetRuntime,string targetId,int targetType) =>
            Evaluate(()=>new NativeBackend(),pid,hwnd,x,y,targetRuntime,targetId,targetType);
    }
    [SupportedOSPlatform("windows")]
    internal sealed class NativeBackend:IHitBackend {
        readonly IAutomationPrefix automation;
        IWalkerPrefix walker;
        readonly List<object> references=new List<object>();
        private T Keep<T>(T value) where T:class{
            if(value!=null&&!references.Any(x=>ReferenceEquals(x,value)))references.Add(value);
            return value;
        }
        static void Check(int hr){if(hr<0)Marshal.ThrowExceptionForHR(hr);}
        public NativeBackend(){
            Type t=Type.GetTypeFromCLSID(new Guid("e22ad333-b25f-460c-83d0-0581107395c9"),true);
            object value=Activator.CreateInstance(t);
            try{automation=(IAutomationPrefix)value;Keep(value);}
            catch{if(value!=null&&Marshal.IsComObject(value))Marshal.ReleaseComObject(value);throw;}
        }
        sealed class Element:IHitElement {
            internal readonly IElementPrefix Value;
            internal Element(IElementPrefix v){Value=v;}
            private object Property(int id){
                Check(Value.GetCurrentPropertyValueEx(id,1,out object v)); // no defaults
                return v;
            }
            public int? ProcessId()=>Property(PropertyIds.ProcessId) is int v?v:(int?)null;
            public int[] RuntimeId(){Check(Value.GetRuntimeId(out int[] ids));return ids;}
            public string AutomationId()=>Property(PropertyIds.AutomationId) as string;
            public int? ControlType()=>Property(PropertyIds.ControlType) is int v?v:(int?)null;
            public bool? IsEnabled()=>Property(PropertyIds.IsEnabled) is bool v?v:(bool?)null;
            public bool? IsOffscreen()=>Property(PropertyIds.IsOffscreen) is bool v?v:(bool?)null;
        }
        public IHitElement FromPoint(int x,int y){
            Check(automation.ElementFromPoint(new POINT(x,y),out IElementPrefix value));
            return value!=null?new Element(Keep(value)):null;
        }
        public IHitElement Parent(IHitElement element){
            if(!(element is Element e))throw new InvalidOperationException();
            if(walker==null){Check(automation.get_RawViewWalker(out walker));Keep(walker);}
            if(walker==null)throw new InvalidOperationException();
            Check(walker.GetParentElement(e.Value,out IElementPrefix parent));
            return parent!=null?new Element(Keep(parent)):null;
        }
        public void Dispose(){
            Exception first=null;
            for(int i=references.Count-1;i>=0;i--)
                try{if(Marshal.IsComObject(references[i]))Marshal.ReleaseComObject(references[i]);}
                catch(Exception e){if(first==null)first=e;}
            references.Clear();
            if(first!=null)throw first;
        }
    }
}

'@
 }
}
# Diagnostic only. No arbitrary provider strings, labels, clipboard, HWNDs
# outside the existing owned native hit, or traversal beyond adverse owner.
# Preserve the original admitted runtime/type/visibility and physical action.
function ReviewQa-HitRuntime($Values){
 $a=@($Values)
 if($a.Count -lt 1 -or $a.Count -gt 32){return $null}
 foreach($v in $a){if($v -isnot [int]){return $null}}
 return ($a -join ':')
}
function ReviewQa-HitJournal([string]$Endpoint,[int]$X,[int]$Y,[long]$Hwnd){
 return [ordered]@{schema='physical-hit-chain-red-v1';endpoint=$Endpoint;ownedPid=$script:p.Id;ownedHwnd=$Hwnd;x=$X;y=$Y;phase='from-point';rows=@();errorHResult=$null;completed=$false}
}
function ReviewQa-DragHit($Peer,[int]$X,[int]$Y,[long]$Hwnd,$Journal){
 # Same FromPoint, same RawViewWalker, same 16-element bound; diagnostics
 # are memory-only on success. A foreign/unknown element remains RED.
 $p=$null
 try{
  $p=[System.Windows.Automation.AutomationElement]::FromPoint([System.Windows.Point]::new($X,$Y))
  $Journal.phase='walker'
  $walk=[System.Windows.Automation.TreeWalker]::RawViewWalker
  for($depth=0;$null -ne $p -and $depth -lt 16;$depth++){
   $row=[ordered]@{depth=$depth;pid=$null;ownerCheckPassed=$false;runtimeId=$null;runtimeReadStatus='not-read';runtimeMatches=$false;idMatches=$null;typeMatches=$null;visible=$null;enabled=$null}
   $Journal.rows+=@($row);$Journal.phase='owner'
   try{Require-Owned $p $row;$row.ownerCheckPassed=$true}
   catch{
    # Only numeric runtime identity of the exact adverse reference; never
    # read foreign Name, semantic ID or descendants, never continue walking.
    try{$row.runtimeId=ReviewQa-HitRuntime $p.GetRuntimeId();$row.runtimeReadStatus=if($null -ne $row.runtimeId){'numeric'}else{'unavailable'}}
    catch{$row.runtimeReadStatus='unavailable'}
    throw
   }
   $Journal.phase='runtime'
   $rawId=$p.GetRuntimeId();$id=($rawId -join ':')
   $row.runtimeId=ReviewQa-HitRuntime $rawId
   $row.runtimeReadStatus=if($null -ne $row.runtimeId){'numeric'}else{'unavailable'}
   $row.runtimeMatches=$id -ceq $Peer.runtimeId
   if($row.runtimeMatches){
    $Journal.phase='semantic'
    # Preserve the exact original short-circuit property-access order.
    $row.idMatches=$p.Current.AutomationId -ceq $Peer.id
    if($row.idMatches){$row.typeMatches=$p.Current.ControlType.ProgrammaticName -ceq $Peer.type}
    if($row.typeMatches){$row.visible=-not $p.Current.IsOffscreen}
    if($row.visible){$row.enabled=$p.Current.IsEnabled}
    Assert-QA ($row.idMatches -and $row.typeMatches -and $row.visible -and $row.enabled) 'actual exact source/target hit peer'
    $Journal.phase='matched';$Journal.completed=$true
    return [ordered]@{id=$Peer.id;runtimeId=$id;pid=$script:p.Id;hwnd=$Hwnd;x=$X;y=$Y;depth=$depth}
   }
   $Journal.phase='parent'
   $p=$walk.GetParent($p)
  }
  $Journal.phase=if($null -eq $p){'no-element'}else{'depth-limit'}
  throw 'Actual drag point did not hit exact owned source/target'
 }catch{
  $Journal.errorHResult=[int]$_.Exception.HResult
  throw
 }
}
function ReviewQa-EnsurePhysicalInput {
  if(-not ('ReviewQaPointer28' -as [type])){
  Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class ReviewQaPointer28 {
 [StructLayout(LayoutKind.Sequential)] public struct POINT {public int X,Y;}
 [StructLayout(LayoutKind.Sequential)] public struct MOUSEINPUT {public int dx,dy;public uint data,flags,time;public UIntPtr extra;}
 [StructLayout(LayoutKind.Sequential)] public struct KEYBDINPUT {public ushort vk,scan;public uint flags,time;public UIntPtr extra;}
 [StructLayout(LayoutKind.Explicit)] public struct INPUTUNION {[FieldOffset(0)]public MOUSEINPUT mouse;[FieldOffset(0)]public KEYBDINPUT keyboard;}
 [StructLayout(LayoutKind.Sequential)] public struct INPUT {public uint kind;public INPUTUNION data;}
 public sealed class Hit { public int x,y;public long hit,root,foreground;public uint pid; }
 public sealed class Desk { public int left,top,width,height,dragX,dragY; }
 public sealed class Token { public bool known;public bool? elevated;public int error; }
 [DllImport("user32.dll",SetLastError=true)] public static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll",SetLastError=true)] public static extern bool GetCursorPos(out POINT p);
 [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")] private static extern IntPtr GetAncestor(IntPtr hwnd,uint flags);
 [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 [DllImport("user32.dll")] private static extern short GetAsyncKeyState(int vk);
 [DllImport("user32.dll")] private static extern int GetSystemMetrics(int index);
 [DllImport("user32.dll",SetLastError=true)] private static extern uint SendInput(uint count,INPUT[] inputs,int size);
 [DllImport("kernel32.dll")] private static extern IntPtr GetCurrentProcess();
 [DllImport("advapi32.dll",SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)]
 private static extern bool OpenProcessToken(IntPtr process,uint access,out IntPtr token);
 [DllImport("advapi32.dll",SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)]
 private static extern bool GetTokenInformation(IntPtr token,int kind,out uint result,uint size,out uint returned);
 [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)] private static extern bool CloseHandle(IntPtr handle);
 public static bool Held(int vk){
  if(vk!=1&&vk!=2&&vk!=16&&vk!=17&&vk!=18)throw new ArgumentOutOfRangeException(nameof(vk));
  return ((ushort)GetAsyncKeyState(vk)&0x8000)!=0;
 }
 public static bool LeftDown()=>Held(1);
 public static Token OwnToken(){
  if(!OpenProcessToken(GetCurrentProcess(),8,out var t))return new Token{known=false,elevated=null,error=Marshal.GetLastWin32Error()};
  try{if(!GetTokenInformation(t,20,out var val,4,out var len))return new Token{known=false,elevated=null,error=Marshal.GetLastWin32Error()};return len==4&&val<=1?new Token{known=true,elevated=val==1,error=0}:new Token{known=false,elevated=null,error=-1};}finally{CloseHandle(t);}
 }
 public static Desk GetDesk()=>new Desk{left=GetSystemMetrics(76),top=GetSystemMetrics(77),width=GetSystemMetrics(78),height=GetSystemMetrics(79),dragX=GetSystemMetrics(68),dragY=GetSystemMetrics(69)};
 public static Hit At(int x,int y){
  var h=WindowFromPoint(new POINT{X=x,Y=y});if(h==IntPtr.Zero)throw new InvalidOperationException("No physical point hit");var root=GetAncestor(h,2);if(GetWindowThreadProcessId(h,out var p)==0||root==IntPtr.Zero)throw new InvalidOperationException("No physical point ownership");
  return new Hit{x=x,y=y,hit=h.ToInt64(),root=root.ToInt64(),foreground=GetForegroundWindow().ToInt64(),pid=p};
 }
 public static int Normalize(int pixel,int origin,int span){
  long index=(long)pixel-origin;if(span<2||span>65536||index<0||index>=span)throw new ArgumentOutOfRangeException("physical bounded desktop");
  long low=(index*65536L+span-1)/span;
  long high=((index+1)*65536L+span-1)/span-1;
  return (int)((low+high)/2);
 }
 private static uint Submit(INPUT input){
  if(IntPtr.Size!=8||Marshal.SizeOf<INPUT>()!=40||Marshal.OffsetOf<INPUT>(nameof(INPUT.data)).ToInt32()!=8||Marshal.SizeOf<MOUSEINPUT>()!=32||Marshal.SizeOf<KEYBDINPUT>()!=24||Marshal.SizeOf<INPUTUNION>()!=32)
   throw new InvalidOperationException("Unexpected x64 INPUT layout");
  return SendInput(1,new[]{input},Marshal.SizeOf<INPUT>());
 }
 private static uint SubmitMouse(uint flags,int x=0,int y=0)=>Submit(new INPUT{kind=0,data=new INPUTUNION{mouse=new MOUSEINPUT{dx=x,dy=y,flags=flags}}});
 public static uint Down()=>Down(false);
 public static uint Up()=>Up(false);
 public static uint Down(bool right)=>SubmitMouse(right?8u:2u);
 public static uint Up(bool right)=>SubmitMouse(right?16u:4u);
 public static uint Key(int vk,bool up){
  if(vk!=16&&vk!=17)throw new ArgumentOutOfRangeException(nameof(vk));
  return Submit(new INPUT{kind=1,data=new INPUTUNION{keyboard=new KEYBDINPUT{vk=(ushort)vk,flags=up?2u:0u}}});
 }
 public static uint Move(int x,int y,Desk d)=>SubmitMouse(0x0001|0x2000|0x4000|0x8000,Normalize(x,d.left,d.width),Normalize(y,d.top,d.height));
}
'@
  }
}
function ReviewQa-PhysicalKeys {
 return [ordered]@{left=[ReviewQaPointer28]::Held(1);right=[ReviewQaPointer28]::Held(2);ctrl=[ReviewQaPointer28]::Held(17);shift=[ReviewQaPointer28]::Held(16);alt=[ReviewQaPointer28]::Held(18)}
}
function ReviewQa-PhysicalState([int]$X,[int]$Y){
 $p=[ReviewQaPointer28+POINT]::new();$read=[ReviewQaPointer28]::GetCursorPos([ref]$p)
 return [ordered]@{native=[ReviewQaPointer28]::At($X,$Y);cursor=[ordered]@{x=$p.X;y=$p.Y;read=$read};keys=(ReviewQa-PhysicalKeys)}
}
function ReviewQa-RequirePhysicalState($S,[int]$X,[int]$Y,[long]$Hwnd,[int]$OwnedPid,[bool]$Left,[bool]$Right,[bool]$Ctrl,[bool]$Shift){
 Assert-OwnedSafety ($S.native.pid -eq $OwnedPid -and $S.native.root -eq $Hwnd -and $S.native.foreground -eq $Hwnd -and $S.cursor.read -eq $true -and $S.cursor.x -eq $X -and $S.cursor.y -eq $Y -and $S.keys.left -eq $Left -and $S.keys.right -eq $Right -and $S.keys.ctrl -eq $Ctrl -and $S.keys.shift -eq $Shift -and -not $S.keys.alt) 'actual fresh exact physical owner/cursor/button/modifier state'
}
function ReviewQa-Drag {
 # Exact physical native drag. No direct app handler or synthetic Drop call.
 # Persist a bounded independent input receipt even if the app never observes
 # the gesture; synthetic data only and no external app is touched.
 $j=[ordered]@{schema='review-native-drag-v28';stage='drop-review';phase='locate';completed=$false;failurePhase=$null;ownedPid=$script:p.Id;ownedHwnd=$null;frequency=[Diagnostics.Stopwatch]::Frequency;driverToken=$null;capability=$null;source=$null;target=$null;sourceHit=$null;targetHit=$null;nativeEndpoints=$null;desk=$null;initial=$null;down=$null;press=$null;pressState=$null;start=$null;path=@();motionAttempt=$null;release=$null;cleanup=$null}
 $pressed=$false;$primary=$null;$dpi=$null;$h=[IntPtr]::Zero;$hitJournal=$null
 try{
  $source=Find-OwnedUniqueId ReviewQaDragSource;$source=Ensure-HeldVisible $source 'ReviewQaDragSource' $true
  $p=Visible-PeerAtProbe $source 'Nav1' $false
  $target=Find-OwnedUniqueId Nav1;$q=Owned-HeldPeerProof $target
  Require-VisibleShotPeer $q $script:heldInitialViewport.frame
  Assert-QA ($p.type -ceq 'ControlType.Text' -and $p.name -ceq 'Synthetic QA link' -and $q.id -ceq 'Nav1' -and $p.runtimeId -cne $q.runtimeId) 'actual noninteractive native drag source and original target'
  $j.source=$p;$j.target=$q
  $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [long]$h -eq $script:heldInitialViewport.ownedHwnd) 'actual owned drag foreground'
  $j.ownedHwnd=[long]$h
  ReviewQa-EnsurePhysicalInput
  $j.phase='capability';$j.driverToken=[ReviewQaPointer28]::OwnToken();$j.capability=Read-CaseJson 'review-drag-capability' 2
  Assert-QA ($j.capability.pid -eq $script:p.Id -and $j.capability.stage -ceq 'drop-review' -and $j.capability.sourceText -eq $true) 'actual own app drag capability'
  $dpi=[BatchAWindowCapture]::EnterPhysicalPixels();$j.desk=[ReviewQaPointer28]::GetDesk()
  $sx=[int]($p.left+$p.width/2);$sy=[int]($p.top+$p.height/2);$tx=[int]($q.left+$q.width/2);$ty=[int]($q.top+$q.height/2)
  Add-Type -AssemblyName WindowsBase
  $j.phase='hit';$j.nativeEndpoints=[ordered]@{source=$null;target=$null};$sHit=[ReviewQaPointer28]::At($sx,$sy);$j.nativeEndpoints.source=$sHit;$tHit=[ReviewQaPointer28]::At($tx,$ty);$j.nativeEndpoints.target=$tHit
  foreach($r in @($sHit,$tHit)){Assert-OwnedSafety ($r.pid -eq $script:p.Id -and $r.root -eq [long]$h -and $r.foreground -eq [long]$h) 'actual same owned drag endpoint root'}
  $hitJournal=ReviewQa-HitJournal 'drag-source' $sx $sy ([long]$h)
  $j.sourceHit=ReviewQa-DragHit $p $sx $sy ([long]$h) $hitJournal
  $hitJournal=ReviewQa-HitJournal 'drag-target' $tx $ty ([long]$h)
  $j.targetHit=ReviewQa-DragHit $q $tx $ty ([long]$h) $hitJournal
  $hitJournal=$null
  Assert-OwnedSafety (([math]::Abs($tx-$sx)+[math]::Abs($ty-$sy) -gt 20) -and $j.desk.dragX -gt 0 -and $j.desk.dragY -gt 0 -and -not [ReviewQaPointer28]::LeftDown()) 'actual fresh physical drag threshold/button'
  $j.phase='initial';Assert-OwnedSafety ([ReviewQaPointer28]::SetCursorPos($sx,$sy)) 'actual start pointer'
  Start-Sleep -Milliseconds 65
  $actual=[ReviewQaPointer28+POINT]::new();$read=[ReviewQaPointer28]::GetCursorPos([ref]$actual);$left=[ReviewQaPointer28]::LeftDown()
  $j.initial=[ordered]@{x=$actual.X;y=$actual.Y;tick=[Diagnostics.Stopwatch]::GetTimestamp();left=$left;read=$read}
  Assert-OwnedSafety ($read -and $actual.X -eq $sx -and $actual.Y -eq $sy -and -not $left) 'exact settled start pointer'
  $j.phase='down';$j.down=[ordered]@{tick=$null;inputCount=$null;state=$null}
  $j.down.state=ReviewQa-PhysicalState $sx $sy;ReviewQa-RequirePhysicalState $j.down.state $sx $sy ([long]$h) $script:p.Id $false $false $false $false
  $downTick=[Diagnostics.Stopwatch]::GetTimestamp();$j.down.tick=$downTick;$n=[ReviewQaPointer28]::Down();$pressed=$n -eq 1;$j.down.inputCount=$n
  Assert-OwnedSafety ($pressed) 'actual left-down SendInput count'
  $j.phase='press-ack';$j.press=Read-CaseJson 'review-drag-press' 2
  Assert-QA ($j.press.pid -eq $script:p.Id -and $j.press.device -ceq 'Mouse' -and $j.press.left -eq $true -and $j.press.inside -eq $true -and $j.press.sourceText -eq $true -and $j.press.pointerId -gt 0 -and $j.press.tick -ge $downTick -and [ReviewQaPointer28]::LeftDown()) 'actual own native pointer press confirmed'
  $j.pressState=ReviewQa-PhysicalState $sx $sy;ReviewQa-RequirePhysicalState $j.pressState $sx $sy ([long]$h) $script:p.Id $true $false $false $false
  $j.phase='move'
  for($i=1;$i -le 12;$i++){
   $x=[int]($sx+($tx-$sx)*$i/12);$y=[int]($sy+($ty-$sy)*$i/12)
   $j.motionAttempt=[ordered]@{index=$i;x=$x;y=$y;before=$null;beforeLeft=$null;tick=$null;inputCount=$null;cursor=$null;after=$null;afterLeft=$null;beforeState=$null;afterState=$null}
   $px=if($i -eq 1){$sx}else{$j.path[$i-2].x};$py=if($i -eq 1){$sy}else{$j.path[$i-2].y};$j.motionAttempt.beforeState=ReviewQa-PhysicalState $px $py;ReviewQa-RequirePhysicalState $j.motionAttempt.beforeState $px $py ([long]$h) $script:p.Id $true $false $false $false
   $before=[ReviewQaPointer28]::At($x,$y);$j.motionAttempt.before=$before;$j.motionAttempt.beforeLeft=[ReviewQaPointer28]::LeftDown()
   Assert-OwnedSafety ($before.pid -eq $script:p.Id -and $before.root -eq [long]$h -and $before.foreground -eq [long]$h -and $j.motionAttempt.beforeLeft) 'actual same owned physical drag motion'
   $tick=[Diagnostics.Stopwatch]::GetTimestamp();$j.motionAttempt.tick=$tick;$sent=[ReviewQaPointer28]::Move($x,$y,$j.desk);$j.motionAttempt.inputCount=$sent
   Assert-OwnedSafety ($sent -eq 1) 'actual mouse-move SendInput count'
   $actual=[ReviewQaPointer28+POINT]::new();$clock=[Diagnostics.Stopwatch]::StartNew()
   do{$ok=[ReviewQaPointer28]::GetCursorPos([ref]$actual) -and $actual.X -eq $x -and $actual.Y -eq $y;if(-not $ok){Start-Sleep -Milliseconds 5}}while(-not $ok -and $clock.ElapsedMilliseconds -lt 100)
   $j.motionAttempt.cursor=[ordered]@{x=$actual.X;y=$actual.Y;exact=$ok};$j.motionAttempt.afterLeft=[ReviewQaPointer28]::LeftDown()
   Assert-OwnedSafety ($ok -and $j.motionAttempt.afterLeft) 'actual physical pointer placement and still held'
   $after=[ReviewQaPointer28]::At($x,$y);$j.motionAttempt.after=$after;Assert-OwnedSafety ($after.pid -eq $script:p.Id -and $after.root -eq [long]$h -and $after.foreground -eq [long]$h) 'actual same owned drag motion post'
   $j.motionAttempt.afterState=ReviewQa-PhysicalState $x $y;ReviewQa-RequirePhysicalState $j.motionAttempt.afterState $x $y ([long]$h) $script:p.Id $true $false $false $false
   $j.path+=@([ordered]@{x=$x;y=$y;pid=[int]$after.pid;hwnd=[long]$after.root;tick=$tick;inputCount=$sent;left=$true;beforeState=$j.motionAttempt.beforeState;targetBefore=$before;afterState=$j.motionAttempt.afterState});Start-Sleep -Milliseconds 65
   if($null -eq $j.start -and ([math]::Abs($x-$sx) -ge $j.desk.dragX -or [math]::Abs($y-$sy) -ge $j.desk.dragY)){
    $j.phase='drag-start-ack';$j.start=Read-CaseJson 'review-drag-start' 2
    Assert-QA ($j.start.pid -eq $script:p.Id -and $j.start.stage -ceq 'drop-review' -and $j.start.pointerId -eq $j.press.pointerId -and $j.start.pressTick -eq $j.press.tick -and $j.start.tick -ge $j.press.tick -and $j.start.requestedCopy -eq $true -and $j.start.actual -eq $true -and [ReviewQaPointer28]::LeftDown()) 'actual native DragStarting confirmed before release'
    $j.phase='move'
   }
  }
  $j.phase='release';Assert-OwnedSafety ($null -ne $j.start -and $j.path.Count -eq 12 -and $j.path[11].x -eq $tx -and $j.path[11].y -eq $ty) 'actual native drag acknowledged at exact target'
  $j.release=[ordered]@{tick=$null;inputCount=$null;leftUp=$false;state=$null;keysAfter=$null}
  $j.release.state=ReviewQa-PhysicalState $tx $ty;ReviewQa-RequirePhysicalState $j.release.state $tx $ty ([long]$h) $script:p.Id $true $false $false $false
  $rt=[Diagnostics.Stopwatch]::GetTimestamp();$j.release.tick=$rt;$up=[ReviewQaPointer28]::Up();$j.release.inputCount=$up
  Assert-OwnedSafety ($up -eq 1) 'actual left-up SendInput count'
  $clock=[Diagnostics.Stopwatch]::StartNew();do{$released=-not [ReviewQaPointer28]::LeftDown();if(-not $released){Start-Sleep -Milliseconds 5}}while(-not $released -and $clock.ElapsedMilliseconds -lt 100)
  $j.release.leftUp=$released;$j.release.keysAfter=ReviewQa-PhysicalKeys;if($released){$pressed=$false};Assert-OwnedSafety ($released -and -not $j.release.keysAfter.left -and -not $j.release.keysAfter.right -and -not $j.release.keysAfter.ctrl -and -not $j.release.keysAfter.shift -and -not $j.release.keysAfter.alt) 'actual physical left button and all modifiers released'
  $j.phase='delivered';$j.completed=$true
 }catch{$primary=$_;$j.failurePhase=$j.phase;if($j.phase -ceq 'hit' -and $null -ne $hitJournal -and -not $hitJournal.completed){$j['failureHitChain']=$hitJournal};throw}
 finally{
  try{
   if($pressed){$n=[ReviewQaPointer28]::Up();$j.cleanup=[ordered]@{inputCount=$n;leftUp=(-not [ReviewQaPointer28]::LeftDown())}}
  }finally{
   if($null -ne $dpi){[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
   # Do not hide the original adverse phase with a diagnostic write failure.
   try{Write-NewUtf8 (Join-Path $EvidenceRoot 'review-drag-input.json') ($j|ConvertTo-Json -Depth 12 -Compress)}
   catch{if($null -eq $primary){throw}}
  }
 }
 return [ordered]@{source=$p;target=$q;ownedHwnd=[long]$h;path=$j.path;actualPhysicalDrag=$true}
}
function ReviewQa-ResultShot([string]$Label,$State,[string]$HttpTag=''){
 $peer=$null;$http=$null
 # A completed stage cannot leave either reviewed dialog still visible.
 $visibleModals=@(foreach($aid in @('TypedQaActualReviewDialog','ReviewQaUndoDialog','ReviewQaEditDialog')){
  $cond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,$aid)
  foreach($el in $script:w.FindAll($Depth,$cond)){Require-Owned $el;if(-not $el.Current.IsOffscreen){Owned-HeldPeerProof $el}}
 })
 Assert-QA ($visibleModals.Count -eq 0) 'actual reviewed modal closed before result evidence'
 if($HttpTag){
  $row=Find-Id ('TypedQa-'+$HttpTag);$record=@($State.rowsHttp|Where-Object {$_.Name -ceq $(if($HttpTag -ceq 'good'){'QA Good'}else{'QA Bad'})})
  Assert-QA ($record.Count -eq 1) 'actual unique typed HTTP row'
  $meta=@(foreach($e in $row.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and $e.Current.Name -ceq $record[0].Meta -and -not $e.Current.IsOffscreen){$e}})
  Assert-QA ($meta.Count -eq 1 -and (Canonical-ReviewText $meta[0].Current.HelpText) -ceq (Canonical-ReviewText $record[0].accessible)) 'actual exact accessible safe HTTP label/detail'
  $peer=Owned-HeldPeerProof $meta[0];$http=[ordered]@{row=(Owned-HeldPeerProof $row);meta=$peer;help=$meta[0].Current.HelpText}
 }else{
  $el=Find-OwnedUniqueId Nav1;$peer=Owned-HeldPeerProof $el
 }
 Require-VisibleShotPeer $peer $script:heldInitialViewport.frame;Save-Shot $Label @($peer)
 return [ordered]@{label=$Label;peer=$peer;http=$http;visibleModals=$visibleModals}
}
function ReviewQa-Case {
 $isReview=$Mode -ceq 'reviewed-profile-import-undo'
 $armed=Read-CaseJson 'review-import-armed' 10
 $stages=if($isReview){@('http-all','http-429','http-503','too-large','deadline','caller-cancel','decline','approve','undo-protected','undo-stale','undo-decline','undo-restore','ack-hold')}else{@('url-unchanged','url-decline','url-confirm','paste-unchanged','file-add','file-change','drop-review','url-stale','move-bad','collision-add')}
 Assert-QA (($armed.stages -join '|') -ceq ($stages -join '|')) 'actual exact staged reviewed import roster'
 $rows=@();$i=0
 foreach($stage in $stages){
  $sig=$(if($isReview){'review'}else{'direct'})+'-'+(++$i)+'-'+$stage
  Navigate-Owned Nav1
  $preDraft=$null
  if($stage -ceq 'undo-protected'){$draft=ReviewQa-Choice ReviewQaExtra}elseif($stage -ceq 'undo-stale'){$draft=ReviewQa-Choice ReviewQaFixedMain}else{$draft=$null}
  if($stage -ceq 'drop-review'){
   # File add selected the new file. Restore the actual Good/fixed choice
   # before the review so route/entry/exit impact is not an assumed draft.
   Navigate-Owned Nav0;$preDraft=@(Feature-SelectCombo TypedQaExitSubscription 'QA Good';Dashboard-Select ReviewQaFixedMain);Navigate-Owned Nav1
  }
  if($stage -ceq 'paste-unchanged'){
   # The closed clipboard provider is exactly GoodUrl. Select that one
   # current owned library record before the app's armed state is recorded.
   Assert-QA ($Mode -ceq 'reviewed-direct-ingress') 'Exact direct reviewed paste mode'
   $item=Find-OwnedUniqueId TypedQa-good
   $null=Ensure-HeldVisible $item 'TypedQa-good' $true
   Select-Profile 'good'
  }
  if($stage -ceq 'collision-add'){
   Navigate-Owned Nav0;$preDraft=@(Feature-SelectCombo TypedQaExitSubscription 'QA File');Navigate-Owned Nav1
  }
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $base=Read-CaseJson ($sig+'-armed') 10
  $action=$null;$decision=$null;$held=$null;$escape=$null
  switch -CaseSensitive($stage){
   'http-all' {Refresh-All;$action=@{refreshAll=$true}}
   {$_ -cin @('http-429','http-503','too-large','deadline','caller-cancel','decline','approve')} {
    Refresh-Selected 'good';$action=@{selected='good'}
    if($stage -ceq 'caller-cancel'){$held=Read-CaseJson 'review-http-held-caller-cancel' 8;$escape=ReviewQa-OwnedEscape}
    if($stage -cin @('decline','approve')){$decision=ReviewQa-Decision $stage ($stage -ceq 'approve')}
   }
   {$_ -cin @('undo-protected','undo-stale','undo-decline','undo-restore')} {$action=@{undo=$true};$decision=ReviewQa-Undo $stage ($stage -cne 'undo-decline') $(if($stage -ceq 'undo-stale'){$sig}else{''})}
   {$_ -cin @('ack-hold','url-unchanged','url-decline','url-confirm','url-stale')} {
    $action=ReviewQa-Form '' 'https://refresh-qa.invalid/good' 'url'
    if($stage -cne 'url-unchanged'){$decision=ReviewQa-Decision $stage ($stage -cne 'url-decline') $(if($stage -ceq 'url-stale'){$sig}else{''})}
   }
   'paste-unchanged' {
    Assert-QA ($null -ne $base.pasteSelection -and @($base.pasteSelection.selectedRows).Count -eq 1) 'Actual one armed reviewed paste row'
    $expected=@($base.durable.records|Where-Object {$_.Name -ceq 'QA Good'})
    Assert-QA ($expected.Count -eq 1 -and $base.pasteSelection.selectedRows[0] -ceq $expected[0].Id) 'Exact armed current Good stable profile identity'
    $action=Feature-OwnedPaste TypedQaList 'TypedQa-good'
   }
   'file-add' {$action=ReviewQa-Form 'QA File' '' 'file'}
   'file-change' {$action=ReviewQa-Form 'QA File' '' 'file';$decision=ReviewQa-Decision $stage $true}
   'drop-review' {
    # Open actual import surface if required to expose QA drag source.
    $open=$false;try{$drag=Find-Id ReviewQaDragSource $script:w 1;$open=-not $drag.Current.IsOffscreen}catch{if($script:unsafeCase){throw}}
    if(-not $open){$null=Feature-Button TypedQaAdd 'Import subscription'}
    $action=ReviewQa-Drag;$decision=ReviewQa-Decision $stage $false
   }
   'move-bad' {$action=ReviewQa-Edit;$decision=ReviewQa-Decision $stage $true}
   'collision-add' {
    $action=ReviewQa-Form 'QA Reimported' 'https://refresh-qa.invalid/bad' 'url'
    $held=Read-CaseJson 'review-http-held-collision-add' 8
    Navigate-Owned Nav0;$draft=Feature-SelectCombo TypedQaExitSubscription 'QA Good';Assert-QA (-not $draft.alreadySelected) 'actual different draft while request held'
    Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8
    Navigate-Owned Nav1
   }
   default{throw 'unexpected exact review stage'}
  }
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.done')) ($sig+'-done')
  $state=Read-CaseJson $sig 18
  Assert-QA ($state.stage -ceq $stage -and $state.ordinal -eq $i -and $state.counts.started -eq 1 -and $state.counts.run -eq 1 -and $state.counts.ended -eq 1 -and -not $state.view.busy -and $state.view.forbidden -eq 0 -and $state.view.traceFailures -eq 0) 'actual completed reviewed import stage'
  $shot=ReviewQa-ResultShot ($sig+'-result') $state $(if($stage -cin @('http-all','http-429','http-503')){'good'}else{''})
  $extra=$null;if($stage -ceq 'http-all'){$extra=ReviewQa-ResultShot ($sig+'-bad') $state 'bad'}
  $hold=$null
  if($stage -ceq 'ack-hold'){
   $hold=@()
   foreach($id in @('CameraQaUrl','ReviewQaUrlImport','TypedQaList')){
    $el=Find-OwnedUniqueId $id;$el=Ensure-HeldVisible $el $id $true
    $heldPeer=Visible-PeerAtProbe $el 'Nav1' $true
    Save-Shot ('review-hold-'+$id) @($heldPeer)
    $hold+=@($heldPeer)
   }
  }
  $rows+=@([ordered]@{stage=$stage;sig=$sig;ordinal=$i;action=$action;decision=$decision;held=$held;escape=$escape;draft=$draft;preDraft=$preDraft;shot=$shot;extra=$extra;hold=$hold})
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
 }
 $complete=Read-CaseJson 'review-import-complete' 10
 Assert-QA ($complete.stages -eq $stages.Count -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0) 'actual reviewed import complete'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'review-import-checks.json') ([ordered]@{mode=$Mode;rows=$rows}|ConvertTo-Json -Depth 24)
}

function ReviewQa-ReopenReadRow([string]$Id,[string]$Name,[string]$Label,$Meta=$null){
 $el=Find-OwnedUniqueId $Id;$el=Ensure-HeldVisible $el $Id $true
 $p=Visible-PeerAtProbe $el 'Nav1' $false
 Assert-QA ($p.enabled -and $p.type -ceq 'ControlType.ListItem') 'actual visible readable reopened row'
 $desc=@($el.FindAll($Depth,$allCondition))
 Assert-QA ($desc.Count -le 128) 'bounded actual reopened row descendants'
 $names=@(foreach($e in $desc){Require-Owned $e;if($e.Current.Name -ceq $Name -and $e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $e.Current.IsOffscreen){Owned-HeldPeerProof $e}})
 Assert-QA ($names.Count -eq 1) 'actual unique visible reopened row name'
 Require-VisibleShotPeer $names[0] $script:heldInitialViewport.frame
 $metaProof=$null
 if($null -ne $Meta){
  $mm=@(foreach($e in $desc){Require-Owned $e;if($e.Current.Name -ceq $Meta -and $e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $e.Current.IsOffscreen){[ordered]@{peer=(Owned-HeldPeerProof $e);help=$e.Current.HelpText}}})
  Assert-QA ($mm.Count -eq 1 -and $mm[0].help -ceq '') 'actual reopened row metadata has no HTTP mistake or stale help'
  Require-VisibleShotPeer $mm[0].peer $script:heldInitialViewport.frame;$metaProof=$mm[0]
 }
 Save-Shot $Label @($p)
 return [ordered]@{row=$p;name=$names[0];meta=$metaProof;label=$Label}
}
function ReviewQa-ReopenCase($Ready){
 Assert-QA ($Mode -ceq 'reviewed-profile-reopen' -and $Locale -ceq 'zh' -and $Layout -ceq 'compact') 'exact fresh reviewed predecessor mode'
 foreach($n in @('subscriptions.bin','app-routes.bin','preferences.bin')){Assert-QA ($Ready.durable.hashes.$n -ceq $reopenHashes.$n) 'actual fresh reviewed predecessor ciphertext'}
 $armed=Read-CaseJson 'review-reopen-armed' 8
 $good=Durable-Row $Ready 'QA Good';$prefs=$Ready.durable.preferences
 Assert-QA ((@($good.nodes.Name) -join '|') -ceq 'fixed-main|fixed-chain|extra-node') 'actual exact successful reviewed durable nodes'
 Assert-QA ($Ready.view.usable -eq $true -and $Ready.view.requiresReopen -eq $false -and $null -eq $armed.undoId -and
  $prefs.subscriptionId -ceq $good.Id -and $prefs.nodeId -ceq $good.nodes[0].Id -and $prefs.chainSubscriptionId -ceq $good.Id -and $prefs.chainNodeId -ceq $good.nodes[1].Id -and
  $Ready.view.selected -ceq $good.Id -and $Ready.view.fixedNode -ceq $good.nodes[0].Id -and $Ready.view.chainSubscription -ceq $good.Id -and $Ready.view.chainNode -ceq $good.nodes[1].Id -and $armed.chainOn) 'actual fresh hold retired; fixed/chain restored; undo not persisted'
 Navigate-Owned Nav1
 $profiles=@()
 foreach($tag in @('bad','local','good')){
  $name='QA '+$tag.Substring(0,1).ToUpperInvariant()+$tag.Substring(1)
  $r=@($armed.rowsHttp|Where-Object {$_.Name -ceq $name})
  Assert-QA ($r.Count -eq 1 -and $null -eq $r[0].help -and $r[0].accessible -ceq '' -and ($r[0].Meta -split ' · ').Count -eq 2) 'actual ephemeral refresh/HTTP reports absent on reopen'
  $profiles+=@(ReviewQa-ReopenReadRow ('TypedQa-'+$tag) $name $(if($tag -ceq 'good'){'review-reopen-profile'}else{'review-reopen-profile-'+$tag}) $r[0].Meta)
 }
 Select-Profile 'good'
 $nodes=@()
 foreach($pair in @(@('fixed-main','main'),@('fixed-chain','chain'),@('extra-node','extra'))){
  $nodes+=@(ReviewQa-ReopenReadRow ('TypedQa-node-'+$pair[0]) $pair[0] ('review-reopen-node-'+$pair[1]))
 }
 # An earlier acknowledged undo exists only in the previous process memory.
 # Invoke the real existing menu only to verify the no-entry response;
 # this branch must return before acquiring any write/network action.
 $null=Ensure-HeldVisible (Find-OwnedUniqueId TypedQa-good) 'TypedQa-good' $true
 $undo=ReviewQa-Menu 'good' ReviewQaUndo '撤销刷新'
 $expected='本次运行没有可撤销的订阅更新'
 $toast=UpdateQa-Toast 'review-reopen-undo' $expected
 Write-NewUtf8 (Join-Path $CaseRoot 'review-reopen-undo.request') 'review-reopen-undo'
 $undoReceipt=Read-CaseJson 'review-reopen-undo' 8
 Assert-QA ($null -eq $undoReceipt.undoId -and $undoReceipt.view.message -ceq $expected) 'actual reopened undo not persisted'
 Write-NewUtf8 (Join-Path $CaseRoot 'review-reopen-undo.ack') 'review-reopen-undo-captured'
 $clear=UpdateQa-Clear $expected
 Navigate-Owned Nav0
 $combo=Find-OwnedUniqueId TypedQaExitSubscription;$combo=Ensure-HeldVisible $combo 'TypedQaExitSubscription' $true
 $exit=Route-Selected $combo;$exitPeer=Visible-PeerAtProbe $combo 'Nav0' $false
 Assert-QA ($exit.peer.name -ceq 'QA Good') 'actual reopened visible exit profile'
 Save-Shot 'review-reopen-exit' @($exitPeer)
 # Exact real current QuickNodes selection, no Select() call.
 $fixed=Find-OwnedUniqueId ReviewQaFixedMain;$fixed=Ensure-HeldVisible $fixed 'ReviewQaFixedMain' $true
 $sel=$null;Require-Owned $fixed
 Assert-QA ($fixed.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'actual fixed node selection provider'
 $pat=[System.Windows.Automation.SelectionItemPattern]$sel;$owner=$pat.Current.SelectionContainer;Require-Owned $owner
 $list=Find-OwnedUniqueId TypedQaQuickNodes;Require-Owned $list
 Assert-QA ($pat.Current.IsSelected -and ($owner.GetRuntimeId() -join ':') -ceq ($list.GetRuntimeId() -join ':')) 'actual current reopened fixed node'
 $fixedSelected=$pat.Current.IsSelected;$fixedSelectionContainer=($owner.GetRuntimeId() -join ':');$fixedOwner=Owned-HeldPeerProof $owner;$fixedPeer=Visible-PeerAtProbe $fixed 'Nav0' $false
 Save-Shot 'review-reopen-fixed' @($fixedPeer)
 $chainButton=Feature-Button FeatureChainFlyout '链式代理'
 $toggle=Find-OwnedUniqueId TypedQaChain;$entry=Find-OwnedUniqueId TypedQaChainSubscription;$node=Find-OwnedUniqueId TypedQaChainNode
 $tp=$null;Require-Owned $toggle
 Assert-QA ($toggle.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern,[ref]$tp) -and ([System.Windows.Automation.TogglePattern]$tp).Current.ToggleState -eq [System.Windows.Automation.ToggleState]::On) 'actual reopened entry chain enabled'
 $chainEnabled=([System.Windows.Automation.TogglePattern]$tp).Current.ToggleState -eq [System.Windows.Automation.ToggleState]::On
 $entrySelection=Route-Selected $entry;$nodeSelection=Route-Selected $node
 $chainPeers=@((Owned-HeldPeerProof $toggle),(Owned-HeldPeerProof $entry),(Owned-HeldPeerProof $node))
 Assert-QA ($entrySelection.peer.name -ceq 'QA Good' -and $nodeSelection.peer.name -ceq 'fixed-chain') 'actual reopened current entry choice'
 Save-Shot 'review-reopen-chain' $chainPeers
 Feature-CloseFlyout
 Navigate-Owned Nav2
 Write-NewUtf8 (Join-Path $CaseRoot 'review-reopen-route.request') 'review-reopen-route'
 $route=Read-CaseJson 'review-reopen-route' 8
 $labelExpected='固定节点：fixed-main / QA Good'
 Assert-QA ($route.label.rowProcess -ceq 'fixture.exe' -and $route.label.actualRow -eq $true -and $route.label.locale -ceq 'zh' -and $route.label.text -ceq $labelExpected -and $route.label.tooltip -ceq $labelExpected) 'actual reopened route label and bound tooltip'
 $label=Find-OwnedUniqueId RouteQaTargetLabel;$label=Ensure-HeldVisible $label 'RouteQaTargetLabel' $true
 $labelPeer=Visible-PeerAtProbe $label 'Nav2' $false
 Assert-QA ($labelPeer.name -ceq $labelExpected -and $labelPeer.type -ceq 'ControlType.Text') 'actual reopened visible exact fixed-route label'
 Save-Shot 'review-reopen-route' @($labelPeer)
 Write-NewUtf8 (Join-Path $CaseRoot 'review-reopen-route.ack') 'review-reopen-route-captured'
 $complete=Read-CaseJson 'review-reopen-complete' 8
 Assert-QA ($complete.mode -ceq $Mode -and $complete.requests -eq 0 -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0 -and $complete.undoAbsent) 'actual reopened complete and no requests'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'review-reopen-checks.json') ([ordered]@{mode=$Mode;predecessorHashes=$reopenHashes;profiles=$profiles;nodes=$nodes;undo=$undo;toast=$toast;clear=$clear;
  exitPeer=$exitPeer;exitSelection=$exit;fixedPeer=$fixedPeer;fixedOwner=$fixedOwner;fixedSelectionContainer=$fixedSelectionContainer;fixedSelected=$fixedSelected;chainButton=$chainButton;chainPeers=$chainPeers;
  chainEnabled=$chainEnabled;entrySelection=$entrySelection;nodeSelection=$nodeSelection;routePeer=$labelPeer;complete=$complete}|ConvertTo-Json -Depth 22)
}
