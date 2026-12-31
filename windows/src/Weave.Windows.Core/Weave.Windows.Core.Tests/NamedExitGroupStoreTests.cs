using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class NamedExitGroupStoreTests
{
    // Synthetic reversible transform only; tests atomic custody/validation,
    // not real DPAPI encryption. Product caller must use WindowsDpapiProtector.
    private sealed class FixtureProtector : ISecretProtector
    {
        public bool Reject { get; set; }
        public byte[] Protect(byte[] plain)
        {
            if (Reject) throw new IOException("synthetic write failure");
            return plain.Select(b => (byte)(b ^ 0xA5)).ToArray();
        }
        public byte[] Unprotect(byte[] cipher) => cipher.Select(b => (byte)(b ^ 0xA5)).ToArray();
    }

    [Fact]
    public void EncryptedSeparateStoreRejectsStaleAndCorruptWrites()
    {
        var root=Path.Combine(Path.GetTempPath(),"named-groups-test-"+Guid.NewGuid().ToString("N"));
        try
        {
            var path=Path.Combine(root,"named-exits.bin");
            var protector=new FixtureProtector();
            var store=new NamedExitGroupStore(path,protector);
            var empty=store.Read();
            Assert.Equal("absent",empty.Revision);
            Assert.Empty(empty.Groups);
            var n=NamedExitMember.Node("provider","node");
            var group=new NamedExitGroup(NamedExitGroupGraph.NewId(),"Original group",NamedExitStrategy.Select,[n],n);
            var first=store.Replace(empty.Revision,[group]);
            byte[] original=File.ReadAllBytes(path);
            Assert.DoesNotContain("Original group",Encoding.UTF8.GetString(original));
            var loaded=store.Read();
            Assert.Equal(first.Revision,loaded.Revision);
            Assert.Equal(group.Id,Assert.Single(loaded.Groups).Id);
            Assert.Equal(n,loaded.Groups[0].Selection);
            protector.Reject=true;
            Assert.Throws<IOException>(()=>store.Replace(first.Revision,[group with { Name="new" }]));
            Assert.Equal(original,File.ReadAllBytes(path));
            protector.Reject=false;
            var next=store.Replace(first.Revision,[group with { Name="new" }]);
            Assert.NotEqual(first.Revision,next.Revision);
            Assert.Throws<IOException>(()=>store.Replace(first.Revision,[]));
            Assert.Equal("new",Assert.Single(store.Read().Groups).Name);
            // Missing a required enum cannot become implicit Node on the
            // persisted boundary just because all its other fields look valid.
            var valid=protector.Unprotect(File.ReadAllBytes(path));
            var doc=System.Text.Json.Nodes.JsonNode.Parse(valid)!.AsArray();
            doc[0]!["members"]![0]!.AsObject().Remove("kind");
            File.WriteAllBytes(path,protector.Protect(Encoding.UTF8.GetBytes(doc.ToJsonString())));
            Assert.Throws<InvalidDataException>(()=>store.Read());
            File.WriteAllBytes(path,protector.Protect(Encoding.UTF8.GetBytes("[{ \"id\": \"x\", \"id\": \"y\" }]")));
            byte[] bad=File.ReadAllBytes(path);
            Assert.Throws<InvalidDataException>(()=>store.Read());
            Assert.Throws<InvalidDataException>(()=>store.Replace(next.Revision,[]));
            Assert.Equal(bad,File.ReadAllBytes(path));
        }
        finally { if(Directory.Exists(root)) Directory.Delete(root,true); }
    }
}
