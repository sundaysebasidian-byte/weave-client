using Microsoft.Win32.SafeHandles;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;
using System.ComponentModel;

namespace Weave.CloudProxyIdentity;

// Pin the actual kernel process handle before acknowledging the worker.
// Emergency termination uses that same handle; no later PID lookup.
internal sealed class PinnedChild : IDisposable
{
    private readonly SafeProcessHandle _handle;
    private readonly bool _canTerminate;
    private PinnedChild(SafeProcessHandle h,bool canTerminate){_handle=h;_canTerminate=canTerminate;}
    private const uint ProcessTerminate=1, ProcessQueryLimited=0x1000, Synchronize=0x100000, TokenQuery=8, WaitObject=0, WaitTimeout=258;
    internal static PinnedChild Open(ReceiptDirectory dir,LeaseContract.WorkerLease lease) =>
        OpenVerified(dir,lease.Pid,lease.CreationTicks,lease.Sid,lease.ExeHash,canTerminate:true);
    internal static PinnedChild OpenGuardianReadOnly(ReceiptDirectory dir,LeaseContract.Arm arm,string exeHash) =>
        OpenVerified(dir,arm.GuardianPid,arm.GuardianTicks,arm.Sid,exeHash,canTerminate:false);
    private static PinnedChild OpenVerified(ReceiptDirectory dir,int pid,long ticks,string expectedSid,string expectedHash,bool canTerminate) {
        var h=OpenProcess((canTerminate?ProcessTerminate:0)|ProcessQueryLimited|Synchronize,false,pid);
        if(h.IsInvalid){h.Dispose();throw new Win32Exception(Marshal.GetLastWin32Error(),"worker handle");}
        try {
            if(!GetProcessTimes(h,out long created,out _,out _,out _))throw new Win32Exception(Marshal.GetLastWin32Error(),"worker creation");
            var b=new StringBuilder(1024);uint n=(uint)b.Capacity;
            if(!QueryFullProcessImageNameW(h,0,b,ref n)||n==0||n>=b.Capacity)throw new Win32Exception(Marshal.GetLastWin32Error(),"worker path");
            if(!OpenProcessToken(h,TokenQuery,out var token))throw new Win32Exception(Marshal.GetLastWin32Error(),"worker token");
            string sid;using(token)using(var identity=new WindowsIdentity(token.DangerousGetHandle()))sid=identity.User?.Value??"";
            var path=b.ToString();bool matches=string.Equals(Path.GetFullPath(path),dir.Exe,StringComparison.OrdinalIgnoreCase);
            string hash=matches?ReceiptDirectory.Sha(dir.Exe,512*1024*1024):"";
            if(!LeaseContract.PinnedProcessIdentity(pid,ticks,expectedSid,expectedHash,GetProcessId(h),
                DateTime.FromFileTimeUtc(created).Ticks,sid,hash,matches,WaitForSingleObject(h,0)==WaitTimeout))
                throw new InvalidDataException("exact live task identity");
            return new(h,canTerminate);
        }catch{h.Dispose();throw;}
    }
    internal bool Exited {
        get {var v=WaitForSingleObject(_handle,0);return v==WaitObject?true:v==WaitTimeout?false:throw new Win32Exception(Marshal.GetLastWin32Error(),"worker wait");}
    }
    internal bool EmergencyStop() {
        if(!_canTerminate)throw new InvalidOperationException("read-only guardian handle");
        if(Exited)return false;
        if(!TerminateProcess(_handle,18))throw new Win32Exception(Marshal.GetLastWin32Error(),"owned worker stop");
        if(WaitForSingleObject(_handle,6000)!=WaitObject)throw new IOException("owned worker still running");
        return true;
    }
    public void Dispose()=>_handle.Dispose();
    [DllImport("kernel32.dll",SetLastError=true)]private static extern SafeProcessHandle OpenProcess(uint desired,[MarshalAs(UnmanagedType.Bool)]bool inherit,int pid);
    [DllImport("kernel32.dll",SetLastError=true)][return:MarshalAs(UnmanagedType.Bool)]private static extern bool GetProcessTimes(SafeProcessHandle h,out long creation,out long exit,out long kernel,out long user);
    [DllImport("kernel32.dll",SetLastError=true,CharSet=CharSet.Unicode,ExactSpelling=true)][return:MarshalAs(UnmanagedType.Bool)]private static extern bool QueryFullProcessImageNameW(SafeProcessHandle h,uint flags,StringBuilder path,ref uint length);
    [DllImport("advapi32.dll",SetLastError=true)][return:MarshalAs(UnmanagedType.Bool)]private static extern bool OpenProcessToken(SafeProcessHandle process,uint access,out SafeAccessTokenHandle token);
    [DllImport("kernel32.dll",SetLastError=true)]private static extern uint GetProcessId(SafeProcessHandle h);
    [DllImport("kernel32.dll",SetLastError=true)]private static extern uint WaitForSingleObject(SafeProcessHandle h,uint milliseconds);
    [DllImport("kernel32.dll",SetLastError=true)][return:MarshalAs(UnmanagedType.Bool)]private static extern bool TerminateProcess(SafeProcessHandle process,uint code);
}
