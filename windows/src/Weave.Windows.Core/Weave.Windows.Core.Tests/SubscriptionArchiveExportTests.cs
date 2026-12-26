using System.Collections;
using System.IO.Compression;
using System.Text;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionArchiveExportTests : IDisposable
{
    private readonly string dir = Path.Combine(Path.GetTempPath(), "weave-export-fixture-" + Guid.NewGuid().ToString("N"));
    private string Target => Path.Combine(dir, "prior.zip");
    public SubscriptionArchiveExportTests() => Directory.CreateDirectory(dir);
    public void Dispose() => Directory.Delete(dir, recursive: true);

    private byte[] Previous()
    {
        using (var z = ZipFile.Open(Target, ZipArchiveMode.Create))
        using (var w = new StreamWriter(z.CreateEntry("prior.yaml").Open())) w.Write("prior");
        return File.ReadAllBytes(Target);
    }

    [Theory] [InlineData(false)] [InlineData(true)]
    public void FinalizedAllEntriesReplaceOrCreate(bool existing)
    {
        if (existing) Previous();
        string[] texts = ["# Zürich\r\n中文", new string('a', 8191) + "🌲" + new string('b', 8200), "\uFEFFreal-leading-bom", ""];
        SubscriptionArchiveExport.Write(Target, texts, default);
        using var zip = ZipFile.OpenRead(Target);
        Assert.Equal(texts.Length, zip.Entries.Count);
        for (int i = 0; i < texts.Length; i++)
        {
            Assert.Equal($"subscription-{i+1}.yaml", zip.Entries[i].FullName);
            using var reader = new StreamReader(zip.Entries[i].Open(), new UTF8Encoding(false, true), detectEncodingFromByteOrderMarks:false);
            Assert.Equal(texts[i], reader.ReadToEnd());
        }
        Assert.Empty(Directory.GetFiles(dir, "*.pending"));
    }

    [Theory] [InlineData(false)] [InlineData(true)]
    public void FailureAfterFirstEntryLeavesDestinationExactlyAsItWas(bool existing)
    {
        var prior = existing ? Previous() : null;
        var bad = new Values(i => i == 1 ? throw new IOException("fixture read failed") : "first", 2);
        Assert.Throws<IOException>(() => SubscriptionArchiveExport.Write(Target, bad, default));
        if (prior is null) Assert.False(File.Exists(Target)); else Assert.Equal(prior, File.ReadAllBytes(Target));
        Assert.Empty(Directory.GetFiles(dir, "*.pending"));
    }

    [Theory] [InlineData(false)] [InlineData(true)]
    public void CancelBetweenEntriesPreservesPriorAndCleansOnlyItsOwnFile(bool existing)
    {
        using var c = new CancellationTokenSource();
        var prior = existing ? Previous() : null;
        var unrelated = Path.Combine(dir,"someone-else.pending"); File.WriteAllText(unrelated, "retain");
        var contents = new Values(i => { if (i == 1) c.Cancel(); return "payload"; }, 3);
        Assert.ThrowsAny<OperationCanceledException>(() => SubscriptionArchiveExport.Write(Target, contents, c.Token));
        if (prior is null) Assert.False(File.Exists(Target)); else Assert.Equal(prior, File.ReadAllBytes(Target));
        Assert.Equal([unrelated], Directory.GetFiles(dir, "*.pending")); Assert.Equal("retain", File.ReadAllText(unrelated));
    }

    [Fact] public void FailedReadbackNeverPublishesStagedContent()
    {
        var prior=Previous();int reads=0;
        var changes=new Values(_ => ++reads == 1 ? "first value" : "new expectation", 1);
        Assert.Throws<InvalidDataException>(() => SubscriptionArchiveExport.Write(Target, changes, default));
        Assert.Equal(prior, File.ReadAllBytes(Target)); Assert.Empty(Directory.GetFiles(dir, "*.pending"));
    }

    [Fact] public void CancellationDuringReadbackDoesNotPublish()
    {
        var prior = Previous(); using var c = new CancellationTokenSource(); int reads = 0;
        var test = new Values(_ => {if (++reads == 2) c.Cancel(); return "contents";},1);
        Assert.ThrowsAny<OperationCanceledException>(() => SubscriptionArchiveExport.Write(Target, test, c.Token));
        Assert.Equal(prior, File.ReadAllBytes(Target)); Assert.Empty(Directory.GetFiles(dir, "*.pending"));
    }

    [Fact] public void EmptySelectionNeverTruncatesAnExistingArchive()
    {
        var prior = Previous();
        Assert.Throws<ArgumentException>(() => SubscriptionArchiveExport.Write(Target, Array.Empty<string>(), default));
        Assert.Equal(prior, File.ReadAllBytes(Target)); Assert.Empty(Directory.GetFiles(dir, "*.pending"));
    }

    private sealed class Values(Func<int,string> value, int count) : IReadOnlyList<string>
    {
        public int Count => count;
        public string this[int i] => value(i);
        public IEnumerator<string> GetEnumerator() => Enumerable.Range(0, count).Select(value).GetEnumerator();
        IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
    }
}
