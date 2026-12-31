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
    private bool _diaryChanged, _diaryReading;
    private long _diaryPolicyGeneration;
    private static string TrafficDiaryPath => Path.Combine(AppPaths.DataRoot, "traffic-days.json");
    private static string TrafficRetentionPath => Path.Combine(AppPaths.DataRoot, "traffic-retention.txt");

    private void InitializeTrafficDiary()
    {
        var retention = TrafficDiary.MaxDays;
        try
        {
            if (File.Exists(TrafficRetentionPath) && new FileInfo(TrafficRetentionPath).Length <= 16)
                retention = TrafficDiary.ParseRetention(File.ReadAllText(TrafficRetentionPath));
            if (File.Exists(TrafficDiaryPath) && new FileInfo(TrafficDiaryPath).Length <= TrafficDiary.MaxFileBytes)
                _diary.Read(File.ReadAllBytes(TrafficDiaryPath));
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        _diaryChanged |= _diary.ConfigureRetention(retention, DateOnly.FromDateTime(DateTime.Now));
        if (retention == 0 && File.Exists(TrafficDiaryPath)) _diaryChanged = true;
        SaveTrafficDiary();
        UpdateTrafficDiarySurface();
        // The home page samples only while the window can be seen.
        var timer = _diaryTimer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromMinutes(1);
        timer.Tick += async (_, _) =>
        {
            if (_closed || _shuttingDown) { timer.Stop(); return; }
            if (!_diaryReading && _diary.RetentionDays > 0 && _model.ActiveConnection is { MixedPort: > 0 } endpoint &&
                _model.IsConnected && _samplingCancellation is null)
            {
                var generation = _samplingGeneration;
                var policy = _diaryPolicyGeneration;
                _diaryReading = true;
                try
                {
                    var frame = await _model.ReadTrafficFrameAsync(endpoint, _lifetime.Token);
                    // A queued hidden-window request must not publish after a
                    // different endpoint or a foreground sampler took over.
                    if (!_closed && !_shuttingDown && generation == _samplingGeneration && policy == _diaryPolicyGeneration && _samplingCancellation is null &&
                        _model.IsConnected && ReferenceEquals(endpoint, _model.ActiveConnection))
                        RecordTraffic(endpoint, frame.Totals);
                }
                catch (Exception error) when (error is HttpRequestException or System.Text.Json.JsonException or IOException or KeyNotFoundException or FormatException or InvalidOperationException or OperationCanceledException) { }
                finally { _diaryReading = false; }
            }
            if (_closed || _shuttingDown) return;
            _diaryChanged |= _diary.Prune(DateOnly.FromDateTime(DateTime.Now));
            SaveTrafficDiary();
        };
        timer.Start();
    }

    private void RecordTraffic(ConnectionEndpoint endpoint, EngineTrafficTotals? totals)
    {
        if (!_closed && !_shuttingDown && _model.IsConnected && ReferenceEquals(endpoint, _model.ActiveConnection) &&
            totals is { Download: >= 0, Upload: >= 0 } && _diary.Observe(endpoint, totals, DateOnly.FromDateTime(DateTime.Now))) _diaryChanged = true;
    }

    private void SaveTrafficDiary()
    {
        if (!_diaryChanged || PreviewFixtures.Demo) return;
        try { AtomicFile.WriteAllBytes(TrafficDiaryPath, _diary.Write()); _diaryChanged = false; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        if (!_closed && !_shuttingDown) UpdateTrafficDiarySurface();
    }

    private void UpdateTrafficDiarySurface() => TrafficDiaryRow.Detail = _diary.RetentionDays == 0 ? L.T("已停止记录") : _diary.IsEmpty ? "" : Volume(_diary.Since(DateOnly.FromDateTime(DateTime.Now)).Total);

    private async void TrafficDiary_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || RootGrid.XamlRoot is not { } root) return;
        var today = DateOnly.FromDateTime(DateTime.Now);
        var panel = new StackPanel { Spacing = 10, MinWidth = 360 };
        var labels = TrafficDiary.RetentionChoices.Select(days => days == 0 ? L.T("停止记录") :
            days == TrafficDiary.MaxDays ? L.T("最多一年") : L.F($"近 {days} 天")).ToArray();
        var retention = new ComboBox { Header = L.T("保留期限"), ItemsSource = labels, SelectedIndex = Array.IndexOf(TrafficDiary.RetentionChoices, _diary.RetentionDays) };
        panel.Children.Add(retention);
        panel.Children.Add(new TextBlock { Text = L.T("保存后清理期限以外的记录；停止记录会清空已有总量。"),
            Style = (Style)Application.Current.Resources["CaptionText"], TextWrapping = TextWrapping.Wrap });
        if (_diary.IsEmpty) panel.Children.Add(new TextBlock { Text = L.T(_diary.RetentionDays == 0
            ? "已停止记录" : "还没有流量记录，连接后会按天累计。"), TextWrapping = TextWrapping.Wrap });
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
            var export = new Button { Content = L.T("复制每日流量 CSV") };
            export.Click += (_, _) => { if (!_closed && !_shuttingDown) CopyText(_diary.Csv(), L.T("已复制每日总量，不含网站、应用或节点。")); };
            panel.Children.Add(export);
        }
        var dialog = new ContentDialog { Title = L.T("流量记录"), Content = new ScrollViewer { Content = panel, MaxHeight = 460, Padding = new(0, 0, 14, 0) }, CloseButtonText = L.T("关闭面板"),
            PrimaryButtonText = L.T("保存保留期限"), SecondaryButtonText = _diary.IsEmpty ? "" : L.T("清空记录"),
            DefaultButton = ContentDialogButton.Close, XamlRoot = root, RequestedTheme = RootGrid.ActualTheme };
        try
        {
            var answer = await dialog.ShowAsync();
            if (_closed || _shuttingDown) return;
            if (answer == ContentDialogResult.Primary && retention.SelectedIndex >= 0 &&
                retention.SelectedIndex < TrafficDiary.RetentionChoices.Length)
            {
                var days = TrafficDiary.RetentionChoices[retention.SelectedIndex];
                try
                {
                    AtomicFile.WriteAllBytes(TrafficRetentionPath, System.Text.Encoding.ASCII.GetBytes(days.ToString(CultureInfo.InvariantCulture)));
                    ++_diaryPolicyGeneration;
                    _diaryChanged |= _diary.ConfigureRetention(days, DateOnly.FromDateTime(DateTime.Now));
                    if (days == 0) _diaryChanged = true;
                    SaveTrafficDiary();
                    if (_diaryChanged) Toast(L.T("保留期限已保存，但旧记录清理待确认。"), MessageKind.Warning);
                    else UpdateTrafficDiarySurface();
                }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException)
                { Toast(L.T("设置未能保存。"), MessageKind.Warning); }
            }
            else if (answer == ContentDialogResult.Secondary)
            {
                ++_diaryPolicyGeneration; _diary.Clear(); _diaryChanged = true; SaveTrafficDiary();
                if (_diaryChanged) Toast(L.T("旧记录清理待确认。"), MessageKind.Warning);
            }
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
