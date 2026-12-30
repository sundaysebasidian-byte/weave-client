namespace Weave.Windows.Core.Tests;

public sealed class AnonymousClipboardImportTests
{
    private const string Source = "clipboard://manual";
    private sealed class Protector : ISecretProtector
    {
        internal int Reads,Writes;
        internal Action? BeforeRead,BeforeWrite;
        public byte[] Protect(byte[] data){Writes++;BeforeWrite?.Invoke();return data.ToArray();}
        public byte[] Unprotect(byte[] data){Reads++;BeforeRead?.Invoke();return data.ToArray();}
    }
    private sealed class Fixture:IDisposable
    {
        private readonly string _root=Path.Combine(Path.GetTempPath(),"weave-owned-manual-"+Guid.NewGuid().ToString("N"));
        internal string Pathname=>Path.Combine(_root,"vault");
        internal readonly Protector Protector=new();
        internal readonly SubscriptionVault Vault;
        internal readonly SubscriptionImporter Importer=new();
        internal Fixture()=>Vault=new(Pathname,Protector);
        internal SubscriptionRecord Parse(string marker,string name="",string source=Source)=>Importer.ImportText(name,source,Payload(marker));
        internal byte[] Bytes()=>File.ReadAllBytes(Pathname);
        internal SubscriptionVault Reopen()=>new(Pathname,Protector);
        public void Dispose(){Importer.Dispose();if(Directory.Exists(_root))Directory.Delete(_root,true);}
    }
    private static string Payload(string marker)=>$"proxies: [{{name: same, type: http, server: {marker}.invalid, port: 443}}]";

    [Theory]
    [InlineData("",Source,true)]
    [InlineData("   ",Source,true)]
    [InlineData("Chosen",Source,false)]
    [InlineData("", "https://example.invalid/sub",false)]
    [InlineData("", "clipboard://other",false)]
    [InlineData("", "clipboard://manual/fake",false)]
    [InlineData("", "clipboard://manual/00000000000000000000000000000001",false)]
    public void OnlyExplicitUnnamedGenericManualAddIsIndependent(string name,string source,bool value)
        =>Assert.Equal(value,AnonymousClipboardImport.IsIndependent(name,source));

    [Fact]
    public void NewSourceAndNameUseOnlyOpaqueIdentityAndAvailableLabel()
    {
        using var f=new Fixture();var parsed=f.Parse("synthetic");var id=Guid.Parse("abcdabcd-1234-1234-1234-123456789abc");
        var old=AnonymousClipboardImport.WithFreshIdentity(parsed,id,"Independent");
        Assert.Equal("abcdabcd123412341234123456789abc",old.Id);
        Assert.Equal(Source+"/"+old.Id,old.Source);Assert.True(AnonymousClipboardImport.IsManualSource(old.Source));
        Assert.False(AnonymousClipboardImport.IsManualSource(Source+"/ABCDABCD123412341234123456789ABC"));
        Assert.False(AnonymousClipboardImport.IsManualSource(Source+"/"+id+"-extra"));
        Assert.Equal(parsed.ProviderYaml,old.ProviderYaml);Assert.NotSame(parsed.Nodes,old.Nodes);
        Assert.Equal("Independent 3",AnonymousClipboardImport.NextDisplayName("Independent",[old,
            AnonymousClipboardImport.WithFreshIdentity(parsed,Guid.NewGuid(),"Independent 2")]));
        Assert.Equal("Independent 2",AnonymousClipboardImport.NextDisplayName("Independent",[old,
            AnonymousClipboardImport.WithFreshIdentity(parsed,Guid.NewGuid(),"Independent 3")]));
    }

    [Fact]
    public void DifferentAnonymousProvidersAreAddedRetainOldRouteIdentityAndNames()
    {
        using var f=new Fixture();
        var a=f.Vault.AddAnonymousClipboard(f.Parse("first"),default).Record;
        var before=a.ProviderYaml;var firstId=a.Id;var firstNode=a.Nodes.Single().Id;
        var b=f.Vault.AddAnonymousClipboard(f.Parse("second"),default).Record;
        Assert.NotEqual(a.Id,b.Id);Assert.NotEqual(a.Source,b.Source);Assert.NotEqual(a.Name,b.Name);
        Assert.Equal(a.Name+" 2",b.Name);
        var rows=f.Reopen().List();Assert.Equal(2,rows.Count);
        var old=rows.Single(x=>x.Id==firstId);Assert.Equal(before,old.ProviderYaml);Assert.Equal(firstNode,old.Nodes.Single().Id);
        var route=new WindowsAppRoute{ProcessName="fixture.exe",DisplayName="Fixture",Target=RouteTarget.Fixed(firstId,firstNode)};
        var compiled=ProcessRuleCompiler.Compile([route],rows.ToDictionary(x=>x.Id));
        Assert.Contains($"node-{firstId}-{firstNode}",Assert.Single(compiled));
        Assert.Equal(2,f.Protector.Writes);
    }

    [Fact]
    public void ExactNormalizedRepeatAcknowledgesLegacyOriginalWithoutWritingOrRetiringUndo()
    {
        using var f=new Fixture();
        var old=f.Parse("first","Legacy name");var prior=f.Parse("before","Legacy name");
        f.Vault.Upsert(prior);f.Vault.ReplaceReviewed(prior,old);
        var bytes=f.Bytes();var writes=f.Protector.Writes;
        var packed=Convert.ToBase64String(System.Text.Encoding.UTF8.GetBytes(Payload("first")));
        var parsed=f.Importer.ImportText("",Source,packed);
        Assert.Equal(old.ProviderYaml,parsed.ProviderYaml);
        var result=f.Vault.AddAnonymousClipboard(parsed,default);
        Assert.False(result.Added);Assert.Equal(old.Id,result.Record.Id);Assert.Equal(old.Name,result.Record.Name);
        Assert.Equal(old.UpdatedAt,result.Record.UpdatedAt);Assert.Equal(bytes,f.Bytes());Assert.Equal(writes,f.Protector.Writes);
        Assert.Equal(old.Id,f.Vault.UndoableId);
    }

    [Fact]
    public void SameNormalizedDataFromCurrentOpaqueSourceIsNotASecondWrite()
    {
        using var f=new Fixture();var a=f.Vault.AddAnonymousClipboard(f.Parse("a"),default).Record;
        var bytes=f.Bytes();var writes=f.Protector.Writes;
        var b=f.Reopen().AddAnonymousClipboard(f.Parse("a"),default);
        Assert.False(b.Added);Assert.Equal(a.Id,b.Record.Id);Assert.Equal(a.Source,b.Record.Source);
        Assert.Equal(bytes,f.Bytes());Assert.Equal(writes,f.Protector.Writes);
    }

    [Fact]
    public void PersistedRemoteOrFileSourcesAreNeverConsumedAsAnonymousDuplicate()
    {
        using var f=new Fixture();var remote=f.Parse("same","remote","https://example.invalid/sub");var file=f.Parse("same","file","file://synthetic");
        f.Vault.Merge([remote,file]);var commit=f.Vault.AddAnonymousClipboard(f.Parse("same"),default);
        Assert.True(commit.Added);Assert.Equal(3,f.Vault.List().Count);
        Assert.Contains(f.Vault.List(),x=>x.Id==remote.Id);Assert.Contains(f.Vault.List(),x=>x.Id==file.Id);
    }

    [Fact]
    public void AmbiguousExistingMatchesDoNotPickOrRewriteAnyRecord()
    {
        using var f=new Fixture();var parsed=f.Parse("same");var a=AnonymousClipboardImport.WithFreshIdentity(parsed,Guid.NewGuid(),"One");
        var b=AnonymousClipboardImport.WithFreshIdentity(parsed,Guid.NewGuid(),"Two");f.Vault.Merge([a,b]);var bytes=f.Bytes();var writes=f.Protector.Writes;
        Assert.Throws<InvalidOperationException>(()=>f.Vault.AddAnonymousClipboard(parsed,default));
        Assert.Equal(bytes,f.Bytes());Assert.Equal(writes,f.Protector.Writes);
    }

    [Fact]
    public void MismatchedNodeMetadataNeverPretendsToBeExactRepeat()
    {
        using var f=new Fixture();var stale=f.Parse("same","legacy");stale.Nodes.Clear();f.Vault.Upsert(stale);
        var result=f.Vault.AddAnonymousClipboard(f.Parse("same"),default);
        Assert.True(result.Added);Assert.Equal(2,f.Vault.List().Count);
        Assert.Empty(f.Vault.List().Single(x=>x.Id==stale.Id).Nodes);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void CancellationBeforeWriteRetainsOriginalBytes(bool duringRead)
    {
        using var f=new Fixture();using var c=new CancellationTokenSource();
        f.Vault.Upsert(f.Parse("old","legacy"));var bytes=f.Bytes();var writes=f.Protector.Writes;
        if(duringRead)f.Protector.BeforeRead=c.Cancel;else c.Cancel();
        Assert.ThrowsAny<OperationCanceledException>(()=>f.Vault.AddAnonymousClipboard(f.Parse("new"),c.Token));
        Assert.Equal(bytes,f.Bytes());Assert.Equal(writes,f.Protector.Writes);
    }

    [Fact]
    public void CancellationDuringAtomicProtectionAcknowledgesNewProfile()
    {
        using var f=new Fixture();using var c=new CancellationTokenSource();f.Vault.Upsert(f.Parse("old","legacy"));
        f.Protector.BeforeWrite=c.Cancel;var ack=f.Vault.AddAnonymousClipboard(f.Parse("new"),c.Token);
        Assert.True(c.IsCancellationRequested);Assert.True(ack.Added);
        Assert.Contains(f.Reopen().List(),x=>x.Id==ack.Record.Id);
    }

    [Fact]
    public void ProtectionFailureLeavesPriorBytesAndUndoUnchanged()
    {
        using var f=new Fixture();var a=f.Parse("a","named");var b=f.Parse("b","named");f.Vault.Upsert(a);f.Vault.ReplaceReviewed(a,b);
        var bytes=f.Bytes();f.Protector.BeforeWrite=()=>throw new IOException("fixture");
        Assert.Throws<IOException>(()=>f.Vault.AddAnonymousClipboard(f.Parse("other"),default));
        Assert.Equal(bytes,f.Bytes());Assert.Equal(a.Id,f.Vault.UndoableId);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task SameVaultConcurrentAnonymousAddsAreSerializedAndNeverOverwrite(bool same)
    {
        using var f=new Fixture();var a=f.Parse("a");var b=f.Parse(same?"a":"b");
        var result=await Task.WhenAll(Task.Run(()=>f.Vault.AddAnonymousClipboard(a,default)),Task.Run(()=>f.Vault.AddAnonymousClipboard(b,default)));
        Assert.Equal(same?1:2,f.Reopen().List().Count);Assert.Equal(same?1:2,result.Count(x=>x.Added));
        Assert.Equal(same?1:2,f.Protector.Writes);Assert.Equal(same?1:2,result.Select(x=>x.Record.Id).Distinct().Count());
    }

    [Fact]
    public void RejectNonManualSourceRatherThanGrantNewClipboardIdentity()
    {
        using var f=new Fixture();
        Assert.Throws<InvalidDataException>(()=>f.Vault.AddAnonymousClipboard(f.Parse("a","a","https://example.invalid/sub"),default));
        Assert.False(File.Exists(f.Pathname));
    }
}
