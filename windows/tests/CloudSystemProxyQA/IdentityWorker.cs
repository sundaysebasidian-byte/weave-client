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
        // A first real WinINet session can initialize Internet Options in
        // a fresh disposable profile. No product proxy mutation is admitted
        // until the warmed exact immutable baseline is independently pinned.
        using var time=new CancellationTokenSource();
        var token=time.Token;var me=OwnProcess();var proxy=new WindowsSystemProxy(dir.Proxy);
        Snapshot? baseline=null;PinnedChild? guardianLive=null;bool handshake=false,before=false,proxied=false,via=false,after=false,restored=false,backupGone=false,normal=false,other=false,mutationAdmitted=false;
        string phase="worker-baseline";
        uint? probeStatus=null,probeFlags=null;long? probeElapsedMs=null;
        bool? directEnableSame=null,directServerSame=null,directOverrideSame=null,directPacSame=null,directGuardianLive=null;
        bool? warmEnableSame=null,warmServerSame=null,warmOverrideSame=null,warmPacSame=null;
        int initialHttp=0,proxyHttp=0,lastHttp=0;long initialMs=-1,proxyMs=-1,lastMs=-1;
        try {
            phase="worker-prewarm-before";var initial=ReadRegistry();
            if(!BaselineCompatible(initial)||!BackupAbsent(dir))throw new InvalidDataException("exact new clean profile before direct initialization");
            phase="worker-prewarm-direct";uint? warmStatus=null,warmFlags=null;long? warmElapsed=null;
            var warm=ManualProxyDesktopProbe.Probe(false,step=>phase="warm-"+step,(status,flags,elapsed)=>{warmStatus=probeStatus=status;warmFlags=probeFlags=flags;warmElapsed=probeElapsedMs=elapsed;});
            if(warm.Http!=200||warm.UsedManualProxy||warm.FromCache||warm.PublicA.Length==0||warmStatus!=200||warmFlags is not (0 or 64)||
               warmElapsed is null||warmElapsed<0||warmElapsed>30000)throw new IOException("exact initial actual direct initialization");
            phase="worker-prewarm-baseline";baseline=ReadRegistry();
            warmEnableSame=initial.Enable==baseline.Enable;warmServerSame=initial.Server==baseline.Server;
            warmOverrideSame=initial.Override==baseline.Override;warmPacSame=initial.Pac==baseline.Pac;
            if(!BaselineCompatible(baseline)||!BackupAbsent(dir))throw new InvalidDataException("warmed ordinary clean profile only");
            // The complete actual four-field registry snapshot (not only
            // enabled or server) must remain identical across three samples.
            for(int sample=1;sample<3;sample++){
                await Task.Delay(100,token);
                if(ReadRegistry()!=baseline||!BackupAbsent(dir))throw new IOException("exact post-prewarm baseline unstable");
            }
            string hash=Fingerprint(baseline);
            var warmReceipt=new LeaseContract.Prewarm(nonce,sid,hash,me.Pid,me.Ticks,warm.Http,warmFlags.Value,warmElapsed.Value,
                true,true,true,3,initial.Enable==baseline.Enable,initial.Server==baseline.Server,initial.Override==baseline.Override,initial.Pac==baseline.Pac);
            phase="worker-prewarm-write";if(!LeaseContract.ValidPrewarm(warmReceipt,nonce,sid))throw new InvalidDataException("actual prewarmed receipt");
            dir.Write(false,"worker-prewarm.json",warmReceipt);
            phase="worker-prewarm-manager";var managerPre=await dir.Wait<LeaseContract.ManagerReady>(true,"manager-ready.json",TimeSpan.FromSeconds(35),token);
            if(managerPre.Nonce!=nonce||managerPre.MixedPort is <1 or >65535||ReadRegistry()!=baseline||!BackupAbsent(dir))
                throw new IOException("actual warmed profile changed before original guardian admission");
            // The old controller started the worker only after the actual
            // guardian arm. Wait for that prerequisite under the same outer
            // 25s guardian bound, then start the original post-arm 82s lease.
            // Every post-arm operation retains its original deadline.
            phase="worker-guardian-arm";var arm=await dir.Wait<LeaseContract.Arm>(false,"guardian-arm.json",TimeSpan.FromSeconds(25),token);
            time.CancelAfter(TimeSpan.FromSeconds(82));
            phase="worker-guardian-dpapi";if(!LeaseContract.ValidArm(arm,nonce,sid,hash)||!VerifyChallenge(dir,"guardian-challenge.bin",arm.ChallengeHash))throw new InvalidDataException("actual same test SID DPAPI arm");
            phase="worker-guardian-handle";guardianLive=PinnedChild.OpenGuardianReadOnly(dir,arm,exeHash);
            phase="worker-challenge";string challenge=WriteChallenge(dir,"worker-challenge.bin");
            phase="worker-lease";var lease=new LeaseContract.WorkerLease(nonce,sid,hash,challenge,exeHash,me.Pid,me.Ticks,true);
            if(!LeaseContract.ValidLease(lease,arm,exeHash))throw new InvalidDataException("exact worker lease");
            phase="worker-lease-write";dir.Write(false,"worker-lease.json",lease);
            phase="worker-ack";var ack=await dir.Wait<LeaseContract.Ack>(false,"guardian-ack.json",TimeSpan.FromSeconds(12),token);
            phase="worker-ack-proof";if(!LeaseContract.ValidAck(ack,lease)||guardianLive.Exited)throw new InvalidDataException("actual independently acknowledged live worker/DPAPI guardian");
            handshake=true;
            phase="worker-manager-ready";var ready=await dir.Wait<LeaseContract.ManagerReady>(true,"manager-ready.json",TimeSpan.FromSeconds(12),token);
            phase="worker-manager-proof";if(ready.Nonce!=nonce||ready.MixedPort is <1 or >65535||!LeaseContract.SameHash(Fingerprint(ReadRegistry()),hash))throw new InvalidDataException("actual unchanged profile before request");
            phase="worker-direct-probe";probeStatus=null;probeFlags=null;probeElapsedMs=null;var direct=ManualProxyDesktopProbe.Probe(false, step=>phase="direct-"+step,(status,flags,elapsed)=>{probeStatus=status;probeFlags=flags;probeElapsedMs=elapsed;});initialHttp=direct.Http;initialMs=direct.ElapsedMs;before=direct.Http==200&&!direct.UsedManualProxy&&!direct.FromCache&&direct.PublicA.Length>0;
            phase="worker-direct-gate";var postDirect=ReadRegistry();
            directEnableSame=postDirect.Enable==baseline.Enable;directServerSame=postDirect.Server==baseline.Server;
            directOverrideSame=postDirect.Override==baseline.Override;directPacSame=postDirect.Pac==baseline.Pac;directGuardianLive=!guardianLive.Exited;
            if(!before||!directGuardianLive.Value||!LeaseContract.SameHash(Fingerprint(postDirect),hash))throw new IOException("actual baseline WinINet direct and live guardian");
            mutationAdmitted=true; // only after same loaded account and guardian ack
            phase="worker-proxy-enable";proxy.Enable(ready.MixedPort);
            phase="worker-applied-state";bool applied=OwnedApplied(baseline,ReadRegistry(),ready.MixedPort);bool backup= !BackupAbsent(dir);
            if(!applied||!backup)throw new IOException("real system proxy apply");
            phase="worker-enabled-write";dir.Write(false,"worker-enabled.json",new LeaseContract.Enabled(nonce,me.Pid,me.Ticks,applied,backup));
            phase="worker-manager-permit";var permit=await dir.Wait<LeaseContract.Permit>(true,"manager-permit.json",TimeSpan.FromSeconds(22),token);
            phase="worker-permit-proof";if(!LeaseContract.ValidPermit(permit,lease)||guardianLive.Exited||!OwnedApplied(baseline,ReadRegistry(),ready.MixedPort))throw new IOException("actual independent control before proxied request");
            phase="worker-proxy-probe";probeStatus=null;probeFlags=null;probeElapsedMs=null;var measured=ManualProxyDesktopProbe.Probe(true, step=>phase="proxy-"+step,(status,flags,elapsed)=>{probeStatus=status;probeFlags=flags;probeElapsedMs=elapsed;});proxyHttp=measured.Http;proxyMs=measured.ElapsedMs;proxied=measured.Http==200&&!measured.FromCache&&measured.PublicA.Length>0;via=measured.UsedManualProxy;
            phase="worker-proxy-gate";if(!proxied||!via||guardianLive.Exited||!OwnedApplied(baseline,ReadRegistry(),ready.MixedPort))throw new IOException("actual manual WinINet transit");
            phase="worker-normal-recover";proxy.Recover();
            phase="worker-normal-restored";restored=ReadRegistry()==baseline;backupGone=BackupAbsent(dir);
            if(!restored||!backupGone)throw new IOException("actual same-user normal restore");
            phase="worker-after-probe";probeStatus=null;probeFlags=null;probeElapsedMs=null;var last=ManualProxyDesktopProbe.Probe(false, step=>phase="after-"+step,(status,flags,elapsed)=>{probeStatus=status;probeFlags=flags;probeElapsedMs=elapsed;});lastHttp=last.Http;lastMs=last.ElapsedMs;after=last.Http==200&&!last.FromCache&&!last.UsedManualProxy&&last.PublicA.Length>0;
            phase="worker-final-state";other=ReadRegistry()==baseline;normal=after&&other;
        }catch(Exception error){ChildTrace.DetailedRed("worker",phase,error);}
        finally {
            // Only recover after exact admission; if setup failed before ack
            // the independent guardian remains responsible and no mutation ran.
            try{if(mutationAdmitted)proxy.Recover();restored=baseline is not null&&ReadRegistry()==baseline;backupGone=BackupAbsent(dir);}
            catch(Exception error){ChildTrace.DetailedRed("worker","worker-recovery",error);restored=false;backupGone=false;normal=false;}
            guardianLive?.Dispose();
            try{dir.Write(false,"worker-final.json",new LeaseContract.WorkerFinal(nonce,me.Pid,me.Ticks,handshake,before,proxied,via,after,restored,backupGone,normal&&restored&&backupGone,other,initialHttp,proxyHttp,lastHttp,initialMs,proxyMs,lastMs));}
            catch(Exception error){ChildTrace.DetailedRed("worker","worker-receipt",error);normal=false;}
            if(!normal||!restored||!backupGone)ChildTrace.FailureState("worker",new{handshake,before,proxied,via,after,restored,backupGone,normal,other,mutationAdmitted,probeStatus,probeFlags,probeElapsedMs,directEnableSame,directServerSame,directOverrideSame,directPacSame,directGuardianLive,warmEnableSame,warmServerSame,warmOverrideSame,warmPacSame,sessionZero=ChildTrace.SessionZero(),userInteractive=Environment.UserInteractive});
        }
        return normal&&restored&&backupGone?0:19;
    }

    internal static async Task<int> RunGuardian(ReceiptDirectory dir,string nonce,string sid,string exeHash) {
        using var time=new CancellationTokenSource(TimeSpan.FromSeconds(115));
        var token=time.Token;var me=OwnProcess();var proxy=new WindowsSystemProxy(dir.Proxy);
        Snapshot? baseline=null;PinnedChild? child=null;bool ack=false,challenge=false,workerExited=false,emergency=false,restored=false,backupGone=false,cleanup=false,normal=false;
        string phase="guardian-baseline";
        try {
            phase="guardian-prewarm";var warm=await dir.Wait<LeaseContract.Prewarm>(false,"worker-prewarm.json",TimeSpan.FromSeconds(5),token);
            baseline=ReadRegistry();phase="guardian-clean-profile";if(!BaselineCompatible(baseline)||!BackupAbsent(dir)||
                !LeaseContract.ValidPrewarm(warm,nonce,sid)||!LeaseContract.SameHash(Fingerprint(baseline),warm.BaselineHash))
                throw new InvalidDataException("guardian exact immutable warmed clean baseline");
            phase="guardian-challenge";string hash=Fingerprint(baseline), challengeHash=WriteChallenge(dir,"guardian-challenge.bin");
            phase="guardian-arm-write";var arm=new LeaseContract.Arm(nonce,sid,hash,challengeHash,me.Pid,me.Ticks);dir.Write(false,"guardian-arm.json",arm);
            phase="guardian-worker-lease";var lease=await dir.Wait<LeaseContract.WorkerLease>(false,"worker-lease.json",TimeSpan.FromSeconds(25),token);
            phase="guardian-worker-dpapi";if(!LeaseContract.ValidLease(lease,arm,exeHash)||lease.Pid!=warm.WorkerPid||lease.CreationTicks!=warm.WorkerTicks||!VerifyChallenge(dir,"worker-challenge.bin",lease.ChallengeHash)||ReadRegistry()!=baseline)throw new InvalidDataException("guardian independent actual DPAPI, identity and baseline");
            phase="guardian-worker-handle";challenge=true;child=PinnedChild.Open(dir,lease);
            // No worker mutation may begin until this exact pinned handle exists.
            phase="guardian-ack-write";dir.Write(false,"guardian-ack.json",new LeaseContract.Ack(nonce,hash,lease.Pid,lease.CreationTicks,true));ack=true;
            phase="guardian-worker-wait";var clock=Stopwatch.StartNew();
            while(!child.Exited&&clock.Elapsed<TimeSpan.FromSeconds(78)){await Task.Delay(100,token);}
            if(!child.Exited)emergency=child.EmergencyStop();
            phase="guardian-worker-exit";workerExited=child.Exited;
            if(!workerExited)throw new IOException("guardian worker retirement");
            phase="guardian-normal-recover";proxy.Recover();restored=ReadRegistry()==baseline;backupGone=BackupAbsent(dir);cleanup=restored&&backupGone;
            phase="guardian-normal-restored";if(!cleanup)throw new IOException("guardian exact baseline not restored");
            normal=!emergency;
        }catch(Exception error){ChildTrace.DetailedRed("guardian",phase,error);}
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
            }catch(Exception error){ChildTrace.DetailedRed("guardian","guardian-recovery",error);cleanup=false;}
            child?.Dispose();
            try{dir.Write(false,"guardian-final.json",new LeaseContract.GuardianFinal(nonce,ack,challenge,workerExited,emergency,restored,backupGone,cleanup));}
            catch(Exception error){ChildTrace.DetailedRed("guardian","guardian-receipt",error);cleanup=false;}
            if(!normal||!ack||!workerExited||emergency||!cleanup)ChildTrace.FailureState("guardian",new{ack,challenge,workerExited,emergency,restored,backupGone,cleanup,sessionZero=ChildTrace.SessionZero(),userInteractive=Environment.UserInteractive});
        }
        return normal&&ack&&workerExited&&!emergency&&cleanup?0:20;
    }
}
