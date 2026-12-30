# Actual old product's existing native notification-area menu, on disposable hosted Windows only.
# No process termination, prefs write, or production interprocess quit protocol.
function Exit-LiveOldViaTray($live){
 Must ($env:GITHUB_ACTIONS-ceq'true'-and$env:WEAVE_ISOLATED_SIGNED_UPGRADE-ceq'1') 'disposable legacy menu only'
 $p=$live.process;$p.Refresh();$b=Get-Content -LiteralPath (Join-Path $live.root 'before.json') -Raw|ConvertFrom-Json -DateKind String
 Must (!$p.HasExited-and$p.Id-eq$live.pid-and$p.StartTime.ToUniversalTime().ToString('o')-ceq$live.birthUTC-and$p.MainModule.FileName-ieq$b.exe-and(Hash $b.exe)-ceq$b.sha256-and$p.MainWindowHandle.ToInt64()-eq$b.hwnd-and$live.prefBefore-ceq(Hash $live.close)-and[IO.File]::ReadAllText($live.close)-ceq'tray') 'exact live old GUI default tray and file'
 Add-Type -AssemblyName UIAutomationClient
 Add-Type -AssemblyName System.Drawing
 if(-not ('WeaveLegacyTrayNative' -as [type])){Add-Type @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public static class WeaveLegacyTrayNative {
 [StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left,Top,Right,Bottom; }
 [StructLayout(LayoutKind.Sequential)] public struct Point { public int X,Y; }
 [StructLayout(LayoutKind.Sequential)] public struct GuiThreadInfo { public int Size,Flags; public IntPtr Active,Focus,Capture,MenuOwner,MoveSize,Caret; public Rect CaretRect; }
 delegate bool WindowEnum(IntPtr h,IntPtr p);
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
 public static IntPtr[] Menus(uint pid,uint thread) {
  var result=new List<IntPtr>();
  EnumThreadWindows(thread,(h,_)=>{ uint p;var t=GetWindowThreadProcessId(h,out p);
   if(p==pid&&t==thread&&IsWindowVisible(h)) {var n=new StringBuilder(32);GetClassName(h,n,n.Capacity);if(n.ToString()=="#32768")result.Add(h);}return true; },IntPtr.Zero);
  return result.ToArray();
 }
 public static bool ActiveMenu(uint thread,IntPtr owner) {
  var i=new GuiThreadInfo{Size=Marshal.SizeOf<GuiThreadInfo>()};return GetGUIThreadInfo(thread,ref i)&&(i.Flags&4)!=0&&i.MenuOwner==owner;
 }
}
'@}
 $h=$p.MainWindowHandle;[uint32]$owner=0;$thread=[WeaveLegacyTrayNative]::GetWindowThreadProcessId($h,[ref]$owner)
 Must ($owner-eq$p.Id-and$thread-gt0-and[WeaveLegacyTrayNative]::IsWindowVisible($h)) 'actual visible exact old main owner'
 # Emulate only the old app's real tray right-click notification. The following action is selected from the actual rendered native menu.
 Must ([WeaveLegacyTrayNative]::PostMessage($h,0x805a,[UIntPtr]90,[IntPtr]0x205)) 'actual exact old TrayIcon callback'
 $clock=[Diagnostics.Stopwatch]::StartNew();$menu=$null;$item=$null;$menuH=[IntPtr]::Zero
 do{
  if([WeaveLegacyTrayNative]::ActiveMenu($thread,$h)){
   $menus=@([WeaveLegacyTrayNative]::Menus($owner,$thread));Must ($menus.Count-le1) 'ambiguous native popup owner'
   if($menus.Count-eq1){
    $menuH=$menus[0];$menu=[System.Windows.Automation.AutomationElement]::FromHandle($menuH)
    if($menu){
     $nodes=$menu.FindAll([System.Windows.Automation.TreeScope]::Descendants,[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::ControlTypeProperty,[System.Windows.Automation.ControlType]::MenuItem))
     $matched=@($nodes|Where-Object{$_.Current.ProcessId-eq$owner-and$_.Current.Name-cin@('Disconnect and quit','断开并退出')-and$_.Current.IsEnabled-and!$_.Current.IsOffscreen})
     Must ($matched.Count-le1) 'ambiguous exact native quit item';if($matched.Count-eq1){$item=$matched[0];break}
    }
   }
  }
  Start-Sleep -Milliseconds 80
 }while($clock.ElapsedMilliseconds-lt7000-and!$p.HasExited)
 Must ($item-and$menuH-ne[IntPtr]::Zero-and[WeaveLegacyTrayNative]::ActiveMenu($thread,$h)) 'actual old default-tray menu and exact visible quit unavailable'
 $bounds=$item.Current.BoundingRectangle;Must ($bounds.Width-gt0-and$bounds.Height-gt0-and[double]::IsFinite($bounds.X)-and[double]::IsFinite($bounds.Y)) 'exact finite menu item'
 $dpi=[WeaveLegacyTrayNative]::SetThreadDpiAwarenessContext([IntPtr](-4));$r=[WeaveLegacyTrayNative+Rect]::new();$bitmap=$null;$g=$null
 try{
  Must ([WeaveLegacyTrayNative]::GetWindowRect($menuH,[ref]$r)-and$r.Right-$r.Left-ge40-and$r.Bottom-$r.Top-ge40-and$r.Right-$r.Left-le1200-and$r.Bottom-$r.Top-le1200) 'actual finite owned native popup'
  Must ($bounds.X-ge$r.Left-2-and$bounds.Y-ge$r.Top-2-and$bounds.Right-le$r.Right+2-and$bounds.Bottom-le$r.Bottom+2) 'actual full quit item within exact popup'
  $shot=Join-Path $live.root 'actual-legacy-tray-menu.png';$bitmap=[Drawing.Bitmap]::new($r.Right-$r.Left,$r.Bottom-$r.Top);$g=[Drawing.Graphics]::FromImage($bitmap);$g.CopyFromScreen($r.Left,$r.Top,0,0,$bitmap.Size);$bitmap.Save($shot,[Drawing.Imaging.ImageFormat]::Png)
  $label=[string]$item.Current.Name;$action='';$pattern=$null
  if($item.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern,[ref]$pattern)){
   Must ([WeaveLegacyTrayNative]::ActiveMenu($thread,$h)-and$item.Current.ProcessId-eq$owner-and$item.Current.Name-ceq$label) 'exact live menu owner before invoke'
   ([System.Windows.Automation.InvokePattern]$pattern).Invoke();$action='owned native UIA Invoke'
  }else{
   # Real click only when native owned menu and exact visible UIA item geometry support it.
   $pt=[WeaveLegacyTrayNative+Point]::new();$pt.X=[int][Math]::Floor($bounds.X+$bounds.Width/2);$pt.Y=[int][Math]::Floor($bounds.Y+$bounds.Height/2)
   [uint32]$at=0;$clicked=[WeaveLegacyTrayNative]::WindowFromPoint($pt);$null=[WeaveLegacyTrayNative]::GetWindowThreadProcessId($clicked,[ref]$at)
   Must ($clicked-eq$menuH-and$at-eq$owner-and[WeaveLegacyTrayNative]::ActiveMenu($thread,$h)-and$item.Current.ProcessId-eq$owner) 'exact current native popup point'
   Must ([WeaveLegacyTrayNative]::SetCursorPos($pt.X,$pt.Y)) 'disposable owned exact menu point';[WeaveLegacyTrayNative]::mouse_event(2,0,0,0,[UIntPtr]::Zero);[WeaveLegacyTrayNative]::mouse_event(4,0,0,0,[UIntPtr]::Zero);$action='actual exact owned native menu click'
  }
  WriteReceipt (Join-Path $live.root 'legacy-tray-action.json') ([ordered]@{pid=$owner;birthUTC=$live.birthUTC;hwnd=$h.ToInt64();popup=$menuH.ToInt64();thread=$thread;menuClass='#32768';item=$label;action=$action;oldDefaultTray=$true;nativeCallback='actual old TrayIcon WM_RBUTTONUP';captureSHA256=(Hash $shot);captureWidth=$bitmap.Width;captureHeight=$bitmap.Height;bounds=@($bounds.X,$bounds.Y,$bounds.Width,$bounds.Height);noPreferenceMutation=$true})
 }finally{if($g){$g.Dispose()};if($bitmap){$bitmap.Dispose()};if($dpi-ne[IntPtr]::Zero){$null=[WeaveLegacyTrayNative]::SetThreadDpiAwarenessContext($dpi)}}
 Assert-LiveOldClosed $live
}
