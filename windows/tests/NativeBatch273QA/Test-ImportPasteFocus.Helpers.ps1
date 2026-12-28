function Feature-PasteSelection($List,[string]$ExpectedTag,[bool]$AllowVirtual){
 Require-Owned $List
 Assert-QA ($List.Current.AutomationId -ceq 'TypedQaList' -and $List.Current.ControlType -eq [System.Windows.Automation.ControlType]::List -and $List.Current.IsEnabled -and -not $List.Current.IsOffscreen) 'Actual owned library list'
 $lp=$null;Assert-QA ($List.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$lp)) 'Actual library selection provider'
 $selection=@(([System.Windows.Automation.SelectionPattern]$lp).Current.GetSelection())
 Assert-QA ($selection.Count -eq 1) 'Exact one actual current selected library row'
 $row=$selection[0];Require-Owned $row
 # A virtualized selected item may need materialization to expose its
 # current real ListItem/AutomationId. It must originate from this exact
 # owned list selection, never an arbitrary first peer or a Name lookup.
 if($AllowVirtual){
  $vp=$null
  if($row.TryGetCurrentPattern([System.Windows.Automation.VirtualizedItemPattern]::Pattern,[ref]$vp)){
   ([System.Windows.Automation.VirtualizedItemPattern]$vp).Realize()
   $selection=@(([System.Windows.Automation.SelectionPattern]$lp).Current.GetSelection())
   Assert-QA ($selection.Count -eq 1) 'Exact current selection after realization'
   $row=$selection[0];Require-Owned $row
  }
 }
 Assert-QA ($row.Current.ControlType -eq [System.Windows.Automation.ControlType]::ListItem -and $row.Current.IsEnabled -and $row.Current.AutomationId -ceq $ExpectedTag) 'Actual exact fixture selected library item'
 $sp=$null;Assert-QA ($row.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sp)) 'Actual selected item provider'
 $sp=[System.Windows.Automation.SelectionItemPattern]$sp;$container=$sp.Current.SelectionContainer;Require-Owned $container
 $listRid=($List.GetRuntimeId()-join ':');$rowRid=($row.GetRuntimeId()-join ':')
 Assert-QA ($listRid -and $rowRid -and $listRid -cne $rowRid -and $sp.Current.IsSelected -and ($container.GetRuntimeId()-join ':') -ceq $listRid) 'Actual selected item belongs to exact list'
 return [ordered]@{row=$row;listRid=$listRid;rowRid=$rowRid;containerRid=($container.GetRuntimeId()-join ':')}
}
function Feature-PasteSafePeer($Peer,[string]$ExactId,[string]$ExactType){
 Assert-QA ($Peer.id -ceq $ExactId -and $Peer.type -ceq $ExactType -and $Peer.pid -eq $script:p.Id -and $Peer.runtimeId -cmatch '^-?[0-9]+(?::-?[0-9]+){1,31}$' -and $Peer.enabled -and -not $Peer.offscreen -and (Actual-HeldRect $Peer)) 'Actual bounded visible selected paste peer'
 return [ordered]@{id=$ExactId;type=$ExactType;pid=$Peer.pid;runtimeId=$Peer.runtimeId;enabled=[bool]$Peer.enabled;offscreen=[bool]$Peer.offscreen;left=$Peer.left;top=$Peer.top;width=$Peer.width;height=$Peer.height}
}
function Feature-PasteFocusChain($Row,[string]$RowRuntime){
 $focused=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focused
 Assert-QA ($focused.Current.HasKeyboardFocus -and -not $focused.Current.IsOffscreen -and $focused.Current.IsEnabled) 'Actual owned keyboard focus before Ctrl+V'
 $chain=@();$seen=@();$cur=$focused;$matched=$false
 for($i=0;$i -lt 20 -and $null -ne $cur;$i++){
  Require-Owned $cur
  $type=$cur.Current.ControlType.ProgrammaticName;$rid=($cur.GetRuntimeId()-join ':')
  Assert-QA ($type -cin @('ControlType.ListItem','ControlType.Text','ControlType.Custom','ControlType.Pane','ControlType.Group','ControlType.Image','ControlType.Button') -and $rid -cmatch '^-?[0-9]+(?::-?[0-9]+){1,31}$' -and $rid -cnotin $seen -and $cur.Current.IsEnabled -and -not $cur.Current.IsOffscreen) 'Actual noneditable owned focus ancestry'
  $seen+=@($rid);$chain+=@([ordered]@{type=$type;pid=$cur.Current.ProcessId;runtimeId=$rid})
  if($rid -ceq $RowRuntime){Assert-QA ($type -ceq 'ControlType.ListItem') 'Actual focus row semantic type';$matched=$true;break}
  $cur=[System.Windows.Automation.TreeWalker]::RawViewWalker.GetParent($cur)
 }
 Assert-QA ($matched -and ($Row.GetRuntimeId()-join ':') -ceq $RowRuntime) 'Keyboard focus is exact selected row or verified noneditable descendant'
 return ,$chain
}
function Feature-PasteRowWithinList($Row,$List){
 return ((Actual-HeldRect $Row) -and (Actual-HeldRect $List) -and $Row.left -ge $List.left -and $Row.top -ge $List.top -and $Row.left+$Row.width -le $List.left+$List.width -and $Row.top+$Row.height -le $List.top+$List.height)
}
function Feature-OwnedPaste([string]$Id,[string]$ExpectedTag=''){
 if($Id -cne 'TypedQaList'){
  Assert-QA ($Id -ceq 'FeatureImportText' -and $ExpectedTag -ceq '') 'Exact original editable paste target'
  ImportGate-Step 's7-focus-find-begin'
  $e=Find-OwnedUniqueId $Id;Require-Owned $e
  ImportGate-Step 's7-focus-find-end'
  $null=Ensure-HeldVisible $e $Id $true;$e=Find-OwnedUniqueId $Id
  ImportGate-Step 's7-focus-held-end'
  ImportGate-Step 's7-focus-set-begin'
  $e.SetFocus()
  ImportGate-Step 's7-focus-set-end'
  Assert-QA ($e.Current.HasKeyboardFocus -and -not $e.Current.IsOffscreen -and $e.Current.IsEnabled) 'Actual owned paste focus'
  ImportGate-Step 's7-focus-asserted'
  $peer=Peer-Proof $e
  $h=Own-Window
  [BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'Own HWND for actual Ctrl+V'
  ImportGate-Step 's7-focus-foreground'
  ImportGate-Step 's7-key-begin'
  $start=[Diagnostics.Stopwatch]::GetTimestamp()
  [System.Windows.Forms.SendKeys]::SendWait('^v')
  $end=[Diagnostics.Stopwatch]::GetTimestamp()
  ImportGate-Step 's7-key-end'
  return [ordered]@{peer=$peer;ownedHwnd=[long]$h;startTick=$start;endTick=$end}
 }
 Assert-QA ($ExpectedTag -cin @('TypedQa-anon-a','TypedQa-anon-b','TypedQa-named')) 'Exact expected current import fixture row'
 $list=Find-OwnedUniqueId $Id;Require-Owned $list
 $null=Ensure-HeldVisible $list $Id $true
 $list=Find-OwnedUniqueId $Id
 $sel=Feature-PasteSelection $list $ExpectedTag $true
 # Actual selected row may be offscreen in the list's own ScrollViewer.
 # ScrollItem only for that exact selected row (no data selection change).
 $row=$sel.row;$rp=Owned-HeldPeerProof $row;$lp=Owned-HeldPeerProof $list
 if($rp.offscreen -or -not(Feature-PasteRowWithinList $rp $lp)){
  $sp=$null;Assert-QA ($row.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$sp)) 'Actual exact selected item scroll provider'
  ([System.Windows.Automation.ScrollItemPattern]$sp).ScrollIntoView()
 }
 $row=Find-Id $ExpectedTag $list
 $null=Ensure-HeldVisible $row $ExpectedTag $true
 $row=Find-Id $ExpectedTag $list
 $held=Visible-PeerAtProbe $row '1' $false
 $fresh=Feature-PasteSelection $list $ExpectedTag $false
 Assert-QA ($fresh.listRid -ceq $sel.listRid -and $fresh.rowRid -ceq $held.runtimeId) 'Current selected realized row matches actual physical proof'
 $listPeer=Owned-HeldPeerProof $list;$rowPeer=Feature-PasteSafePeer $held $ExpectedTag 'ControlType.ListItem'
 $frame=$held.viewportProof.probeFrame;$pane=$held.viewportProof.probeRow.pane
 Assert-QA ((Held-Coverage $listPeer $frame $pane $true).direction -ceq 'Fit' -and (Feature-PasteRowWithinList $rowPeer $listPeer)) 'Actual whole list and selected row physically visible'
 $focusable=$row.Current.IsKeyboardFocusable
 Assert-QA ($focusable -is [bool] -and $focusable) 'Actual selected ListItem keyboard focusable'
 $h=Own-Window
 [BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'Own HWND for actual selected item focus'
 $row.SetFocus()
 $chain=Feature-PasteFocusChain $row $fresh.rowRid
 # Focus must not select another row or transfer to an editable control.
 $again=Feature-PasteSelection $list $ExpectedTag $false
 Assert-QA ($again.listRid -ceq $fresh.listRid -and $again.rowRid -ceq $fresh.rowRid -and $again.containerRid -ceq $fresh.containerRid) 'Actual selected item ownership stable across focus'
 $focusView=Read-HeldView $again.row $ExpectedTag $true $script:activeHeldClock 'focusRaw'
 Require-FreshHeldRow $held.viewportProof.probeRow $focusView.row $held.viewportProof.probeRow
 $currentRow=$focusView.row.peer;$currentList=Owned-HeldPeerProof $list
 Assert-QA ((Same-HeldIdentity $held $currentRow) -and $currentRow.left -eq $rowPeer.left -and $currentRow.top -eq $rowPeer.top -and $currentRow.width -eq $rowPeer.width -and $currentRow.height -eq $rowPeer.height -and (Same-HeldIdentity $listPeer $currentList) -and $currentList.left -eq $listPeer.left -and $currentList.top -eq $listPeer.top -and $currentList.width -eq $listPeer.width -and $currentList.height -eq $listPeer.height -and -not $currentRow.offscreen -and -not $currentList.offscreen -and (Feature-PasteRowWithinList $currentRow $currentList)) 'Actual selection and physical viewport unchanged by focus'
 $safeList=Feature-PasteSafePeer $currentList 'TypedQaList' 'ControlType.List'
 $safePane=Feature-PasteSafePeer $focusView.row.pane 'TypedQaScroll' 'ControlType.Pane'
 $proof=[ordered]@{list=$safeList;selected=$rowPeer;selectionContainerRuntime=$again.containerRid;selectedBeforeFocusRuntime=$fresh.rowRid;selectedAfterFocusRuntime=$again.rowRid;focusedChain=$chain;keyboardFocusable=$true;actualKeyboardFocus=$true;nonEditable=$true;frame=$frame;pane=$safePane;ownedHwnd=[long]$h}
 $peer=Peer-Proof $list
 # Foreground and current focus are checked immediately before the real key.
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'Own HWND remains foreground for actual Ctrl+V'
 $checkChain=Feature-PasteFocusChain $row $again.rowRid
 Assert-QA (($checkChain|ConvertTo-Json -Compress) -ceq ($chain|ConvertTo-Json -Compress)) 'Exact current noneditable focus remains before actual key'
 $proof['focusedChainBeforeSend']=$checkChain
 $start=[Diagnostics.Stopwatch]::GetTimestamp()
 [System.Windows.Forms.SendKeys]::SendWait('^v')
 $end=[Diagnostics.Stopwatch]::GetTimestamp()
 return [ordered]@{peer=$peer;ownedHwnd=[long]$h;startTick=$start;endTick=$end;focusProof=$proof}
}

function Feature-EnsureImportOpen($Armed){
 Assert-QA ($Armed.view.importOpen -is [bool]) 'Exact actual armed import-open boolean'
 Navigate-Owned Nav1
 $open=$Armed.view.importOpen;$button=$null
 # The product intentionally collapses TypedQaAdd while its own form is open.
 # Never demand it then, and never toggle/close the existing user's form.
 if(-not $open){
  $b=Feature-Button TypedQaAdd (Local 'Import subscription' '导入订阅')
  $button=Feature-PasteSafePeer $b 'TypedQaAdd' 'ControlType.Button'
 }
 $e=Find-OwnedUniqueId FeatureImportName;Require-Owned $e
 Assert-QA ($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Edit -and $e.Current.IsEnabled) 'Exact owned actual import-name Edit'
 $null=Ensure-HeldVisible $e FeatureImportName $true
 $e=Find-OwnedUniqueId FeatureImportName
 $proof=Visible-PeerAtProbe $e '1' $false
 Assert-QA ($proof.type -ceq 'ControlType.Edit' -and $proof.enabled -and -not $proof.offscreen) 'Actual open form name editor visible'
 return [ordered]@{alreadyOpen=$open;button=$button;name=$proof}
}
