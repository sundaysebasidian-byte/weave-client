using System.Globalization;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>The speed of the current exit, and how much was moved on each day.</summary>
public sealed partial class MainWindow
{
    private readonly TrafficDiary _diary = new();
    private DispatcherQueueTimer? _diaryTimer;
    private bool _diaryChanged;
    private static string TrafficDiaryPath => Path.Combine(AppPaths.DataRoot, "traffic-days.json");

    private void InitializeTrafficDiary()
    {
        try { if (File.Exists(TrafficDiaryPath)) _diary.Read(File.ReadAllBytes(TrafficDiaryPath)); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        UpdateTrafficDiarySurface();
        // The home page samples only while the window can be seen.
        var timer = _diaryTimer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromMinutes(1);
        timer.Tick += async (_, _) =>
        {
            if (_closed || _shuttingDown) { timer.Stop(); return; }
            if (_model.ActiveConnection is { MixedPort: > 0 } endpoint && _model.IsConnected && _samplingCancellation is null)
                try { RecordTraffic(endpoint, (await _model.ReadTrafficFrameAsync(endpoint, _lifetime.Token)).Totals); }
                catch (Exception error) when (error is HttpRequestException or System.Text.Json.JsonException or IOException or KeyNotFoundException or FormatException or InvalidOperationException or OperationCanceledException) { }
            SaveTrafficDiary();
        };
        timer.Start();
    }

    private void RecordTraffic(ConnectionEndpoint endpoint, EngineTrafficTotals? totals)
    {
        if (totals is { Download: >= 0, Upload: >= 0 } && _diary.Observe(endpoint, totals, DateOnly.FromDateTime(DateTime.Now))) _diaryChanged = true;
    }

    private void SaveTrafficDiary()
    {
        if (!_diaryChanged || PreviewFixtures.Demo) return;
        try { AtomicFile.WriteAllBytes(TrafficDiaryPath, _diary.Write()); _diaryChanged = false; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        if (!_closed && !_shuttingDown) UpdateTrafficDiarySurface();
    }

    private void UpdateTrafficDiarySurface() => TrafficDiaryRow.Detail = _diary.IsEmpty ? "" : Volume(_diary.Since(DateOnly.FromDateTime(DateTime.Now)).Total);

    private async void TrafficDiary_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || RootGrid.XamlRoot is not { } root) return;
        var today = DateOnly.FromDateTime(DateTime.Now);
        var panel = new StackPanel { Spacing = 10, MinWidth = 360 };
        if (_diary.IsEmpty) panel.Children.Add(new TextBlock { Text = L.T("还没有流量记录，连接后会按天累计。"), TextWrapping = TextWrapping.Wrap });
        else
        {
            var totals = new Grid { ColumnSpacing = 12, Margin = new(0, 0, 0, 6) };
            void Total(string label, DateOnly first)
            {
                var cell = new StackPanel();
                cell.Children.Add(new TextBlock { Text = label, Style = (Style)Application.Current.Resources["CaptionText"] });
                cell.Children.Add(new TextBlock { Text = Volume(_diary.Since(first).Total), Style = (Style)Application.Current.Resources["NumberText"], FontSize = 22 });
                totals.ColumnDefinitions.Add(new ColumnDefinition());
                Grid.SetColumn(cell, totals.Children.Count);
                totals.Children.Add(cell);
            }
            Total(L.T("今天"), today);
            Total(L.T("近 7 天"), today.AddDays(-6));
            Total(L.T("本月"), new(today.Year, today.Month, 1));
            panel.Children.Add(totals);
            var days = _diary.NewestFirst.Take(62).ToArray();
            var most = Math.Max(1, days.Max(day => day.Value.Total));
            foreach (var (day, amount) in days)
            {
                var row = new Grid { ColumnSpacing = 12 };
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new(52) });
                row.ColumnDefinitions.Add(new ColumnDefinition());
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new(150) });
                row.Children.Add(new TextBlock { Text = day.ToString("MM-dd", CultureInfo.InvariantCulture), VerticalAlignment = VerticalAlignment.Center });
                var bar = new ProgressBar { Maximum = most, Value = amount.Total, VerticalAlignment = VerticalAlignment.Center };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetAccessibilityView(bar, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);
                Grid.SetColumn(bar, 1);
                row.Children.Add(bar);
                var text = new TextBlock { Text = $"↓ {Volume(amount.Down)}  ↑ {Volume(amount.Up)}", Style = (Style)Application.Current.Resources["CaptionText"],
                    HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center };
                Grid.SetColumn(text, 2);
                row.Children.Add(text);
                panel.Children.Add(row);
            }
            panel.Children.Add(new TextBlock { Text = L.T("只记录每天的总量，保存在这台电脑上。"), Style = (Style)Application.Current.Resources["CaptionText"], TextWrapping = TextWrapping.Wrap });
        }
        var dialog = new ContentDialog { Title = L.T("流量记录"), Content = new ScrollViewer { Content = panel, MaxHeight = 460, Padding = new(0, 0, 14, 0) }, CloseButtonText = L.T("关闭面板"),
            SecondaryButtonText = _diary.IsEmpty ? "" : L.T("清空记录"), DefaultButton = ContentDialogButton.Close, XamlRoot = root, RequestedTheme = RootGrid.ActualTheme };
        try
        {
            if (await dialog.ShowAsync() != ContentDialogResult.Secondary || _closed || _shuttingDown) return;
            _diary.Clear();
            _diaryChanged = true;
            SaveTrafficDiary();
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
    }

    private async void SpeedTest_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || RootGrid.XamlRoot is not { } root) return;
        if (_model.ActiveConnection is not { MixedPort: > 0 } endpoint || !_model.IsConnected) { Toast(L.T("请先连接，再测速。"), MessageKind.Info); return; }
        var figures = new Grid { ColumnSpacing = 24 };
        TextBlock Figure(string label)
        {
            var value = new TextBlock { Text = "–", Style = (Style)Application.Current.Resources["NumberText"], FontSize = 34 };
            var cell = new StackPanel { MinWidth = 150 };
            cell.Children.Add(new TextBlock { Text = label + " Mbps", Style = (Style)Application.Current.Resources["CaptionText"] });
            cell.Children.Add(value);
            figures.ColumnDefinitions.Add(new ColumnDefinition());
            Grid.SetColumn(cell, figures.Children.Count);
            figures.Children.Add(cell);
            return value;
        }
        var (down, up) = (Figure(L.T("下载")), Figure(L.T("上传")));
        var note = new TextBlock { Text = L.T("通过当前出口连接 Cloudflare，约 20 秒，最多用 140 MB 流量。"), TextWrapping = TextWrapping.Wrap, Style = (Style)Application.Current.Resources["CaptionText"] };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(note, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        var busy = new ProgressBar { IsIndeterminate = true, Opacity = 0 };
        var panel = new StackPanel { Spacing = 14, MinWidth = 340 };
        foreach (var part in new FrameworkElement[] { figures, busy, note }) panel.Children.Add(part);
        var dialog = new ContentDialog { Title = L.T("测速"), Content = panel, PrimaryButtonText = L.T("开始"), CloseButtonText = L.T("关闭面板"),
            DefaultButton = ContentDialogButton.Primary, XamlRoot = root, RequestedTheme = RootGrid.ActualTheme };
        using var life = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        static string Mbps(double? bits) => bits is not { } value ? "–" : (value / 1e6) is var rate && rate >= 100 ? rate.ToString("F0", CultureInfo.InvariantCulture) : rate.ToString("F1", CultureInfo.InvariantCulture);
        void Show(SpeedTestReading reading) { if (!life.IsCancellationRequested) (down.Text, up.Text) = (Mbps(reading.Download), Mbps(reading.Upload)); }
        async Task RunAsync()
        {
            dialog.IsPrimaryButtonEnabled = false;
            busy.Opacity = 1;
            Show(default);
            try
            {
                var result = await SpeedTest.RunAsync(endpoint, new Progress<SpeedTestReading>(Show), life.Token);
                Show(result);
                if (!ReferenceEquals(endpoint, _model.ActiveConnection)) { Show(default); note.Text = L.T("连接已改变，测速已停止。"); return; }
                if (result is { Download: null, Upload: null }) note.Text = L.T("没有测到结果，这条线路可能连不上 Cloudflare。");
                dialog.PrimaryButtonText = L.T("再测一次");
                dialog.IsPrimaryButtonEnabled = true;
            }
            catch (OperationCanceledException) { }
            finally { busy.Opacity = 0; }
        }
        Task? run = null;
        dialog.PrimaryButtonClick += (_, args) => { args.Cancel = true; if (run is not { IsCompleted: false }) run = RunAsync(); };
        dialog.Closing += (_, _) => life.Cancel();
        try { await dialog.ShowAsync(); }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { life.Cancel(); }
        if (run is not null) await run;
    }
}
