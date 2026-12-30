using System.Diagnostics;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text.Json;
using Microsoft.Win32;
using Weave.Windows;
using Weave.Windows.Core.Tests;

namespace Weave.CloudProxyIdentity;

internal static class IdentityWorker
{
    private const string RegistryPath=@"Software\Microsoft\Windows\CurrentVersion\Internet Settings";
    private const string Bypass="<local>;localhost;127.*;10.*;192.168.*";
    internal sealed record Field(string? Kind,string? Text,int? Number);
    internal sealed record Snapshot(Field Enable,Field Server,Field Override,Field Pac);
    private static Snapshot ReadRegistry() {
        using var key=Registry.CurrentUser.OpenSubKey(RegistryPath,writable:false)??throw new IOException("manual registry unavailable");
        return ReadRegistry(key);
    }
    private static Snapshot ReadRegistry(RegistryKey key) {
        Field Read(string name) {
            if(!key.GetValueNames().Contains(name,StringComparer.OrdinalIgnoreCase))return new(null,null,null);
            var kind=key.GetValueKind(name);var data=key.GetValue(name,null,RegistryValueOptions.DoNotExpandEnvironmentNames);
            return (kind,data) switch {
                (RegistryValueKind.String,string s)=>new("String",s,null),
                (RegistryValueKind.DWord,int n)=>new("DWord",null,n),
                _=>throw new InvalidDataException("unsupported manual proxy baseline")
            };
        }
        return new(Read("ProxyEnable"),Read("ProxyServer"),Read("ProxyOverride"),Read("AutoConfigURL"));
    }
    private static bool BaselineCompatible(Snapshot s)=> (s.Enable.Kind is null || (s.Enable.Kind=="DWord"&&s.Enable.Number==0)) &&
        (s.Server.Kind is null or "String")&&(s.Override.Kind is null or "String")&&(s.Pac.Kind is null or "String")&&string.IsNullOrWhiteSpace(s.Pac.Text);
    internal static bool OwnedApplied(Snapshot b,Snapshot current,int port)=>port is >=1 and <=65535&&
        current.Enable==new Field("DWord",null,1)&&current.Server==new Field("String","127.0.0.1:"+port.ToString(System.Globalization.CultureInfo.InvariantCulture),null)&&
        current.Override==new Field("String",Bypass,null)&&current.Pac==b.Pac;
    private static string Hash(ReadOnlySpan<byte> bytes)=>Convert.ToHexString(SHA256.HashData(bytes)).ToLowerInvariant();
    private static string Fingerprint(Snapshot s)=>Hash(JsonSerializer.SerializeToUtf8Bytes(s,LeaseContract.Json));
    private static bool BackupAbsent(ReceiptDirectory dir)=>!File.Exists(Path.Combine(dir.Proxy,"system-proxy-backup.bin"));
    private static string WriteChallenge(ReceiptDirectory dir,string name) {
        byte[] challenge=RandomNumberGenerator.GetBytes(32);
        try{
            var hash=Hash(challenge);
            byte[] cipher=new WindowsDpapiProtector().Protect(challenge);
            try{dir.WriteBytes(false,name,cipher);}finally{CryptographicOperations.ZeroMemory(cipher);}
            return hash;
        }finally{CryptographicOperations.ZeroMemory(challenge);}
    }
    private static bool VerifyChallenge(ReceiptDirectory dir,string name,string expected) {
        byte[] cipher=dir.ReadBytes(false,name);
        try{
            byte[] plain=new WindowsDpapiProtector().Unprotect(cipher);
            try{return plain.Length==32&&LeaseContract.SameHash(Hash(plain),expected);}
            finally{CryptographicOperations.ZeroMemory(plain);}
        }finally{CryptographicOperations.ZeroMemory(cipher);}
    }
    private static (int Pid,long Ticks) OwnProcess() {
        using var p=Process.GetCurrentProcess();return (p.Id,p.StartTime.ToUniversalTime().Ticks);
    }
    internal static void Admit(string role,ReceiptDirectory dir,string nonce,string testSid,string runnerSid,string exeHash) {
        static string? E(string k)=>Environment.GetEnvironmentVariable(k);
        if(!OperatingSystem.IsWindows()|| !LeaseContract.Basic(nonce,testSid,runnerSid,exeHash)||
           E("GITHUB_ACTIONS")!="true"||E("RUNNER_OS")!="Windows"||E("GITHUB_REPOSITORY")!=LeaseContract.Repo||
           E("GITHUB_REF")!=LeaseContract.Ref||E("GITHUB_EVENT_NAME")!="push"||E("GITHUB_RUN_ATTEMPT")!="1"||
           E("WEAVE_CLOUD_SYSTEM_PROXY")!="1"||!LeaseContract.SameHash(ReceiptDirectory.Sha(dir.Exe,512*1024*1024),exeHash))
            throw new InvalidOperationException("exact dedicated hosted admission");
        using var id=WindowsIdentity.GetCurrent();
        string sid=id.User?.Value??"";bool admin=new WindowsPrincipal(id).IsInRole(WindowsBuiltInRole.Administrator);
        if(!LeaseContract.RoleIdentity(role,sid,testSid,runnerSid,admin))throw new InvalidDataException("actual independent account");
        if(role!="manager"){
            // Exact one loaded disposable profile, not SYSTEM, Default or the
            // runner identity. Actual registry/DPAPI challenge joins follow.
            string profile=Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            if(string.IsNullOrWhiteSpace(profile)||!Directory.Exists(profile)||!id.Name.EndsWith("\\WV"+nonce[..12],StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException("expected loaded local test profile");
            ReceiptDirectory.RequireRegularDirectory(dir.Proxy);
            using var own=Registry.Users.OpenSubKey(testSid+"\\"+RegistryPath,writable:false)??throw new IOException("exact loaded task SID hive");
            if(ReadRegistry(own)!=ReadRegistry())throw new InvalidDataException("HKCU does not match exact loaded task SID hive");
        }
    }
    internal static async Task<int> RunWorker(ReceiptDirectory dir,string nonce,string sid,string exeHash) {
        using var time=new CancellationTokenSource(TimeSpan.FromSeconds(82));
        var token=time.Token;var me=OwnProcess();var proxy=new WindowsSystemProxy(dir.Proxy);
        Snapshot? baseline=null;PinnedChild? guardianLive=null;bool handshake=false,before=false,proxied=false,via=false,after=false,restored=false,backupGone=false,normal=false,other=false,mutationAdmitted=false;
        int initialHttp=0,proxyHttp=0,lastHttp=0;long initialMs=-1,proxyMs=-1,lastMs=-1;
        try {
            baseline=ReadRegistry();
            if(!BaselineCompatible(baseline)||!BackupAbsent(dir))throw new InvalidDataException("expected ordinary clean profile only");
            string hash=Fingerprint(baseline);
            var arm=await dir.Wait<LeaseContract.Arm>(false,"guardian-arm.json",TimeSpan.FromSeconds(12),token);
            if(!LeaseContract.ValidArm(arm,nonce,sid,hash)||!VerifyChallenge(dir,"guardian-challenge.bin",arm.ChallengeHash))throw new InvalidDataException("actual same test SID DPAPI arm");
            guardianLive=PinnedChild.OpenGuardianReadOnly(dir,arm,exeHash);
            string challenge=WriteChallenge(dir,"worker-challenge.bin");
            var lease=new LeaseContract.WorkerLease(nonce,sid,hash,challenge,exeHash,me.Pid,me.Ticks,true);
            if(!LeaseContract.ValidLease(lease,arm,exeHash))throw new InvalidDataException("exact worker lease");
            dir.Write(false,"worker-lease.json",lease);
            var ack=await dir.Wait<LeaseContract.Ack>(false,"guardian-ack.json",TimeSpan.FromSeconds(12),token);
            if(!LeaseContract.ValidAck(ack,lease)||guardianLive.Exited)throw new InvalidDataException("actual independently acknowledged live worker/DPAPI guardian");
            handshake=true;
            var ready=await dir.Wait<LeaseContract.ManagerReady>(true,"manager-ready.json",TimeSpan.FromSeconds(12),token);
            if(ready.Nonce!=nonce||ready.MixedPort is <1 or >65535||!LeaseContract.SameHash(Fingerprint(ReadRegistry()),hash))throw new InvalidDataException("actual unchanged profile before request");
            var direct=ManualProxyDesktopProbe.Probe(false);initialHttp=direct.Http;initialMs=direct.ElapsedMs;before=direct.Http==200&&!direct.UsedManualProxy&&!direct.FromCache&&direct.PublicA.Length>0;
            if(!before||guardianLive.Exited||!LeaseContract.SameHash(Fingerprint(ReadRegistry()),hash))throw new IOException("actual baseline WinINet direct and live guardian");
            mutationAdmitted=true; // only after same loaded account and guardian ack
            proxy.Enable(ready.MixedPort);
            bool applied=OwnedApplied(baseline,ReadRegistry(),ready.MixedPort);bool backup= !BackupAbsent(dir);
            if(!applied||!backup)throw new IOException("real system proxy apply");
            dir.Write(false,"worker-enabled.json",new LeaseContract.Enabled(nonce,me.Pid,me.Ticks,applied,backup));
            var permit=await dir.Wait<LeaseContract.Permit>(true,"manager-permit.json",TimeSpan.FromSeconds(22),token);
            if(!LeaseContract.ValidPermit(permit,lease)||guardianLive.Exited||!OwnedApplied(baseline,ReadRegistry(),ready.MixedPort))throw new IOException("actual independent control before proxied request");
            var measured=ManualProxyDesktopProbe.Probe(true);proxyHttp=measured.Http;proxyMs=measured.ElapsedMs;proxied=measured.Http==200&&!measured.FromCache&&measured.PublicA.Length>0;via=measured.UsedManualProxy;
            if(!proxied||!via||guardianLive.Exited||!OwnedApplied(baseline,ReadRegistry(),ready.MixedPort))throw new IOException("actual manual WinINet transit");
            proxy.Recover();
            restored=ReadRegistry()==baseline;backupGone=BackupAbsent(dir);
            if(!restored||!backupGone)throw new IOException("actual same-user normal restore");
            var last=ManualProxyDesktopProbe.Probe(false);lastHttp=last.Http;lastMs=last.ElapsedMs;after=last.Http==200&&!last.FromCache&&!last.UsedManualProxy&&last.PublicA.Length>0;
            other=ReadRegistry()==baseline;normal=after&&other;
        }catch(Exception error){Console.WriteLine("WORKER_PHASE_RED "+error.GetType().Name);}
        finally {
            // Only recover after exact admission; if setup failed before ack
            // the independent guardian remains responsible and no mutation ran.
            try{if(mutationAdmitted)proxy.Recover();restored=baseline is not null&&ReadRegistry()==baseline;backupGone=BackupAbsent(dir);}
            catch(Exception error){Console.WriteLine("WORKER_RECOVERY_RED "+error.GetType().Name);restored=false;backupGone=false;normal=false;}
            guardianLive?.Dispose();
            try{dir.Write(false,"worker-final.json",new LeaseContract.WorkerFinal(nonce,me.Pid,me.Ticks,handshake,before,proxied,via,after,restored,backupGone,normal&&restored&&backupGone,other,initialHttp,proxyHttp,lastHttp,initialMs,proxyMs,lastMs));}
            catch(Exception error){Console.WriteLine("WORKER_RECEIPT_RED "+error.GetType().Name);normal=false;}
        }
        return normal&&restored&&backupGone?0:19;
    }

    internal static async Task<int> RunGuardian(ReceiptDirectory dir,string nonce,string sid,string exeHash) {
        using var time=new CancellationTokenSource(TimeSpan.FromSeconds(115));
        var token=time.Token;var me=OwnProcess();var proxy=new WindowsSystemProxy(dir.Proxy);
        Snapshot? baseline=null;PinnedChild? child=null;bool ack=false,challenge=false,workerExited=false,emergency=false,restored=false,backupGone=false,cleanup=false,normal=false;
        try {
            baseline=ReadRegistry();if(!BaselineCompatible(baseline)||!BackupAbsent(dir))throw new InvalidDataException("guardian clean baseline");
            string hash=Fingerprint(baseline), challengeHash=WriteChallenge(dir,"guardian-challenge.bin");
            var arm=new LeaseContract.Arm(nonce,sid,hash,challengeHash,me.Pid,me.Ticks);dir.Write(false,"guardian-arm.json",arm);
            var lease=await dir.Wait<LeaseContract.WorkerLease>(false,"worker-lease.json",TimeSpan.FromSeconds(25),token);
            if(!LeaseContract.ValidLease(lease,arm,exeHash)||!VerifyChallenge(dir,"worker-challenge.bin",lease.ChallengeHash)||ReadRegistry()!=baseline)throw new InvalidDataException("guardian independent actual DPAPI, identity and baseline");
            challenge=true;child=PinnedChild.Open(dir,lease);
            // No worker mutation may begin until this exact pinned handle exists.
            dir.Write(false,"guardian-ack.json",new LeaseContract.Ack(nonce,hash,lease.Pid,lease.CreationTicks,true));ack=true;
            var clock=Stopwatch.StartNew();
            while(!child.Exited&&clock.Elapsed<TimeSpan.FromSeconds(78)){await Task.Delay(100,token);}
            if(!child.Exited)emergency=child.EmergencyStop();
            workerExited=child.Exited;
            if(!workerExited)throw new IOException("guardian worker retirement");
            proxy.Recover();restored=ReadRegistry()==baseline;backupGone=BackupAbsent(dir);cleanup=restored&&backupGone;
            if(!cleanup)throw new IOException("guardian exact baseline not restored");
            normal=!emergency;
        }catch(Exception error){Console.WriteLine("GUARDIAN_PHASE_RED "+error.GetType().Name);}
        finally {
            try {
                // If acknowledged and still running, terminate only the same
                // verified kernel handle; no PID reuse/other account lookup.
                if(ack&&child is not null){
                    if(!child.Exited)emergency|=child.EmergencyStop();
                    workerExited=child.Exited;
                }
                // Never recover concurrently with a potentially active writer.
                // An unacknowledged worker was forbidden to mutate at all.
                if((ack&&workerExited)||!ack){
                    if(ack)proxy.Recover();
                    restored=baseline is not null&&ReadRegistry()==baseline;backupGone=BackupAbsent(dir);cleanup=restored&&backupGone;
                }else cleanup=false;
            }catch(Exception error){Console.WriteLine("GUARDIAN_RECOVERY_RED "+error.GetType().Name);cleanup=false;}
            child?.Dispose();
            try{dir.Write(false,"guardian-final.json",new LeaseContract.GuardianFinal(nonce,ack,challenge,workerExited,emergency,restored,backupGone,cleanup));}
            catch(Exception error){Console.WriteLine("GUARDIAN_RECEIPT_RED "+error.GetType().Name);cleanup=false;}
        }
        return normal&&ack&&workerExited&&!emergency&&cleanup?0:20;
    }
}
