using Weave.CloudProxyIdentity;

string role=args.Length>0&&args[0] is ("manager" or "guardian" or "worker")?args[0]:"invalid";
string phase="arguments";
try{
    ChildTrace.Stage(role,phase);
    if(args.Length!=6||role=="invalid"){ChildTrace.Denied(role,phase);return 17;}
    string root=args[1],nonce=args[2],testSid=args[3],runnerSid=args[4],exeHash=args[5];
    phase="basic";ChildTrace.Stage(role,phase);
    if(!LeaseContract.Basic(nonce,testSid,runnerSid,exeHash)){ChildTrace.Denied(role,phase);return 17;}
    phase="directory";ChildTrace.Stage(role,phase);
    var directory=new ReceiptDirectory(root,nonce,detail=>phase=detail);
    phase="managed-path";ChildTrace.Stage(role,phase);
    string managed=typeof(IdentityWorker).Assembly.Location;
    string expectedManaged=Path.Combine(directory.Bin,"Weave.Windows.Core.Tests.dll");
    string managedHash=Environment.GetEnvironmentVariable("WEAVE_SYSTEM_PROXY_MANAGED_SHA256")??"";
    if(!string.Equals(Path.GetFullPath(managed),expectedManaged,StringComparison.OrdinalIgnoreCase)){ChildTrace.Denied(role,phase);return 17;}
    phase="managed-hash";ChildTrace.Stage(role,phase);
    if(!LeaseContract.SameHash(ReceiptDirectory.Sha(expectedManaged,128*1024*1024),managedHash)){ChildTrace.Denied(role,phase);return 17;}
    phase="identity";ChildTrace.Stage(role,phase);
    IdentityWorker.Admit(role,directory,nonce,testSid,runnerSid,exeHash);
    phase="dispatch";ChildTrace.Stage(role,phase);
    int rc=role switch{
        "manager"=>await MixedProxyManager.Run(directory,nonce,testSid,exeHash),
        "guardian"=>await IdentityWorker.RunGuardian(directory,nonce,testSid,exeHash),
        "worker"=>await IdentityWorker.RunWorker(directory,nonce,testSid,exeHash),
        _=>17
    };
    ChildTrace.Stage(role,"terminal");
    return rc;
}catch(Exception error){ChildTrace.Red(role,phase,error);return 17;}

internal static class ChildTrace
{
    // Closed constant labels only, plus numeric HRESULT. No path, identity,
    // exception text, registry data, challenge, nonce or credential output.
    internal static void Stage(string role,string phase)=>Console.WriteLine($"SYSTEM_PROXY_CHILD_STAGE {role} {phase}");
    internal static void Denied(string role,string phase)=>Console.WriteLine($"SYSTEM_PROXY_CHILD_DENIED {role} {phase}");
    internal static void Red(string role,string phase,Exception error)=>Console.WriteLine($"SYSTEM_PROXY_CHILD_RED {role} {phase} {error.HResult}");
    internal static void DetailedRed(string role,string phase,Exception error) {
        Red(role,phase,error);
        if(error is System.ComponentModel.Win32Exception e)
            Console.WriteLine($"SYSTEM_PROXY_NATIVE_RED {role} {phase} {e.NativeErrorCode}");
    }
    internal static bool? SessionZero(){try{using var p=System.Diagnostics.Process.GetCurrentProcess();return p.SessionId==0;}catch{return null;}}
    internal static void FailureState<T>(string role,T state) =>
        Console.WriteLine("SYSTEM_PROXY_FAILURE_STATE "+role+" "+System.Text.Json.JsonSerializer.Serialize(state));
}
