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

    [Theory]
    [InlineData(5)]
    [InlineData(32)]
    [InlineData(33)]
    public async Task TransientNativeReplacementFailureRetriesLatest(int code)
    {
        var requested = new AppearanceSetting(0, AppearanceMode.Light);
        var calls = 0;
        var persisted = new List<AppearanceSetting>();
        var failures = new List<long>();
        var owner = new AppearancePreferenceWriter(setting =>
        {
            if (++calls <= 2) throw new IOException("Controlled native replacement failure", unchecked((int)0x80070000) | code);
            persisted.Add(setting);
        }, failures.Add);
        owner.Request(requested);
        await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal(3, calls);
        Assert.Equal(new[] { requested }, persisted);
        Assert.Empty(failures);
    }

    [Fact]
    public async Task PermanentOrExhaustedFailureDoesNotLoseQueueRecovery()
    {
        var requested = new AppearanceSetting(0, AppearanceMode.Light);
        var next = new AppearanceSetting(3, AppearanceMode.Dark);
        var calls = 0;
        var failures = new List<long>();
        var firstFailed = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
        var persisted = new List<AppearanceSetting>();
        var owner = new AppearancePreferenceWriter(setting =>
        {
            if (setting == requested)
            {
                calls++;
                throw new UnauthorizedAccessException("Controlled persistent access denial");
            }
            persisted.Add(setting);
        }, revision => { failures.Add(revision); firstFailed.TrySetResult(revision); });
        var first = owner.Request(requested);
        Assert.Equal(first, await firstFailed.Task.WaitAsync(TimeSpan.FromSeconds(10)));
        var latest = owner.Request(next);
        await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal(6, calls);
        Assert.Equal(new[] { first }, failures);
        Assert.Equal(new[] { next }, persisted);
        Assert.True(owner.IsLatest(latest));
    }

    [Fact]
    public async Task NonTransientFailureIsNotRetried()
    {
        var calls = 0;
        var errors = new List<long>();
        var owner = new AppearancePreferenceWriter(_ =>
        {
            calls++;
            throw new IOException("Controlled disk full", unchecked((int)0x80070070));
        }, errors.Add);
        var revision = owner.Request(AppearanceSetting.Default);
        await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal(1, calls);
        Assert.Equal(new[] { revision }, errors);
    }

    [Fact]
    public async Task SupersededTransientFailureCannotRetryAnObsoleteChoice()
    {
        var first = new AppearanceSetting(0, AppearanceMode.Dark);
        var next = new AppearanceSetting(0, AppearanceMode.Light);
        using var entered = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var calls = new List<AppearanceSetting>();
        var failures = new List<long>();
        var owner = new AppearancePreferenceWriter(setting =>
        {
            calls.Add(setting);
            if (setting == first)
            {
                entered.Set();
                if (!release.Wait(TimeSpan.FromSeconds(10))) throw new IOException("Test release deadline");
                throw new UnauthorizedAccessException("Controlled native access denial");
            }
        }, failures.Add);
        try
        {
            owner.Request(first);
            Assert.True(entered.Wait(TimeSpan.FromSeconds(10)));
            var latest = owner.Request(next);
            release.Set();
            await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(10));
            Assert.Equal(new[] { first, next }, calls);
            Assert.True(owner.IsLatest(latest));
            Assert.Empty(failures);
        }
        finally { release.Set(); await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(10)); }
    }

    [Fact]
    public async Task ActualWindowsReaderSharingDeleteCannotLoseLatestPreference()
    {
        if (!OperatingSystem.IsWindows()) return; // This reproduces Win32 MoveFileEx behavior.
        var dir = Path.Combine(Path.GetTempPath(), "weave-appearance-share-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        var path = Path.Combine(dir, "appearance.txt");
        var original = new AppearanceSetting(0, AppearanceMode.Dark);
        var next = new AppearanceSetting(0, AppearanceMode.Light);
        File.WriteAllText(path, original.Serialize());
        using var held = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
        var faults = new List<int>();
        var releaseFaultCount = 0;
        string? retained = null;
        var attempts = 0;
        var failures = new List<long>();
        var owner = new AppearancePreferenceWriter(setting =>
        {
            Interlocked.Increment(ref attempts);
            try { AtomicFile.WriteAllBytes(path, System.Text.Encoding.UTF8.GetBytes(setting.Serialize())); }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException)
            {
                faults.Add(error.HResult);
                // Keep a real same-share read handle through two actual
                // native replacement failures. Release it synchronously in
                // the callback, not via a scheduled test continuation: a
                // loaded runner can delay that continuation beyond the
                // writer's intentionally bounded retry window.
                if (faults.Count == 2)
                {
                    using (var reader = new StreamReader(held, leaveOpen: true)) retained = reader.ReadToEnd();
                    held.Dispose();
                    releaseFaultCount = faults.Count;
                }
                throw;
            }
        }, failures.Add);
        try
        {
            owner.Request(next);
            await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(10));
            Assert.Equal(2, releaseFaultCount);
            Assert.Equal(original.Serialize(), retained);
            Assert.True(attempts >= 3);
            Assert.All(faults, fault => Assert.Contains(fault, new[]
            {
                unchecked((int)0x80070005), unchecked((int)0x80070020), unchecked((int)0x80070021)
            }));
            Assert.Equal(next, AppearanceSetting.Parse(File.ReadAllText(path)));
            Assert.Empty(failures);
            Assert.Single(Directory.EnumerateFiles(dir));
        }
        finally
        {
            held.Dispose();
            await owner.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(10));
            Directory.Delete(dir, true);
        }
    }
}
