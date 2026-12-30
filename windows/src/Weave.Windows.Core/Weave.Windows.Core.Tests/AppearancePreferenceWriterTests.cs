namespace Weave.Windows.Core.Tests;

public sealed class AppearancePreferenceWriterTests
{
    [Fact]
    public async Task BlockedDurableWriteDoesNotBlockInputAndLatestChoiceWins()
    {
        using var entered = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var dir = Path.Combine(Path.GetTempPath(), "weave-appearance-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        var path = Path.Combine(dir, "appearance.txt");
        var calls = new List<AppearanceSetting>();
        var failures = new List<long>();
        var original = new AppearanceSetting(1, AppearanceMode.Light);
        var final = new AppearanceSetting(5, AppearanceMode.Dark);
        var owner = new AppearancePreferenceWriter(setting =>
        {
            calls.Add(setting);
            if (setting == original)
            {
                entered.Set();
                if (!release.Wait(TimeSpan.FromSeconds(15))) throw new IOException("Test release deadline");
            }
            AtomicFile.WriteAllBytes(path, System.Text.Encoding.UTF8.GetBytes(setting.Serialize()));
        }, failures.Add);
        try
        {
            owner.Request(original);
            Assert.True(entered.Wait(TimeSpan.FromSeconds(10)));
            // Actual first writer is still held. All later UI requests return
            // and replace only the pending value, not the active write.
            var last = await Task.Run(() =>
            {
                owner.Request(new(3, AppearanceMode.System));
                owner.Request(new(2, AppearanceMode.Light));
                return owner.Request(final);
            }).WaitAsync(TimeSpan.FromSeconds(3));
            Assert.True(owner.IsLatest(last));
            var drain = owner.CloseAndDrainAsync();
            Assert.False(drain.IsCompleted);
            Assert.Throws<InvalidOperationException>(() => owner.Request(original));
            release.Set();
            await drain.WaitAsync(TimeSpan.FromSeconds(15));
            Assert.Equal(new[] { original, final }, calls);
            Assert.Empty(failures);
            Assert.Equal(final, AppearanceSetting.Parse(File.ReadAllText(path)));
            Assert.Single(Directory.EnumerateFiles(dir));
        }
        finally
        {
            release.Set();
            await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(15));
            Directory.Delete(dir, true);
        }
    }

    [Fact]
    public async Task SupersededFailureCannotOverwriteOrReportNewerChoice()
    {
        using var entered = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var first = new AppearanceSetting(0, AppearanceMode.Light);
        var next = new AppearanceSetting(0, AppearanceMode.Dark);
        var persisted = new List<AppearanceSetting>();
        var failures = new List<long>();
        var owner = new AppearancePreferenceWriter(setting =>
        {
            if (setting == first)
            {
                entered.Set();
                if (!release.Wait(TimeSpan.FromSeconds(15))) throw new IOException("Test release deadline");
                throw new IOException("Controlled interrupted obsolete write");
            }
            persisted.Add(setting);
        }, failures.Add);
        try
        {
            var old = owner.Request(first);
            Assert.True(entered.Wait(TimeSpan.FromSeconds(10)));
            var latest = owner.Request(next);
            Assert.False(owner.IsLatest(old));
            Assert.True(owner.IsLatest(latest));
            release.Set();
            await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(15));
            Assert.Equal(new[] { next }, persisted);
            Assert.Empty(failures);
        }
        finally { release.Set(); await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(15)); }
    }

    [Fact]
    public async Task CurrentFailureIsReportedAndNextRequestCanWrite()
    {
        var error = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
        var next = new AppearanceSetting(4, AppearanceMode.System);
        var persisted = new List<AppearanceSetting>();
        var owner = new AppearancePreferenceWriter(setting =>
        {
            if (setting != next) throw new UnauthorizedAccessException("Controlled write failure");
            persisted.Add(setting);
        }, revision => error.TrySetResult(revision));
        var first = owner.Request(AppearanceSetting.Default);
        Assert.Equal(first, await error.Task.WaitAsync(TimeSpan.FromSeconds(10)));
        var latest = owner.Request(next);
        await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(10));
        Assert.False(owner.IsLatest(first));
        Assert.True(owner.IsLatest(latest));
        Assert.Equal(new[] { next }, persisted);
    }
}
