#if WEAVE_CHART_MEASUREMENTS
using System.Diagnostics;

using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class TrafficChart
{
    // Used only by the explicit disconnected capture fixture. No user traffic or routes are read.
    internal void MeasureFixture(string capture)
    {
        if (Host.ActualWidth <= 0 || Host.ActualHeight <= 0) throw new InvalidOperationException("Chart was not laid out.");
        var lines = new List<string>();
        var series = new TrafficSeries(60);
        void Add(int i) => series.Add((i * 317 % 631) * 1024L, (i * 137 % 373) * 1024L, 2);
        for (var i = 0; i < 60; i++) Add(i);
        void Paint(bool active) => SetData(series, 2, active);
        void Measure(string name, Action<int> paint)
        {
            const int n = 12;
            for (int i = 0; i < 4; i++) paint(i);
            var elapsed = new double[3];
            var allocations = new long[3];
            for (int rep = 0; rep < 3; rep++)
            {
                var startBytes = GC.GetAllocatedBytesForCurrentThread(); var start = Stopwatch.GetTimestamp();
                for (var i = 0; i < n; i++) paint(rep * n + i);
                elapsed[rep] = Stopwatch.GetElapsedTime(start).TotalMilliseconds / n;
                allocations[rep] = (GC.GetAllocatedBytesForCurrentThread() - startBytes) / n;
            }
            Array.Sort(elapsed); Array.Sort(allocations);
            lines.Add(FormattableString.Invariant($"{name}: {elapsed[1]:F4} ms/call, {allocations[1]} managed bytes/call"));
        }
        static string Shape(Geometry? geometry)
        {
            if (geometry is not PathGeometry path) throw new InvalidOperationException("Expected a rendered path.");
            var figure = path.Figures.Single();
            static string P(global::Windows.Foundation.Point point) => FormattableString.Invariant($"{point.X:R},{point.Y:R}");
            return (figure.IsClosed ? "closed:" : "open:") + P(figure.StartPoint) + ";" + string.Join(";", figure.Segments.Select(segment =>
                segment is BezierSegment b ? P(b.Point1) + "|" + P(b.Point2) + "|" + P(b.Point3) : P(((LineSegment)segment).Point)));
        }
        // Equal native-path warm-up before A/B: repeated-status calls become no-ops after optimization.
        for (var i = 0; i < 72; i++) { Add(i + 123); Paint(true); }
        series.Clear();
        for (var i = 0; i < 60; i++) Add(i);
        Paint(true);
        var firstShape = Shape(DownLine.Data);
        var sameCount = new TrafficSeries(60);
        for (var i = 0; i < 60; i++) sameCount.Add(i * 256L, i);
        SetData(sameCount, 2, true);
        if (firstShape == Shape(DownLine.Data)) throw new InvalidOperationException("Replacing a series with the same mutation count kept old geometry.");
        Paint(true);
        Measure("unchanged active", _ => Paint(true));
        if (firstShape != Shape(DownLine.Data)) throw new InvalidOperationException("Repeated refresh changed the curve.");
        Measure("changed active", i => { Add(i + 97); Paint(true); });
        if (firstShape == Shape(DownLine.Data)) throw new InvalidOperationException("Full ring buffer stopped updating.");
        string ShapeOfAll() => Shape(DownLine.Data) + "\n" + Shape(UpLine.Data) + "\n" + Shape(Area.Data);
        var updatedShape = ShapeOfAll();
        Paint(false); Paint(true);
        if (updatedShape != ShapeOfAll()) throw new InvalidOperationException("In-place update differs from newly generated native geometry.");
        var alternate = new TrafficSeries(60); alternate.Add(1, 2); alternate.Add(20, 30);
        SetData(alternate, 2, true);
        if (((PathGeometry)DownLine.Data).Figures[0].Segments.Count != 1) throw new InvalidOperationException("Replaced series kept old curve.");
        Paint(false);
        if (Area.Data is not null || UpLine.Data is not null || Head.Opacity != 0) throw new InvalidOperationException("Inactive chart left live curves.");
        Measure("unchanged idle", _ => Paint(false));
        series.Clear(); Paint(true);
        if (Area.Data is not null) throw new InvalidOperationException("Cleared series kept the old curve.");
        for (var i = 0; i < 60; i++) Add(i);
        Paint(true);
        if (firstShape != Shape(DownLine.Data)) throw new InvalidOperationException("Restored data drew a different curve.");
        File.WriteAllLines(capture + ".chart.txt", lines);
        File.WriteAllText(capture + ".geometry.txt", ShapeOfAll());
    }
}
#endif