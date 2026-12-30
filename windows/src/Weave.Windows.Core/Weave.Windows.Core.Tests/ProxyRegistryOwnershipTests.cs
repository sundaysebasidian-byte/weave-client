using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class ProxyRegistryOwnershipTests
{
    private const string Owned = "127.0.0.1:8800";
    private const string OwnedBypass = "<local>;localhost";
    private static readonly ProxyRegistryBackup Original = new(0,"prior:8888","prior-bypass",Owned);

    // Live-read replacement. Model another proxy client taking ownership
    // while our ordered restoration callbacks are executing.
    [Theory]
    [InlineData("enabled")]
    [InlineData("bypass")]
    public void ObservedNewOwnerDuringResumeNeverOverwritten(string handoff)
    {
        int? enabled=1; string? server=Owned,bypass=OwnedBypass;
        void OtherClient(){enabled=1;server="other:9090";bypass="other-bypass";}
        ProxyRegistryRecovery.ApplyCurrent(Original,()=>Snapshot(enabled,server,bypass),OwnedBypass,
            value=>{enabled=value;if(handoff=="enabled")OtherClient();},
            value=>{bypass=value;if(handoff=="bypass")OtherClient();},
            value=>server=value);
        Assert.Equal("other:9090",server);
        Assert.Equal("other-bypass",bypass);
        Assert.Equal(1,enabled);
    }

    private static ProxyRegistrySnapshot Snapshot(int? enabled,string? server,string? bypass) =>
        new(enabled is { } e?ProxyRegistryField.DWord(e):ProxyRegistryField.Missing,
            server is { } x?ProxyRegistryField.String(x):ProxyRegistryField.Missing,
            bypass is { } y?ProxyRegistryField.String(y):ProxyRegistryField.Missing);

    // Windows default RegistryKey.GetValue expands REG_EXPAND_SZ. The old
    // platform projection passed only the resulting string to actual helper.
    [Fact]
    public void ExpandableForeignServerThatReadsLikeOwnedIsNotOwnership()
    {
        int writes=0;
        var foreign=ProxyRegistryRead.Field(()=>true,()=>ProxyRegistryRawKind.ExpandString,
            ()=>throw new Exception("must never read expanded ownership projection"));
        ProxyRegistryRecovery.ApplyCurrent(Original,()=>new(ProxyRegistryField.DWord(1),foreign,ProxyRegistryField.String(OwnedBypass)),OwnedBypass,
            _=>writes++,_=>writes++,_=>writes++);
        Assert.Equal(0,writes);
    }

    [Theory]
    [InlineData(null,null,null)]
    [InlineData(0,"","")]
    [InlineData(1,"prior:7777","literal %PATH%")]
    [InlineData(-1,"http=prior:80;https=prior:443","<local>")]
    public void StandardExactRawBaselineRoundTripsOldFourFieldEncryptedBackupPayload(int? enabled,string? server,string? bypass)
    {
        var captured=ProxyRegistryRecovery.CaptureForEnable(Snapshot(enabled,server,bypass),Owned);
        Assert.Equal(new ProxyRegistryBackup(enabled,server,bypass,Owned),captured);
        var oldShape=JsonSerializer.SerializeToUtf8Bytes(captured);
        Assert.Equal(captured,ProxyRegistryRecovery.ParseBackup(oldShape));
        using var doc=JsonDocument.Parse(oldShape);
        Assert.Equal(new[]{"Bypass","Enabled","OwnedServer","Server"},doc.RootElement.EnumerateObject().Select(p=>p.Name).Order(StringComparer.Ordinal).ToArray());
    }

    [Theory]
    [InlineData("enabled")]
    [InlineData("server")]
    [InlineData("bypass")]
    [InlineData("wrong-type-enabled")]
    [InlineData("wrong-type-server")]
    [InlineData("wrong-type-bypass")]
    public void CannotPrepareNewWriteWhenAnyOriginalFieldCannotBeLosslesslyBackedUp(string defect)
    {
        var current=Snapshot(1,"prior:80","prior-bypass");
        current=defect switch
        {
            "enabled"=>current with {Enabled=ProxyRegistryField.Unsupported},
            "server"=>current with {Server=ProxyRegistryField.Unsupported},
            "bypass"=>current with {Bypass=ProxyRegistryField.Unsupported},
            "wrong-type-enabled"=>current with {Enabled=ProxyRegistryField.String("1")},
            "wrong-type-server"=>current with {Server=ProxyRegistryField.DWord(5)},
            _=>current with {Bypass=ProxyRegistryField.DWord(6)}
        };
        var error=Assert.Throws<InvalidOperationException>(()=>ProxyRegistryRecovery.CaptureForEnable(current,Owned));
        Assert.Contains("W-P03",error.Message);
        Assert.DoesNotContain("prior:80",error.Message);
    }

    [Theory]
    [InlineData((int)ProxyRegistryRawKind.ExpandString)]
    [InlineData((int)ProxyRegistryRawKind.Binary)]
    [InlineData((int)ProxyRegistryRawKind.MultiString)]
    [InlineData((int)ProxyRegistryRawKind.QWord)]
    [InlineData((int)ProxyRegistryRawKind.Unknown)]
    [InlineData((int)ProxyRegistryRawKind.None)]
    public void UnsupportedPresentKindsNeverReadRawOrBecomeMissing(int kind)
    {
        var read=ProxyRegistryRead.Field(()=>true,()=>(ProxyRegistryRawKind)kind,()=>throw new Exception("must not project unsupported raw kind"));
        Assert.Equal(ProxyRegistryField.Unsupported,read);
        Assert.NotEqual(ProxyRegistryField.Missing,read);
    }

    [Fact]
    public void PortableKindCodesExactlyMatchActualPinnedDotnetRegistryEnumMetadata()
    {
        // Reflection over enum constants only; never invokes Windows registry APIs.
        var actual=Type.GetType("Microsoft.Win32.RegistryValueKind, Microsoft.Win32.Registry",throwOnError:true)!;
        foreach(var kind in Enum.GetValues<ProxyRegistryRawKind>())
            Assert.Equal((int)kind,Convert.ToInt32(Enum.Parse(actual,kind.ToString())));
    }

    [Fact]
    public void StableMissingAndStandardValuesReadExactlyWithoutProjection()
    {
        Assert.Equal(ProxyRegistryField.Missing,ProxyRegistryRead.Field(()=>false,()=>throw new Exception(),()=>throw new Exception()));
        Assert.Equal(ProxyRegistryField.DWord(0),ProxyRegistryRead.Field(()=>true,()=>ProxyRegistryRawKind.DWord,()=>0));
        Assert.Equal(ProxyRegistryField.String(""),ProxyRegistryRead.Field(()=>true,()=>ProxyRegistryRawKind.String,()=>""));
        Assert.Equal(ProxyRegistryField.String("%PATH%"),ProxyRegistryRead.Field(()=>true,()=>ProxyRegistryRawKind.String,()=>"%PATH%"));
    }

    [Theory]
    [InlineData("disappeared-value")]
    [InlineData("wrong-raw-type")]
    [InlineData("kind-change")]
    [InlineData("newly-created")]
    [InlineData("unsupported-kind-change")]
    public void ObservedUncertainReadStopsRatherThanMisrepresentingMissingOrOwned(string defect)
    {
        var calls=0;
        Func<bool> exists=defect=="newly-created"?()=>++calls>1:()=>true;
        Func<ProxyRegistryRawKind> kind=defect switch
        {
            "kind-change"=>()=>++calls==1?ProxyRegistryRawKind.String:ProxyRegistryRawKind.ExpandString,
            "unsupported-kind-change"=>()=>++calls==1?ProxyRegistryRawKind.ExpandString:ProxyRegistryRawKind.Binary,
            _=>()=>ProxyRegistryRawKind.String
        };
        Func<object?> raw=defect switch {"wrong-raw-type"=>()=>1,"disappeared-value"=>()=>null,_=>()=>Owned};
        Assert.Throws<IOException>(()=>ProxyRegistryRead.Field(exists,kind,raw));
    }

    [Fact]
    public void OrderedRestoreReadsCurrentBeforeEveryWriteAndRestoresMissingExactly()
    {
        int? enabled=1;string? server=Owned,bypass=OwnedBypass;
        int reads=0;var calls=new List<string>();
        var original=new ProxyRegistryBackup(null,null,null,Owned);
        ProxyRegistryRecovery.ApplyCurrent(original,()=>{reads++;return Snapshot(enabled,server,bypass);},OwnedBypass,
            value=>{calls.Add("enable");enabled=value;},
            value=>{calls.Add("bypass");bypass=value;},
            value=>{calls.Add("server");server=value;});
        Assert.Equal(new[]{"enable","bypass","server"},calls);
        Assert.Equal(3,reads);Assert.Null(enabled);Assert.Null(bypass);Assert.Null(server);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void IndependentCurrentEnableOrBypassEditIsNeverOverwritten(bool unsupported)
    {
        var current=new ProxyRegistrySnapshot(unsupported?ProxyRegistryField.Unsupported:ProxyRegistryField.DWord(0),
            ProxyRegistryField.String(Owned),
            unsupported?ProxyRegistryField.Unsupported:ProxyRegistryField.String("other-bypass"));
        var original=new ProxyRegistryBackup(1,"original:42","original-bypass",Owned);
        int writes=0;
        ProxyRegistryRecovery.ApplyCurrent(original,()=>current,OwnedBypass,
            _=>Assert.Fail("enable was changed independently"),_=>Assert.Fail("bypass was changed independently"),
            value=>{writes++;Assert.Equal("original:42",value);});
        Assert.Equal(1,writes);
    }

    [Fact]
    public void FreshReadFailureAfterFirstWriteLeavesSentinelAndCanRetry()
    {
        int? enabled=1;string? server=Owned,bypass=OwnedBypass;int reads=0;
        Assert.Throws<IOException>(()=>ProxyRegistryRecovery.ApplyCurrent(Original,()=>{
            if(++reads==2)throw new IOException("unverified read");
            return Snapshot(enabled,server,bypass);
        },OwnedBypass,value=>enabled=value,value=>bypass=value,value=>server=value));
        Assert.Equal(0,enabled);Assert.Equal(Owned,server);
        bypass="other-bypass";
        ProxyRegistryRecovery.ApplyCurrent(Original,()=>Snapshot(enabled,server,bypass),OwnedBypass,
            _=>Assert.Fail("already restored"),_=>Assert.Fail("new bypass"),value=>server=value);
        Assert.Equal(Original.Server,server);Assert.Equal("other-bypass",bypass);
    }

    [Fact]
    public void FailedRestoreCallbackDoesNotRetireServerSentinel()
    {
        int? enabled=1;string? server=Owned,bypass=OwnedBypass;
        Assert.Throws<IOException>(()=>ProxyRegistryRecovery.ApplyCurrent(Original,()=>Snapshot(enabled,server,bypass),
            OwnedBypass,value=>enabled=value,_=>throw new IOException("restore interrupted"),value=>server=value));
        Assert.Equal(Owned,server);Assert.Equal(0,enabled);Assert.Equal(OwnedBypass,bypass);
    }

    [Theory]
    [InlineData("other:9090")]
    [InlineData("127.0.0.1:08800")]
    [InlineData("127.0.0.1:8800 ")]
    [InlineData("localhost:8800")]
    [InlineData("")]
    [InlineData(null)]
    public void DifferentOrAbsentRawServerNeverAuthorizesRestoration(string? foreign)
    {
        int reads=0;
        ProxyRegistryRecovery.ApplyCurrent(Original,()=>{reads++;return Snapshot(1,foreign,OwnedBypass);},OwnedBypass,
            _=>Assert.Fail("not owned"),_=>Assert.Fail("not owned"),_=>Assert.Fail("not owned"));
        Assert.Equal(1,reads);
    }

    [Theory]
    [InlineData("127.0.0.1:1",true)]
    [InlineData("127.0.0.1:65535",true)]
    [InlineData("127.0.0.1:0",false)]
    [InlineData("127.0.0.1:65536",false)]
    [InlineData("127.0.0.1:08800",false)]
    [InlineData("127.0.0.1:+8800",false)]
    [InlineData("127.0.0.1: 8800",false)]
    [InlineData("localhost:8800",false)]
    [InlineData("http://127.0.0.1:8800",false)]
    [InlineData("127.0.0.1:8800;other",false)]
    [InlineData(null,false)]
    public void BackupOwnershipRequiresTheCanonicalGeneratedLoopbackSentinel(string? value,bool wanted)
    {
        Assert.Equal(wanted,ProxyRegistryRecovery.IsOwnedServer(value));
    }

    [Theory]
    [InlineData("missing-owner","""{"Enabled":0,"Server":"prior","Bypass":null}""")]
    [InlineData("missing-enabled","""{"Server":"prior","Bypass":null,"OwnedServer":"127.0.0.1:8800"}""")]
    [InlineData("missing-server","""{"Enabled":0,"Bypass":null,"OwnedServer":"127.0.0.1:8800"}""")]
    [InlineData("missing-bypass","""{"Enabled":0,"Server":"prior","OwnedServer":"127.0.0.1:8800"}""")]
    [InlineData("duplicate-owner","""{"Enabled":0,"Server":"prior","Bypass":null,"OwnedServer":"127.0.0.1:8800","OwnedServer":"other"}""")]
    [InlineData("null-owner","""{"Enabled":0,"Server":"prior","Bypass":null,"OwnedServer":null}""")]
    [InlineData("noncanonical-owner","""{"Enabled":0,"Server":"prior","Bypass":null,"OwnedServer":"localhost:8800"}""")]
    [InlineData("extra-property","""{"Enabled":0,"Server":"prior","Bypass":null,"OwnedServer":"127.0.0.1:8800","Other":1}""")]
    [InlineData("wrong-enabled-kind","""{"Enabled":true,"Server":"prior","Bypass":null,"OwnedServer":"127.0.0.1:8800"}""")]
    [InlineData("wrong-server-kind","""{"Enabled":0,"Server":[],"Bypass":null,"OwnedServer":"127.0.0.1:8800"}""")]
    [InlineData("null-record","null")]
    [InlineData("malformed-json","{")]
    public void MalformedOrAmbiguousRecoveryPayloadDoesNotBecomeAnAbsentPriorValue(string caseName,string json)
    {
        Assert.NotEmpty(caseName);
        Assert.Throws<InvalidDataException>(()=>ProxyRegistryRecovery.ParseBackup(Encoding.UTF8.GetBytes(json)));
    }
}
