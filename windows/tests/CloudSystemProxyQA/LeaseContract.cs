using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Weave.CloudProxyIdentity;

internal static class LeaseContract
{
    internal const int MaxReceipt = 64 * 1024;
    internal const string WorkerExe = "Weave.Windows.Core.Tests.exe";
    internal const string Repo = "sundaysebasidian-byte/weave-client";
    internal const string Ref = "refs/heads/windows/qa-279-cloud-systemproxy-1230-6623131-v7-root-cleanup";
    internal const string Prefix = "WeaveProxyQA-";
    internal static bool Hex(string? s, int n) => s is { } && s.Length == n &&
        s.All(c => c is >= '0' and <= '9' or >= 'a' and <= 'f');
    internal static bool SameHash(string a, string b) => Hex(a, 64) && Hex(b, 64) &&
        CryptographicOperations.FixedTimeEquals(Convert.FromHexString(a), Convert.FromHexString(b));
    internal static bool Sid(string? s) {
        if(s is null||!s.StartsWith("S-1-5-21-",StringComparison.Ordinal)||s.Length>53)return false;
        var components=s[9..].Split('-');
        return components.Length==4&&components.All(c=>c.Length is >=1 and <=10&&
            (c.Length==1||c[0]!='0')&&c.All(x=>x is >= '0' and <= '9')&&
            uint.TryParse(c,System.Globalization.NumberStyles.None,System.Globalization.CultureInfo.InvariantCulture,out _));
    }
    internal static bool Basic(string nonce,string testSid,string runnerSid,string exeHash) =>
        Hex(nonce,32) && Sid(testSid) && Sid(runnerSid) && testSid != runnerSid &&
        testSid[..testSid.LastIndexOf('-')]==runnerSid[..runnerSid.LastIndexOf('-')] && Hex(exeHash,64);
    internal static bool RoleIdentity(string role,string currentSid,string testSid,string runnerSid,bool isAdmin) =>
        role == "manager" ? currentSid == runnerSid && isAdmin :
        role is "guardian" or "worker" && currentSid == testSid && !isAdmin && currentSid != runnerSid;
    internal record Prewarm(string Nonce,string Sid,string BaselineHash,int WorkerPid,long WorkerTicks,
        int Http,uint Flags,long ElapsedMs,bool Direct,bool BeforeCompatible,bool AfterCompatible,int StableSamples,
        bool EnableSame,bool ServerSame,bool OverrideSame,bool PacSame);
    internal static bool ValidPrewarm(Prewarm p,string nonce,string sid) =>
        p.Nonce==nonce&&p.Sid==sid&&Hex(p.BaselineHash,64)&&p.WorkerPid>0&&p.WorkerTicks>0&&p.Http==200&&
        p.Flags is 0 or 64&&p.ElapsedMs is >=0 and <=30000&&p.Direct&&p.BeforeCompatible&&p.AfterCompatible&&p.StableSamples==3;
    internal record Arm(string Nonce,string Sid,string BaselineHash,string ChallengeHash,int GuardianPid,long GuardianTicks);
    internal record WorkerLease(string Nonce,string Sid,string BaselineHash,string ChallengeHash,string ExeHash,int Pid,long CreationTicks,bool GuardianChallengeVerified);
    internal record Ack(string Nonce,string BaselineHash,int WorkerPid,long WorkerTicks,bool WorkerChallengeVerified);
    internal record ManagerReady(string Nonce,int MixedPort);
    internal record Enabled(string Nonce,int WorkerPid,long WorkerTicks,bool ExactOwnedRegistry,bool BackupExists);
    internal record Permit(string Nonce,int WorkerPid,long WorkerTicks,bool DirectControlUnchanged,bool RelayReady);
    internal record WorkerFinal(string Nonce,int WorkerPid,long WorkerTicks,bool GuardianChallengeVerified,bool DirectBefore,bool ProxyActual,bool ActualViaProxy,bool AfterDirect,bool BaselineRestored,bool BackupAbsent,bool Normal,bool ManualFieldsExact,int DirectBeforeHttp,int ProxyHttp,int AfterDirectHttp,long DirectBeforeMs,long ProxyMs,long AfterDirectMs);
    internal record GuardianFinal(string Nonce,bool AckSent,bool WorkerChallengeVerified,bool WorkerExited,bool EmergencyKill,bool BaselineRestored,bool BackupAbsent,bool CleanupConfirmed);
    internal record ManagerFinal(string Nonce,bool BaselineDirect,bool DuringDirect,bool AfterDirect,bool ControlUnchanged,bool RelayAuthenticated,bool RelayExactDestination,bool TrafficIncreased,bool CoreStopped,bool MixedClosed,bool FolderAbsent,bool WorkerVerified,bool GuardianVerified,bool CoreCreated,bool MixedAllocated,bool CleanupProven,bool Normal,long RelaySent,long RelayReceived,long CoreUploadDelta,long CoreDownloadDelta);
    internal static bool ValidArm(Arm a,string nonce,string sid,string baseline) => a.Nonce==nonce&&a.Sid==sid&&SameHash(a.BaselineHash,baseline)&&Hex(a.ChallengeHash,64)&&a.GuardianPid>0&&a.GuardianTicks>0;
    internal static bool ValidLease(WorkerLease l,Arm a,string exeHash) => l.Nonce==a.Nonce&&l.Sid==a.Sid&&SameHash(l.BaselineHash,a.BaselineHash)&&Hex(l.ChallengeHash,64)&&SameHash(l.ExeHash,exeHash)&&l.Pid>0&&l.Pid!=a.GuardianPid&&l.CreationTicks>0&&l.GuardianChallengeVerified;
    internal static bool ValidAck(Ack a,WorkerLease l) => a.Nonce==l.Nonce&&SameHash(a.BaselineHash,l.BaselineHash)&&a.WorkerPid==l.Pid&&a.WorkerTicks==l.CreationTicks&&a.WorkerChallengeVerified;
    internal static bool ValidEnabled(Enabled e,WorkerLease l) => e.Nonce==l.Nonce&&e.WorkerPid==l.Pid&&e.WorkerTicks==l.CreationTicks&&e.ExactOwnedRegistry&&e.BackupExists;
    internal static bool ValidPermit(Permit p,WorkerLease l) => p.Nonce==l.Nonce&&p.WorkerPid==l.Pid&&p.WorkerTicks==l.CreationTicks&&p.DirectControlUnchanged&&p.RelayReady;
    internal static bool WorkerGood(WorkerFinal f,WorkerLease l) => f.Nonce==l.Nonce&&f.WorkerPid==l.Pid&&f.WorkerTicks==l.CreationTicks&&
        f.GuardianChallengeVerified&&f.DirectBefore&&f.ProxyActual&&f.ActualViaProxy&&f.AfterDirect&&f.BaselineRestored&&f.BackupAbsent&&f.Normal&&f.ManualFieldsExact&&f.DirectBeforeHttp==200&&f.ProxyHttp==200&&f.AfterDirectHttp==200&&
        f.DirectBeforeMs is >=0 and <=30000&&f.ProxyMs is >=0 and <=30000&&f.AfterDirectMs is >=0 and <=30000;
    internal static bool GuardianGood(GuardianFinal g,string nonce)=>g.Nonce==nonce&&g.AckSent&&g.WorkerChallengeVerified&&g.WorkerExited&&!g.EmergencyKill&&g.BaselineRestored&&g.BackupAbsent&&g.CleanupConfirmed;
    internal static bool ManagerGood(ManagerFinal m,string nonce)=> m.Nonce==nonce&&m.BaselineDirect&&m.DuringDirect&&m.AfterDirect&&m.ControlUnchanged&&m.RelayAuthenticated&&m.RelayExactDestination&&m.TrafficIncreased&&m.CoreStopped&&m.MixedClosed&&m.FolderAbsent&&m.WorkerVerified&&m.GuardianVerified&&m.CoreCreated&&m.MixedAllocated&&m.CleanupProven&&m.Normal&&
        m.RelaySent is >0 and <=1048576&&m.RelayReceived is >0 and <=1048576&&m.CoreUploadDelta==m.RelaySent&&m.CoreDownloadDelta==m.RelayReceived;
    internal static bool PinnedProcessIdentity(int expectedPid,long expectedTicks,string expectedSid,string expectedHash,
        uint pid,long ticks,string sid,string exeHash,bool hasExpectedPath,bool live) =>
        expectedPid>0&&expectedTicks>0&&pid==(uint)expectedPid&&ticks==expectedTicks&&sid==expectedSid&&
        Sid(expectedSid)&&SameHash(expectedHash,exeHash)&&hasExpectedPath&&live;
    internal static readonly JsonSerializerOptions Json = new(){PropertyNamingPolicy=JsonNamingPolicy.CamelCase, UnmappedMemberHandling=JsonUnmappedMemberHandling.Disallow};
    internal static T Parse<T>(ReadOnlyMemory<byte> data) where T:class {
        if(data.Length is <=0 or >MaxReceipt)throw new InvalidDataException("bounded receipt");
        using var doc=JsonDocument.Parse(data,new JsonDocumentOptions{MaxDepth=12});
        static void Check(JsonElement e) {
            if(e.ValueKind==JsonValueKind.Object) {
                var keys=new HashSet<string>(StringComparer.Ordinal);
                foreach(var p in e.EnumerateObject()){if(!keys.Add(p.Name))throw new InvalidDataException("duplicate field");Check(p.Value);}
            }else if(e.ValueKind==JsonValueKind.Array)foreach(var x in e.EnumerateArray())Check(x);
        }
        Check(doc.RootElement);
        if(doc.RootElement.ValueKind==JsonValueKind.Object&&doc.RootElement.EnumerateObject().Any(p=>p.Value.ValueKind is JsonValueKind.Null or JsonValueKind.Object or JsonValueKind.Array))
            throw new InvalidDataException("non-scalar receipt field");
        // Exact field roster as well as exact typed values; missing false
        // cannot be mistaken for a genuine negative or completed cleanup.
        if(doc.RootElement.ValueKind!=JsonValueKind.Object)throw new InvalidDataException("object receipt");
        var expected=typeof(T).GetProperties().Select(p=>JsonNamingPolicy.CamelCase.ConvertName(p.Name)).ToHashSet(StringComparer.Ordinal);
        if(!expected.SetEquals(doc.RootElement.EnumerateObject().Select(p=>p.Name)))throw new InvalidDataException("receipt field roster");
        return JsonSerializer.Deserialize<T>(data.Span,Json)??throw new InvalidDataException("null receipt");
    }
}
