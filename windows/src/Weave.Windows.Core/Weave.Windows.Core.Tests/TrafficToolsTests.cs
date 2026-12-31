using System.Net;
using System.Text;

namespace Weave.Windows.Core.Tests;

public sealed class TrafficToolsTests
{
    private static readonly DateOnly Monday = new(2026, 12, 28);

    [Fact]
    public void ADayAddsUpEverySessionOnce()
    {
        var diary = new TrafficDiary();
        var (first, second) = (new object(), new object());
        Assert.True(diary.Observe(first, new(100, 10), Monday));
        Assert.False(diary.Observe(first, new(100, 10), Monday));
        diary.Observe(first, new(150, 20), Monday.AddDays(1)); // over midnight
        diary.Observe(second, new(5, 1), Monday.AddDays(1));
        diary.Observe(second, new(3, 1), Monday.AddDays(1)); // the core restarted
        Assert.Equal([new(58, 12), new(100, 10)], diary.NewestFirst.Select(day => day.Value));
        Assert.Equal(new TrafficDiary.Amount(158, 22), diary.Since(Monday));

        var read = new TrafficDiary();
        read.Read(diary.Write());
        Assert.Equal(diary.NewestFirst, read.NewestFirst);
        read.Read(Encoding.UTF8.GetBytes("{\"2026-12-28\":[1],\"x\":[1,2],\"2026-12-29\":[-1,2],\"2026-12-30\":[3,4]}"));
        Assert.Equal(new TrafficDiary.Amount(3, 4), read.NewestFirst.Single().Value);
        read.Read("nope"u8.ToArray());
        Assert.True(read.IsEmpty);
    }

    [Fact]
    public void KeepsAYear()
    {
        var diary = new TrafficDiary();
        for (var day = 0; day < 400; day++) diary.Observe(new object(), new(1, 0), Monday.AddDays(day));
        Assert.Equal(TrafficDiary.MaxDays, diary.NewestFirst.Count());
        Assert.Equal(Monday.AddDays(399), diary.NewestFirst.First().Key);
    }

    [Fact]
    public void RetentionAndOptOutDoNotRecountDisabledTrafficOrExposeTargets()
    {
        var diary = new TrafficDiary(); var owner = new object();
        diary.Observe(owner, new(100,10), Monday);
        diary.Observe(owner, new(110,11), Monday.AddDays(30));
        Assert.True(diary.ConfigureRetention(7, Monday.AddDays(30)));
        Assert.Equal(new TrafficDiary.Amount(10,1),diary.NewestFirst.Single().Value);
        Assert.True(diary.ConfigureRetention(0,Monday.AddDays(30)));
        Assert.False(diary.Observe(owner,new(1000,100),Monday.AddDays(30)));
        Assert.True(diary.IsEmpty);
        diary.ConfigureRetention(30,Monday.AddDays(31));
        Assert.False(diary.Observe(owner,new(2000,200),Monday.AddDays(31)));
        Assert.True(diary.Observe(owner,new(2005,201),Monday.AddDays(31)));
        Assert.Equal("date,download_bytes,upload_bytes\r\n2027-01-28,5,1\r\n",diary.Csv());
        Assert.Equal(366,TrafficDiary.ParseRetention("bogus"));
        Assert.Equal(0,TrafficDiary.ParseRetention("0"));
        Assert.Throws<ArgumentOutOfRangeException>(()=>diary.ConfigureRetention(-1,Monday));
    }

    [Fact]
    public void InvalidHugeAndOverflowedLocalTotalsCannotWrapOrGrowUnbounded()
    {
        var diary=new TrafficDiary();
        diary.Observe(new object(),new(long.MaxValue, long.MaxValue),Monday);
        diary.Observe(new object(),new(10,10),Monday);
        Assert.Equal(long.MaxValue,diary.Since(Monday).Total);
        Assert.Equal(new TrafficDiary.Amount(long.MaxValue,long.MaxValue),diary.NewestFirst.Single().Value);
        Assert.False(diary.Observe(new object(),new(-1,0),Monday));
        diary.Read(new byte[TrafficDiary.MaxFileBytes+1]); Assert.True(diary.IsEmpty);
        var old=new TrafficDiary();
        for (int i=0;i<500;i++) old.Observe(new object(),new(1,2),Monday.AddDays(i));
        diary.Read(old.Write()); Assert.Equal(TrafficDiary.MaxDays,diary.NewestFirst.Count());
    }

    /// <summary>A line that carries <paramref name="bytesPerSecond"/> on a clock that moves with the bytes.</summary>
    private sealed class Line(double bytesPerSecond) : TimeProvider
    {
        private long _ticks = 1;
        public override long GetTimestamp() => Interlocked.Read(ref _ticks);
        public override long TimestampFrequency => 10_000_000;
        internal void Carry(int bytes) => Interlocked.Add(ref _ticks, (long)(bytes / bytesPerSecond * TimestampFrequency));
    }

    private sealed class Body(Line line, long length) : Stream
    {
        private long _left = length;
        public override int Read(byte[] buffer, int offset, int count) { var part = (int)Math.Min(count, _left); _left -= part; line.Carry(part); return part; }
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default) { var part = (int)Math.Min(buffer.Length, _left); _left -= part; line.Carry(part); return new(part); }
        public override void Write(byte[] buffer, int offset, int count) => line.Carry(count);
        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => true;
        public override long Length => length;
        public override long Position { get => 0; set { } }
        public override void Flush() { }
        public override long Seek(long offset, SeekOrigin origin) => 0;
        public override void SetLength(long value) { }
    }

    private sealed class Server(Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> answer) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) => answer(request, token);
    }

    [Theory]
    [InlineData(1_000_000)]
    [InlineData(30_000_000)]
    public async Task MeasuresBothDirections(double bytesPerSecond)
    {
        var line = new Line(bytesPerSecond);
        using var client = new HttpClient(new Server(async (request, token) =>
        {
            if (request.Method == HttpMethod.Get) return new(HttpStatusCode.OK) { Content = new StreamContent(new Body(line, SpeedTest.MaxDownload)) };
            await request.Content!.CopyToAsync(new Body(line, 0), token);
            return new(HttpStatusCode.OK);
        }));
        var result = await SpeedTest.RunAsync(client, new Progress<SpeedTestReading>(), line, default);
        Assert.InRange(result.Download!.Value, bytesPerSecond * 7.5, bytesPerSecond * 8.5);
        Assert.InRange(result.Upload!.Value, bytesPerSecond * 7.5, bytesPerSecond * 8.5);
    }

    [Fact]
    public async Task ALineThatFailsHasNoFigureAndAStoppedTestSaysNothing()
    {
        using var broken = new HttpClient(new Server((_, _) => throw new HttpRequestException()));
        Assert.Equal(default, await SpeedTest.RunAsync(broken, new Progress<SpeedTestReading>(), TimeProvider.System, default));
        using var stop = new CancellationTokenSource();
        using var stuck = new HttpClient(new Server(async (_, token) => { stop.Cancel(); await Task.Delay(-1, token); return null!; }));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => SpeedTest.RunAsync(stuck, new Progress<SpeedTestReading>(), TimeProvider.System, stop.Token));
    }
}
