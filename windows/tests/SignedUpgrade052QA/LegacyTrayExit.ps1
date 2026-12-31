# Disposable hosted actual old native menu. V4 UIA dropdown census was nonrepresentative.
# Use documented GUITHREADINFO popup state + GetMenuBarInfo OBJID_CLIENT + exact item ID/label/geometry.
function Exit-LiveOldViaTray($live){
 Must ($env:GITHUB_ACTIONS-ceq'true'-and$env:WEAVE_ISOLATED_SIGNED_UPGRADE-ceq'1') 'disposable legacy menu only'
 $p=$live.process;$p.Refresh();$b=Get-Content -LiteralPath (Join-Path $live.root 'before.json') -Raw|ConvertFrom-Json -DateKind String
 Must (!$p.HasExited-and$p.Id-eq$live.pid-and$p.StartTime.ToUniversalTime().ToString('o')-ceq$live.birthUTC-and$p.MainModule.FileName-ieq$b.exe-and(Hash $b.exe)-ceq$b.sha256-and$p.MainWindowHandle.ToInt64()-eq$b.hwnd-and$live.prefBefore-ceq(Hash $live.close)-and[IO.File]::ReadAllText($live.close)-ceq'tray') 'exact live old GUI default tray and file'
 Add-Type -AssemblyName System.Drawing
 if(-not ('WeaveLegacyTrayNativeV5' -as [type])){Add-Type @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public static class WeaveLegacyTrayNativeV5 {
 [StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left,Top,Right,Bottom; }
 [StructLayout(LayoutKind.Sequential)] public struct Point { public int X,Y; }
 [StructLayout(LayoutKind.Sequential)] public struct GuiThreadInfo { public int Size,Flags; public IntPtr Active,Focus,Capture,MenuOwner,MoveSize,Caret; public Rect CaretRect; }
 [StructLayout(LayoutKind.Sequential)] public struct MenuBarInfo { public int Size; public Rect Bounds; public IntPtr Menu,MenuWindow; public int Flags; }
 delegate bool WindowEnum(IntPtr h,IntPtr p);
 [DllImport("user32.dll")] static extern bool EnumWindows(WindowEnum fn,IntPtr p);
 [DllImport("user32.dll")] static extern bool EnumThreadWindows(uint thread,WindowEnum fn,IntPtr p);
 [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h,out uint p);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern int GetClassName(IntPtr h,StringBuilder n,int len);
 [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
 [DllImport("user32.dll")] public static extern bool GetGUIThreadInfo(uint t,ref GuiThreadInfo i);
 [DllImport("user32.dll",EntryPoint="PostMessageW",ExactSpelling=true)] public static extern bool PostMessage(IntPtr h,uint m,UIntPtr w,IntPtr l);
 [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h,out Rect r);
 [DllImport("user32.dll")] public static extern IntPtr SetThreadDpiAwarenessContext(IntPtr c);
 [DllImport("user32.dll")] public static extern IntPtr WindowFromPoint(Point p);
 [DllImport("user32.dll")] public static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll")] public static extern void mouse_event(uint f,uint x,uint y,uint data,UIntPtr extra);
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] public static extern bool GetMenuBarInfo(IntPtr h,int objectId,int item,ref MenuBarInfo info);
 [DllImport("user32.dll")] public static extern int GetMenuItemCount(IntPtr menu);
 [DllImport("user32.dll")] public static extern uint GetMenuItemID(IntPtr menu,int pos);
 [DllImport("user32.dll")] public static extern uint GetMenuState(IntPtr menu,uint pos,uint flags);
 [DllImport("user32.dll",EntryPoint="GetMenuStringW",ExactSpelling=true,CharSet=CharSet.Unicode)] public static extern int GetMenuString(IntPtr menu,uint pos,StringBuilder text,int cap,uint flags);
 [DllImport("user32.dll")] public static extern bool GetMenuItemRect(IntPtr h,IntPtr menu,uint item,out Rect r);
 public static GuiThreadInfo ReadThread(uint thread) {
  var i=new GuiThreadInfo{Size=Marshal.SizeOf<GuiThreadInfo>()};if(!GetGUIThreadInfo(thread,ref i))i.Size=0;return i;
 }
 public static bool ActiveMenu(uint thread,IntPtr owner) {
  var i=ReadThread(thread);return i.Size!=0&&(i.Flags&(4|16))!=0&&i.MenuOwner==owner;
 }
 public static bool IsOwnedPopup(IntPtr h,uint pid,uint thread) {
  uint p;var t=GetWindowThreadProcessId(h,out p);if(p!=pid||t!=thread||!IsWindowVisible(h))return false;
  var n=new StringBuilder(32);GetClassName(h,n,n.Capacity);return n.ToString()=="#32768";
 }
 public static IntPtr[] Menus(uint pid,uint thread) {
  var result=new HashSet<IntPtr>();
  WindowEnum cb=(h,_)=>{if(IsOwnedPopup(h,pid,thread))result.Add(h);return true;};
  EnumThreadWindows(thread,cb,IntPtr.Zero);EnumWindows(cb,IntPtr.Zero);var a=new IntPtr[result.Count];result.CopyTo(a);return a;
 }
 public static MenuBarInfo PopupInfo(IntPtr h) {
  var m=new MenuBarInfo{Size=Marshal.SizeOf<MenuBarInfo>()};if(!GetMenuBarInfo(h,-4,0,ref m))m.Size=0;return m;
 }
}
'@}
 $h=$p.MainWindowHandle;[uint32]$owner=0;$thread=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($h,[ref]$owner)
 Must ($owner-eq$p.Id-and$thread-gt0-and[WeaveLegacyTrayNativeV5]::IsWindowVisible($h)) 'actual visible exact old main owner'
 # Keep the actual pointer inside the verified old foreground window before posting the real tray callback.
 # No guessed screen coordinate: the popup opens at this known owned position.
 $dpi=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext([IntPtr](-4));$bitmap=$null;$g=$null
 $census=[Collections.Generic.List[object]]::new();$menuH=[IntPtr]::Zero;$menu=[IntPtr]::Zero;$quitPos=-1;$quitLabel='';$found=$false
 try{
  $r=[WeaveLegacyTrayNativeV5+Rect]::new();Must ([WeaveLegacyTrayNativeV5]::GetWindowRect($h,[ref]$r)-and$r.Right-$r.Left-ge200-and$r.Bottom-$r.Top-ge200) 'actual old window geometry'
  $pt=[WeaveLegacyTrayNativeV5+Point]::new();$pt.X=$r.Left+50;$pt.Y=$r.Top+70;[uint32]$pointerOwner=0;$at=[WeaveLegacyTrayNativeV5]::WindowFromPoint($pt);$null=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($at,[ref]$pointerOwner)
  if($pointerOwner-eq$owner){$null=[WeaveLegacyTrayNativeV5]::SetCursorPos($pt.X,$pt.Y)}
  Must ([WeaveLegacyTrayNativeV5]::PostMessage($h,0x805a,[UIntPtr]90,[IntPtr]0x205)) 'actual exact old TrayIcon callback'
  $clock=[Diagnostics.Stopwatch]::StartNew()
  do{
   $info=[WeaveLegacyTrayNativeV5]::ReadThread($thread);$popups=@([WeaveLegacyTrayNativeV5]::Menus($owner,$thread));$active=[WeaveLegacyTrayNativeV5]::ActiveMenu($thread,$h)
   Must ($popups.Count-le1) 'ambiguous native old popup'
   $row=[ordered]@{ms=$clock.ElapsedMilliseconds;flags=$info.Flags;menuOwnerMatch=($info.MenuOwner-eq$h);threadInfoOk=($info.Size-ne0);popupCount=$popups.Count;nativeMenuCount=0;exactQuitCount=0}
   if($active){
    $valid=[Collections.Generic.List[object]]::new()
    foreach($q in @($h)+$popups){
     $mi=[WeaveLegacyTrayNativeV5]::PopupInfo($q);if($mi.Size-eq0-or$mi.Menu-eq[IntPtr]::Zero){continue}
     $nativeH=$mi.MenuWindow;if($nativeH-eq[IntPtr]::Zero-and$popups.Count-eq1){$nativeH=$popups[0]}
     if(![WeaveLegacyTrayNativeV5]::IsOwnedPopup($nativeH,$owner,$thread)){continue}
     $count=[WeaveLegacyTrayNativeV5]::GetMenuItemCount($mi.Menu);if($count-lt1-or$count-gt20){continue};$row.nativeMenuCount=$count
     for($i=0;$i-lt$count;$i++){
      $text=[Text.StringBuilder]::new(256);$n=[WeaveLegacyTrayNativeV5]::GetMenuString($mi.Menu,[uint32]$i,$text,$text.Capacity,0x400)
      if($n-gt0-and$text.ToString()-cin@('Disconnect and quit','断开并退出')-and[WeaveLegacyTrayNativeV5]::GetMenuItemID($mi.Menu,$i)-eq2){
       $state=[WeaveLegacyTrayNativeV5]::GetMenuState($mi.Menu,[uint32]$i,0x400);if($state-ne[uint32]::MaxValue-and($state-band3)-eq0){
        if(!@($valid|Where-Object {$_.menu-eq$mi.Menu-and$_.pos-eq$i}).Count){$valid.Add([ordered]@{menu=$mi.Menu;popup=$nativeH;pos=$i;label=$text.ToString()})}
       }
      }
     }
    }
    $row.exactQuitCount=$valid.Count;Must ($valid.Count-le1) 'ambiguous actual native quit ID/label'
    if($valid.Count-eq1){$f=$valid[0];$menu=$f.menu;$menuH=$f.popup;$quitPos=$f.pos;$quitLabel=$f.label;$found=$true}
   }
   if($census.Count-lt100){$census.Add($row)}
   if($found){break};Start-Sleep -Milliseconds 80
  }while($clock.ElapsedMilliseconds-lt7000-and!$p.HasExited)
  WriteReceipt (Join-Path $live.root 'legacy-native-menu-census.json') ([ordered]@{scope='actual old exact popup state and documented native menu lookup; V4 UIA RED retained';pid=$owner;birthUTC=$live.birthUTC;thread=$thread;found=$found;rows=$census.ToArray()})
  Must ($found-and[WeaveLegacyTrayNativeV5]::ActiveMenu($thread,$h)-and[WeaveLegacyTrayNativeV5]::IsOwnedPopup($menuH,$owner,$thread)) 'actual old popup native owner and exact quit item unavailable'
  $r=[WeaveLegacyTrayNativeV5+Rect]::new();$ir=[WeaveLegacyTrayNativeV5+Rect]::new()
  Must ([WeaveLegacyTrayNativeV5]::GetWindowRect($menuH,[ref]$r)-and[WeaveLegacyTrayNativeV5]::GetMenuItemRect([IntPtr]::Zero,$menu,[uint32]$quitPos,[ref]$ir)-and$r.Right-$r.Left-ge40-and$r.Bottom-$r.Top-ge40-and$r.Right-$r.Left-le1200-and$r.Bottom-$r.Top-le1200-and$ir.Left-ge$r.Left-2-and$ir.Top-ge$r.Top-2-and$ir.Right-le$r.Right+2-and$ir.Bottom-le$r.Bottom+2-and$ir.Right-gt$ir.Left-and$ir.Bottom-gt$ir.Top) 'actual popup and exact native quit item rectangle'
  $shot=Join-Path $live.root 'actual-legacy-tray-menu.png';$bitmap=[Drawing.Bitmap]::new($r.Right-$r.Left,$r.Bottom-$r.Top);$g=[Drawing.Graphics]::FromImage($bitmap);$g.CopyFromScreen($r.Left,$r.Top,0,0,$bitmap.Size);$bitmap.Save($shot,[Drawing.Imaging.ImageFormat]::Png)
  $pt=[WeaveLegacyTrayNativeV5+Point]::new();$pt.X=[int][Math]::Floor(($ir.Left+$ir.Right)/2);$pt.Y=[int][Math]::Floor(($ir.Top+$ir.Bottom)/2)
  $label=[Text.StringBuilder]::new(256);$n=[WeaveLegacyTrayNativeV5]::GetMenuString($menu,[uint32]$quitPos,$label,$label.Capacity,0x400)
  [uint32]$at=0;$clicked=[WeaveLegacyTrayNativeV5]::WindowFromPoint($pt);$null=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($clicked,[ref]$at)
  Must ($clicked-eq$menuH-and$at-eq$owner-and[WeaveLegacyTrayNativeV5]::ActiveMenu($thread,$h)-and[WeaveLegacyTrayNativeV5]::GetMenuItemID($menu,$quitPos)-eq2-and$n-gt0-and$label.ToString()-ceq$quitLabel) 'exact actual native quit item and owned point still live'
  # Parenthesized native arithmetic fixes the actual V5 receipt failure BEFORE waiting for normal exit.
  $actionRow=[ordered]@{pid=$owner;birthUTC=$live.birthUTC;hwnd=$h.ToInt64();popup=$menuH.ToInt64();thread=$thread;menuClass='#32768';item=$quitLabel;itemId=2;action='actual exact owned native menu click';oldDefaultTray=$true;nativeCallback='actual old TrayIcon WM_RBUTTONUP';captureSHA256=(Hash $shot);captureWidth=$bitmap.Width;captureHeight=$bitmap.Height;bounds=@($ir.Left,$ir.Top,($ir.Right-$ir.Left),($ir.Bottom-$ir.Top));noPreferenceMutation=$true}
  WriteReceipt (Join-Path $live.root 'legacy-tray-admission.json') $actionRow
  # Recheck same active owned native menu after receipt before irreversible actual test click.
  $label.Clear()|Out-Null;$n=[WeaveLegacyTrayNativeV5]::GetMenuString($menu,[uint32]$quitPos,$label,$label.Capacity,0x400);$clicked=[WeaveLegacyTrayNativeV5]::WindowFromPoint($pt);$null=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($clicked,[ref]$at)
  Must ($clicked-eq$menuH-and$at-eq$owner-and[WeaveLegacyTrayNativeV5]::ActiveMenu($thread,$h)-and[WeaveLegacyTrayNativeV5]::GetMenuItemID($menu,$quitPos)-eq2-and$n-gt0-and$label.ToString()-ceq$quitLabel) 'same exact native popup after pre-action receipt'
  Must ([WeaveLegacyTrayNativeV5]::SetCursorPos($pt.X,$pt.Y)) 'disposable owned exact menu point';[WeaveLegacyTrayNativeV5]::mouse_event(2,0,0,0,[UIntPtr]::Zero);[WeaveLegacyTrayNativeV5]::mouse_event(4,0,0,0,[UIntPtr]::Zero)
  WriteReceipt (Join-Path $live.root 'legacy-tray-action.json') $actionRow
 }finally{if($g){$g.Dispose()};if($bitmap){$bitmap.Dispose()};if($dpi-ne[IntPtr]::Zero){$null=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext($dpi)}}
 Assert-LiveOldClosed $live
}
