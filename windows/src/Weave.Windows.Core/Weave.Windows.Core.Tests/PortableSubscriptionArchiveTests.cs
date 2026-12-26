using System.IO.Compression;
using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class PortableSubscriptionArchiveTests : IDisposable
{
    private readonly string dir = Path.Combine(Path.GetTempPath(), "weave-archive-adds-" + Guid.NewGuid().ToString("N"));
    private readonly SubscriptionImporter importer = new();
    private sealed class CopyProtector : ISecretProtector
    {
        public int Writes { get; private set; }
        public byte[] Protect(byte[] value) { Writes++; return value.ToArray(); }
        public byte[] Unprotect(byte[] value) => value.ToArray();
    }
    public PortableSubscriptionArchiveTests()=>Directory.CreateDirectory(dir);
    public void Dispose() { importer.Dispose(); Directory.Delete(dir,true); }
    private static string Yaml(string node)=>$"proxies:\n- name: {node}\n  type: http\n  server: 192.0.2.1\n  port: 18080\n";
    private string Zip(params (string Name, string Data)[] entries)
    {
        var path = Path.Combine(dir,Guid.NewGuid().ToString("N")+".zip");
        using var z=ZipFile.Open(path,ZipArchiveMode.Create);
        foreach(var e in entries) { using var s=new StreamWriter(z.CreateEntry(e.Name).Open(),new UTF8Encoding(false)); s.Write(e.Data); }
        return path;
    }
    private IReadOnlyList<ArchivedProvider> Read(string p)=>PortableSubscriptionArchive.Read(p,importer,default);
    [Fact] public void OutOfOrderProvidersReturnInNumberOrderWithStableLocalSources()
    {
        var path=Zip(("subscription-2.yaml",Yaml("B")),("subscription-1.yaml",Yaml("A")));var first=Read(path);
        var copy=Path.Combine(dir,"different-name.zip");File.Copy(path,copy);var renamed=Read(copy);
        Assert.Equal(new[]{"A","B"},first.Select(e=>e.Parsed.Nodes.Single().RawName));
        Assert.Equal(first.Select(e=>e.Parsed.Id),renamed.Select(e=>e.Parsed.Id));
        Assert.All(first,e=>Assert.StartsWith("portable:",e.Parsed.Source));
        Assert.DoesNotContain(dir,first[0].Parsed.Source); Assert.NotEqual(first[0].Parsed.Name,renamed[0].Parsed.Name);
    }
    [Theory] [InlineData("folder/subscription-1.yaml")] [InlineData("subscription-01.yaml")] [InlineData("subscription-2.yaml")]
    [InlineData("settings.json")] [InlineData("../subscription-1.yaml")] [InlineData("subscription-.yaml")]
    public void UnknownEntryNamesAreRejectedWithoutExtraction(string name)
    {
        var path=Zip((name,Yaml("A")));Assert.Throws<InvalidDataException>(()=>Read(path));Assert.Single(Directory.EnumerateFileSystemEntries(dir));
    }
    [Fact] public void DuplicateNumbersAndEmptyArchivesAreRefused()
    {
        Assert.Throws<InvalidDataException>(()=>Read(Zip()));
        Assert.Throws<InvalidDataException>(()=>Read(Zip(("subscription-1.yaml",Yaml("A")),("subscription-1.yaml",Yaml("B")))));
    }
    [Fact] public void TooManyEntriesOrOversizeSingleMemberAreRefused()
    {
        var entries=Enumerable.Range(1,129).Select(i=>($"subscription-{i}.yaml",Yaml("A"))).ToArray();
        Assert.Throws<InvalidDataException>(()=>Read(Zip(entries)));
        Assert.Throws<InvalidDataException>(()=>Read(Zip(("subscription-1.yaml",new string('z',SubscriptionImporter.MaxBytes+1)))));
    }
    [Fact] public void LateInvalidEntryAndExternalProviderDoNotOfferPartialImport()
    {
        var path=Zip(("subscription-1.yaml",Yaml("valid")),("subscription-2.yaml","proxy-providers:\n  external:\n    type: http\n    url: https://example.invalid/nodes\n"));
        Assert.Throws<InvalidDataException>(()=>Read(path));Assert.Single(Directory.EnumerateFileSystemEntries(dir));
    }
    [Fact] public void PreviewAndDuplicateConfirmDoNotWriteOrChangeExistingRecords()
    {
        var items=Read(Zip(("subscription-1.yaml",Yaml("A")),("subscription-2.yaml",Yaml("B")),("subscription-3.yaml",Yaml("B"))));
        var vaultPath=Path.Combine(dir,"vault");var protector=new CopyProtector();var vault=new SubscriptionVault(vaultPath,protector);
        var original=importer.ImportText("keep label","https://example.invalid/original",Yaml("A"));vault.Upsert(original);
        var before=File.ReadAllBytes(vaultPath);var preview=vault.SelectArchiveAdds(items,false,default);
        Assert.Single(preview);Assert.Equal(before,File.ReadAllBytes(vaultPath));Assert.Equal(1,protector.Writes);
        Assert.Single(vault.SelectArchiveAdds(preview,true,default));Assert.Equal(2,protector.Writes);
        var after=File.ReadAllBytes(vaultPath);Assert.Empty(vault.SelectArchiveAdds(items,true,default));Assert.Equal(2,protector.Writes);
        Assert.Equal(after,File.ReadAllBytes(vaultPath));var reopened=new SubscriptionVault(vaultPath,new CopyProtector()).List();
        Assert.Equal(2,reopened.Count);Assert.Equal(original.Id,reopened[0].Id);Assert.Equal(original.Source,reopened[0].Source);Assert.Equal(original.Name,reopened[0].Name);
    }
    [Fact] public void AfterPreviewOnlyApprovedStillMissingItemsCanBeAdded()
    {
        var items=Read(Zip(("subscription-1.yaml",Yaml("A")),("subscription-2.yaml",Yaml("B"))));
        var p=new CopyProtector();var vault=new SubscriptionVault(Path.Combine(dir,"vault"),p);vault.Upsert(items[0].Parsed);
        var approved=vault.SelectArchiveAdds(items,false,default);Assert.Single(approved);vault.Remove(items[0].Parsed.Id);
        vault.Upsert(importer.ImportText("live","https://example.invalid/new",Yaml("B")));int writes=p.Writes;
        Assert.Empty(vault.SelectArchiveAdds(approved,true,default));Assert.Equal(writes,p.Writes);Assert.Equal("live",Assert.Single(vault.List()).Name);
    }
    [Fact] public void CancellationAndUnreadableVaultCannotWrite()
    {
        var items=Read(Zip(("subscription-1.yaml",Yaml("A"))));var p=new CopyProtector();var path=Path.Combine(dir,"vault");
        var v=new SubscriptionVault(path,p);File.WriteAllText(path,"null");var old=File.ReadAllBytes(path);
        Assert.ThrowsAny<OperationCanceledException>(()=>v.SelectArchiveAdds(items,true,new CancellationToken(true)));
        Assert.Throws<JsonException>(()=>v.SelectArchiveAdds(items,true,default));Assert.Equal(old,File.ReadAllBytes(path));Assert.Equal(0,p.Writes);
    }
}
