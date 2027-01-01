namespace Weave.Windows.Core.Tests;

public class AppearanceTests
{
    [Fact]
    public void EveryPaletteIsComplete()
    {
        foreach (var theme in Appearance.Themes)
            foreach (var dark in new[] { false, true })
            {
                var c = theme.For(dark);
                var label = $"{theme.Name} {(dark ? "dark" : "light")}";
                var on = c.Surfaces(dark);
                foreach (var hex in new[] { c.Base, c.Card, c.Ink, c.Muted, c.Faint, c.Accent, c.Accent2, c.OnAccent, c.Success, c.Caution, c.Danger,
                    on.Sunk, on.Line, on.Stroke, on.Container, on.Track, on.Segment, on.SuccessFill, on.CautionFill, on.DangerFill, on.Rail, on.Selection, on.RailAccent })
                    Assert.Matches("^[0-9A-Fa-f]{6}$", hex);
                Assert.True(Appearance.Luminance(c.Base) > 0.5 == !dark, label + ": light themes sit on a light base, dark on a dark one");
            }
    }

    [Fact]
    public void TextAndFilledButtonsMeetContrast()
    {
        foreach (var theme in Appearance.Themes)
            foreach (var dark in new[] { false, true })
            {
                var c = theme.For(dark);
                var label = $"{theme.Name} {(dark ? "dark" : "light")}";
                var on = c.Surfaces(dark);
                foreach (var ground in new[] { c.Base, c.Card, on.Sunk, on.Container, on.Rail, on.Selection })
                {
                    Assert.True(Appearance.Contrast(c.Ink, ground) >= 7, label + " ink on " + ground);
                    Assert.True(Appearance.Contrast(c.Muted, ground) >= 4, label + " muted on " + ground);
                }
                Assert.True(Appearance.Contrast(c.Muted, c.Base) >= 4.5 && Appearance.Contrast(c.Muted, c.Card) >= 4.5, label + " muted");
                Assert.True(Appearance.Contrast(on.RailAccent, on.Selection) >= 3, label + " chosen page icon");
                Assert.True(Appearance.Contrast(c.OnAccent, c.Accent) >= 4.5, label + " label on button");
                Assert.True(Appearance.Contrast(c.OnAccent, c.Accent2) >= 4.5, label + " label on pressed button");
                foreach (var (status, fill) in new[] { (c.Success, on.SuccessFill), (c.Caution, on.CautionFill), (c.Danger, on.DangerFill) })
                {
                    Assert.True(Appearance.Contrast(status, c.Card) >= 4.5, label + " status " + status);
                    Assert.True(Appearance.Contrast(status, fill) >= 4.2, label + " status on its fill " + status);
                }
            }
    }

    [Fact]
    public void EveryPaintedThemeShipsItsCanvasAndKeepsItsInkReadableOnTheGlaze()
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !Directory.Exists(Path.Combine(folder.FullName, "Weave.Windows", "Assets", "paintings")))
            folder = folder.Parent;
        Assert.NotNull(folder);
        var painted = Appearance.Themes.Where(theme => theme.Art is not null).ToList();
        Assert.Equal(new[] { "印象日出", "睡莲", "罂粟花田", "暮色花园" }, painted.Select(theme => theme.Name));
        foreach (var art in painted.Select(theme => theme.Art!))
        {
            Assert.True(File.Exists(Path.Combine(folder.FullName, "Weave.Windows", "Assets", "paintings", art.File)), art.File);
            foreach (var dark in new[] { false, true })
                Assert.True(Appearance.Contrast(art.Ink(dark), art.Glaze(dark)) >= 7, art.File + " " + dark);
        }
    }

    [Fact]
    public void SettingRoundTrips()
    {
        foreach (var mode in Enum.GetValues<AppearanceMode>())
            for (var theme = 0; theme < Appearance.Themes.Count; theme++)
            {
                var setting = new AppearanceSetting(theme, mode);
                Assert.Equal(setting, AppearanceSetting.Parse(setting.Serialize()));
            }
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("v2:99:light")]
    [InlineData("v2:1:sepia")]
    [InlineData("v2:1")]
    [InlineData("garbage")]
    [InlineData("-3")]
    [InlineData("42")]
    public void UnreadableTextFallsBackToDefault(string? text) => Assert.Equal(AppearanceSetting.Default, AppearanceSetting.Parse(text));

    [Fact]
    public void PreviousPaletteIndexKeepsItsBrightness()
    {
        // 0..7 = 浅色, 白绿, 深色, 素纸, 印象日出, 睡莲, 罂粟花田, 暮色花园. Only the old dark palette may map to dark.
        for (var index = 0; index < 8; index++)
        {
            var setting = AppearanceSetting.Parse(index.ToString());
            Assert.Equal(index == 2 ? AppearanceMode.Dark : AppearanceMode.Light, setting.Mode);
            Assert.InRange(setting.Theme, 0, Appearance.Themes.Count - 1);
        }
    }

    [Fact]
    public void SystemModeFollowsWindows()
    {
        var follow = new AppearanceSetting(0, AppearanceMode.System);
        Assert.True(follow.ResolveDark(true));
        Assert.False(follow.ResolveDark(false));
        Assert.False(new AppearanceSetting(0, AppearanceMode.Light).ResolveDark(true));
        Assert.True(new AppearanceSetting(0, AppearanceMode.Dark).ResolveDark(false));
    }
}

public class TelemetryTests
{
    [Fact]
    public void ToneSeparatesUntestedFromLost()
    {
        Assert.Equal(LatencyTone.Untested, LatencyScale.Tone(false, null));
        Assert.Equal(LatencyTone.Lost, LatencyScale.Tone(true, null));
        Assert.Equal(LatencyTone.Good, LatencyScale.Tone(true, 60));
        Assert.Equal(LatencyTone.Fair, LatencyScale.Tone(true, 150));
        Assert.Equal(LatencyTone.Good, LatencyScale.Tone(true, 149));
        Assert.Equal(LatencyTone.Fair, LatencyScale.Tone(true, 399));
        Assert.Equal(LatencyTone.Slow, LatencyScale.Tone(true, 600));
    }

    [Theory]
    [InlineData(0L, "0.0", "KB/s")]
    [InlineData(2048L, "2.0", "KB/s")]
    [InlineData(150L * 1024, "150", "KB/s")]
    [InlineData(1024L * 1024, "1.0", "MB/s")]
    [InlineData(2_516_582L, "2.4", "MB/s")]
    [InlineData(250L * 1024 * 1024, "250", "MB/s")]
    [InlineData(-5L, "0.0", "KB/s")]
    public void RatesKeepDigitCountSteady(long bytes, string value, string unit) => Assert.Equal((value, unit), RateFormat.Parts(bytes));

    [Fact]
    public void TotalsAndDurationsAreReadable()
    {
        Assert.Equal(("512", "KB"), RateFormat.Total(512 * 1024));
        Assert.Equal(("42.0", "MB"), RateFormat.Total(42L << 20));
        Assert.Equal(("1.25", "GB"), RateFormat.Total((long)(1.25 * (1L << 30))));
        Assert.Equal("00:09", RateFormat.Duration(TimeSpan.FromSeconds(9)));
        Assert.Equal("12:08", RateFormat.Duration(TimeSpan.FromSeconds(728)));
        Assert.Equal("1:05:03", RateFormat.Duration(TimeSpan.FromSeconds(3903)));
        Assert.Equal("00:12:08", RateFormat.Clock(TimeSpan.FromSeconds(728)));
        Assert.Equal("30:00:01", RateFormat.Clock(TimeSpan.FromSeconds(108001)));
    }

    [Fact]
    public void SessionTotalsScaleByBinaryUnitWithoutOversizedValues()
    {
        // Exact unit boundaries, rounding on either side, and the saturated
        // counter. Existing KB/MB/GB behavior stays intact.
        (long Bytes, string Value, string Unit)[] cases =
        [
            (0, "0", "KB"), (-1, "0", "KB"),
            ((1L << 40) - 1, "1024.00", "GB"), (1L << 40, "1.00", "TB"),
            ((1L << 40) + (1L << 38), "1.25", "TB"),
            ((1L << 40) + (1L << 33), "1.01", "TB"),
            ((1L << 40) + (1L << 32), "1.00", "TB"),
            ((1L << 50) - 1, "1024.00", "TB"), (1L << 50, "1.00", "PB"),
            ((1L << 50) + (1L << 49), "1.50", "PB"),
            ((1L << 60) - 1, "1024.00", "PB"), (1L << 60, "1.00", "EB"),
            (long.MaxValue, "8.00", "EB"),
        ];
        foreach (var item in cases)
            Assert.Equal((item.Value, item.Unit), RateFormat.Total(item.Bytes));
    }

    [Fact]
    public void SessionTotalTooltipRetainsExactCounterBytes()
    {
        Assert.Null(RateFormat.ExactTotalBytes(null));
        Assert.Null(RateFormat.ExactTotalBytes(new(-1, 0)));
        Assert.Null(RateFormat.ExactTotalBytes(new(0, -1)));
        Assert.Equal("0 B", RateFormat.ExactTotalBytes(new(0, 0)));
        Assert.Equal("1 B", RateFormat.ExactTotalBytes(new(0, 1)));
        Assert.Equal("1,234,567,890 B", RateFormat.ExactTotalBytes(new(1_234_567_889L, 1)));
        Assert.Equal("9,223,372,036,854,775,807 B", RateFormat.ExactTotalBytes(new(long.MaxValue - 1, 1)));
        Assert.Equal("9,223,372,036,854,775,808 B", RateFormat.ExactTotalBytes(new(long.MaxValue - 1, 2)));
        Assert.Equal("≥9,223,372,036,854,775,807 B", RateFormat.ExactTotalBytes(new(long.MaxValue, 0)));
        Assert.Equal("≥9,223,372,036,854,775,808 B", RateFormat.ExactTotalBytes(new(long.MaxValue, 1)));
        Assert.Equal("≥18,446,744,073,709,551,614 B", RateFormat.ExactTotalBytes(new(long.MaxValue, long.MaxValue)));
    }

    [Fact]
    public void SeriesKeepsTheNewestSamplesAndTotals()
    {
        var series = new TrafficSeries(4);
        for (var i = 1; i <= 6; i++) series.Add(i * 1000, i * 10, 2);
        Assert.Equal(4, series.Count);
        Assert.Equal(6000, series.LastDown);
        Assert.Equal(60, series.LastUp);
        Assert.Equal(2 * (1000 + 2000 + 3000 + 4000 + 5000 + 6000), series.TotalDown);
        Assert.All(series.NormalizedDown(), value => Assert.InRange(value, 0, 1));
        series.Clear();
        Assert.Equal(0, series.Count);
        Assert.Equal(0, series.TotalDown);
    }

    [Fact]
    public void FullRingAndClearInvalidateRenderEvenWhenTotalsOrCountMatch()
    {
        var series = new TrafficSeries(2);
        Assert.Equal(0L, series.Revision);
        series.Add(1, 1, 0); series.Add(1, 1, 0);
        var full = series.Revision;
        series.Add(2, 2, 0);
        Assert.Equal(2, series.Count);
        Assert.Equal(0L, series.TotalUp);
        Assert.NotEqual(full, series.Revision);
        var beforeClear = series.Revision;
        Assert.Throws<ArgumentOutOfRangeException>(() => series.Add(1, 1, double.NaN));
        Assert.Equal(beforeClear, series.Revision);
        series.Clear();
        Assert.NotEqual(beforeClear, series.Revision);
    }

    [Fact]
    public void QuietTrafficDoesNotFillTheChart()
    {
        var series = new TrafficSeries(10);
        series.Add(2048, 1024);
        Assert.True(series.NormalizedDown()[0] < 0.02);
        series.Add(10L * 1024 * 1024, 0);
        Assert.True(series.NormalizedDown()[1] > 0.8);
    }

    [Fact]
    public void ChartLayoutIsRightAlignedAndInsideItsBox()
    {
        var points = ChartMath.Layout(new[] { 0.0, 0.5, 1.0 }, 5, 400, 100, 10, 6);
        Assert.Equal(3, points.Length);
        Assert.Equal(2 * 100, points[0].X);
        Assert.Equal(400, points[^1].X);
        Assert.Equal(94, points[0].Y);       // empty -> bottom padding
        Assert.Equal(10, points[^1].Y);      // full -> top padding
        var curves = ChartMath.Smooth(points);
        Assert.Equal(2, curves.Length);
        Assert.Equal(points[^1], curves[^1].End);
        Assert.Empty(ChartMath.Smooth(points.Take(1).ToArray()));
    }

    [Fact]
    public async Task ProbeReportsEachNodeAsItFinishes()
    {
        var reported = new System.Collections.Concurrent.ConcurrentBag<string>();
        var results = await ConnectionSampling.ProbeNodesAsync(new[] { "a", "b", "c", "a" },
            (name, _) => Task.FromResult<int?>(name == "b" ? null : name.Length * 10), CancellationToken.None, 2,
            (name, _) => reported.Add(name));
        Assert.Equal(3, results.Count);
        Assert.Equal(new[] { "a", "b", "c" }, reported.Order().ToArray());
    }

    [Fact]
    public void HistoryKeepsRecentSamplesAndDistinguishesUntested()
    {
        var history = new NodeHistory(3);
        Assert.Equal((false, (int?)null), history.Latest("n1"));
        foreach (var ms in new int?[] { 40, null, 50, 60 }) history.Record("n1", ms);
        Assert.Equal(new int?[] { null, 50, 60 }, history.Samples("n1"));
        Assert.Equal((true, (int?)60), history.Latest("n1"));
        history.Record("n2", null);
        Assert.Equal((true, (int?)null), history.Latest("n2"));
    }

    [Fact]
    public void HealthIsUnknownUntilSomethingIsMeasured()
    {
        var nodes = Enumerable.Range(1, 4).Select(i => new ProxyNode { Id = "n" + i, Name = "N" + i, Protocol = "vmess" }).ToArray();
        var history = new NodeHistory();
        Assert.Null(SubscriptionHealth.Fraction(nodes, history));
        history.Record("n1", 30); history.Record("n2", null); history.Record("n3", 70);
        Assert.Equal(2.0 / 3, SubscriptionHealth.Fraction(nodes, history)!.Value, 6);
    }
}

public class NodeRegionTests
{
    [Theory]
    [InlineData("\U0001F1EF\U0001F1F5 Tokyo 03", "Tokyo 03", "JP")]
    [InlineData("", "香港 IEPL 05", "HK")]
    [InlineData("", "US-LA-01", "US")]
    [InlineData("", "Frankfurt 1", "DE")]
    [InlineData("", "Premium 01", "")]
    [InlineData("", "新加坡 02", "SG")]
    [InlineData("\U0001F1FA\U0001F1F8 LA", "LA", "US")]
    public void RecognisesRegions(string raw, string name, string code) => Assert.Equal(code, NodeRegion.Code(raw, name));

    [Theory]
    [InlineData("东京 03", "JP", false, "东京")]
    [InlineData("HK 05", "HK", false, "香港")]
    [InlineData("HK 05", "HK", true, "Hong Kong")]
    [InlineData("IEPL 专线 香港 02", "HK", false, "香港")]
    [InlineData("Premium 01", "", false, "Premium 01")]   // only decoration words: keep the whole name
    [InlineData("01", "", false, "01")]
    [InlineData("Tokyo 03", "JP", false, "Tokyo")]
    public void TitleIsTheFirstMeaningfulWord(string name, string code, bool english, string title) =>
        Assert.Equal(title, NodeRegion.Title(name, code, english));
}
