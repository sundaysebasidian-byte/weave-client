using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;
using WinRT.Interop;

namespace Weave.Windows;

/// <summary>Encrypted backups, in a file or in a WebDAV folder. The Android and Mac apps read and write the same files.</summary>
public sealed partial class MainWindow
{
    private BackupFolderSettings? _backupFolder;
    private DispatcherQueueTimer? _backupTimer;
    private static string BackupFolderPath => Path.Combine(AppPaths.DataRoot, "backup-folder.bin");
    private static string OwnVersion => typeof(MainWindow).Assembly.GetName().Version?.ToString(3) ?? "";

    private BackupContent CurrentContent() => new([.. _model.Subscriptions], _domainDraft.Committed, _nameRules, _model.Services, [.. _model.AppRoutes])
    { Groups=_model.NamedGroups?.Groups ?? [], GroupsVerified=_model.NamedGroups is not null };

    /// <summary>The time is only part of the file: two backups of the same state are otherwise equal.</summary>
    private Dictionary<string, string> BackupEntries(DateTimeOffset time) =>
        BackupDocument.Write(CurrentContent(), (RoutingMode)Math.Max(0, RoutingSelector.SelectedIndex), time, OwnVersion);

    private async void ExportBackup_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || _shuttingDown || !_dataLoaded || RejectUnavailableLibrary()) return;
        if (CurrentContent().IsEmpty) { Toast(L.T("还没有可以备份的内容。"), MessageKind.Info); return; }
        await RunCancellableAsync(async token =>
        {
            if (await AskPassphraseAsync(L.T("设置备份密码"), L.T("恢复时需要这个密码，忘记后无法找回。"), repeat: true, token) is not { } passphrase) return;
            if (DesktopFilePicker.SaveBackup(WindowNative.GetWindowHandle(this)) is not { } path) return;
            var entries = BackupEntries(DateTimeOffset.UtcNow);
            await Task.Run(() => AtomicFile.WriteAllBytes(path, BackupFile.Encrypt(entries, passphrase)), token);
            Toast(L.T("备份已保存。安卓和 Mac 版也能恢复它。"), MessageKind.Success);
        });
    }

    private async void RestoreBackup_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || _shuttingDown || !_dataLoaded || RejectUnavailableLibrary()) return;
        await RunCancellableAsync(async token =>
        {
            if (DesktopFilePicker.OpenBackup(WindowNative.GetWindowHandle(this)) is { } path) await RestoreBackupAsync(path, token);
        });
    }

    // Inside RunCancellableAsync, from the button, the import picker or a dropped file.
    private async Task RestoreBackupAsync(string path, CancellationToken token)
    {
        if (new FileInfo(path).Length > BackupFile.MaxBytes) throw new InvalidDataException(L.T("备份内容过大"));
        var file = await File.ReadAllBytesAsync(path, token);
        if (await AskPassphraseAsync(L.T("输入备份密码"), "", repeat: false, token) is { } passphrase) await RestoreBackupAsync(file, passphrase, token);
    }

    private async Task RestoreBackupAsync(byte[] file, string passphrase, CancellationToken token)
    {
        // The rules are saved together with the text in the editor, which must not take along unsaved edits.
        if (_domainDraft.Differs(DomainRulesBox.Text)) throw new InvalidDataException(L.T("自订规则里有未保存的修改，请先保存或还原。"));
        var current = CurrentContent();
        var added = await Task.Run(() => _model.ReadBackup(BackupFile.Decrypt(file, passphrase), current, token), token);
        if (added.IsEmpty)
        {
            Toast(added.Skipped > 0 ? L.F($"没有新内容；{added.Skipped} 项不适用于 Windows。") : L.T("备份里的内容都已经有了。"), MessageKind.Info);
            return;
        }
        var lines = new List<string>();
        void Count(int count, FormattableString line) { if (count > 0) lines.Add(L.F(line)); }
        Count(added.Subscriptions.Count, $"{added.Subscriptions.Count} 份订阅");
        Count(added.Groups.Count, $"{added.Groups.Count} 个策略组");
        Count(added.RuleCount, $"{added.RuleCount} 条域名与 IP 规则");
        Count(added.Services.Count, $"{added.Services.Count} 个网站分组出口");
        Count(added.Apps.Count, $"{added.Apps.Count} 个程序的分流");
        Count(added.NameCount, $"{added.NameCount} 条域名解析");
        var text = string.Join('\n', lines) + "\n\n" + L.T("现有内容不会改动。") + (added.Skipped > 0 ? "\n" + L.F($"{added.Skipped} 项不适用于 Windows，将跳过。") : "");
        var dialog = new ContentDialog { Title = L.T("从备份添加"), Content = text, PrimaryButtonText = L.T("添加"), CloseButtonText = L.T("取消"),
            DefaultButton = ContentDialogButton.Primary, XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme };
        if (!await ConfirmCancellableOperationAsync(dialog, token) || !_model.LibraryViewUsable) return;

        await _model.AddFromBackupAsync(added, token, current.Groups);
        UpdateNamedGroupDetail();
        if (added.RuleCount > 0)
        {
            var rules = string.Join('\n', new[] { _domainDraft.Committed.TrimEnd(), added.Rules }.Where(part => part.Length > 0));
            DomainRulesBox.Text = rules.Replace("\r\n", "\r").Replace('\n', '\r');
            if (_domainDraft.ValidateAndSave(DomainRulesBox.Text, value => TrySavePreferences(value)) is null) throw new IOException(L.T("偏好暂未保存"));
            RefreshDomainDraftSurface();
        }
        if (added.NameCount > 0)
        {
            _nameRules = string.Join('\n', new[] { _nameRules.TrimEnd(), added.NameRules }.Where(part => part.Length > 0));
            UpdateNameRulesDetail();
            TrySavePreferences();
        }
        if (CanSelectImportedExit && SubscriptionComboBox.SelectedItem is null && _model.Subscriptions.Count > 0)
            SubscriptionComboBox.SelectedIndex = 0;
        RefreshServices();
        RefreshHealthRings();
        RefreshQuickNodes();
        UpdateEmptyStates();
        if (_model.IsConnected) MarkSettingsDirty();
        Toast(L.T("已从备份添加。"), MessageKind.Success);
    }

    private async Task<string?> AskPassphraseAsync(string title, string note, bool repeat, CancellationToken token)
    {
        var first = new PasswordBox { Header = L.F($"密码，至少 {BackupFile.MinPassphrase} 个字符") };
        var second = new PasswordBox { Header = L.T("再输入一次") };
        var panel = new StackPanel { Spacing = 12, MinWidth = 320 };
        if (note.Length > 0) panel.Children.Add(new TextBlock { Text = note, TextWrapping = TextWrapping.Wrap });
        panel.Children.Add(first);
        if (repeat) panel.Children.Add(second);
        var dialog = new ContentDialog { Title = title, Content = panel, PrimaryButtonText = L.T("继续"), CloseButtonText = L.T("取消"), IsPrimaryButtonEnabled = false,
            DefaultButton = ContentDialogButton.Primary, XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme };
        void Check() => dialog.IsPrimaryButtonEnabled = first.Password.Length >= BackupFile.MinPassphrase && (!repeat || first.Password == second.Password);
        first.PasswordChanged += (_, _) => Check();
        second.PasswordChanged += (_, _) => Check();
        return await ConfirmCancellableOperationAsync(dialog, token) ? first.Password : null;
    }

    private void InitializeBackupFolder()
    {
        try
        {
            if (File.Exists(BackupFolderPath))
            {
                var data = new WindowsDpapiProtector().Unprotect(File.ReadAllBytes(BackupFolderPath));
                try { _backupFolder = JsonSerializer.Deserialize<BackupFolderSettings>(data); }
                finally { CryptographicOperations.ZeroMemory(data); }
            }
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or JsonException or System.ComponentModel.Win32Exception or CryptographicException) { }
        UpdateBackupFolderSurface();
        ArmAutomaticBackup(TimeSpan.FromMinutes(1));
    }

    private void SaveBackupFolder(BackupFolderSettings? settings)
    {
        if (settings is null) File.Delete(BackupFolderPath);
        else
        {
            var data = JsonSerializer.SerializeToUtf8Bytes(settings);
            try { AtomicFile.WriteAllBytes(BackupFolderPath, new WindowsDpapiProtector().Protect(data)); }
            finally { CryptographicOperations.ZeroMemory(data); }
        }
        _backupFolder = settings;
        UpdateBackupFolderSurface();
    }

    private void UpdateBackupFolderSurface()
    {
        BackupFolderRow.Detail = _backupFolder switch
        {
            null => L.T("未设置"),
            { UploadedAt: { } time } => L.F($"上次 {time.ToLocalTime():MM-dd HH:mm}"),
            _ => L.T("还没有备份"),
        };
    }

    private void ArmAutomaticBackup(TimeSpan delay)
    {
        _backupTimer?.Stop();
        _backupTimer = null;
        if (_closed || _shuttingDown || _backupFolder is not { Automatic: true } || PreviewFixtures.Demo) return;
        var timer = _backupTimer = DispatcherQueue.CreateTimer();
        timer.IsRepeating = false;
        timer.Interval = delay;
        timer.Tick += async (_, _) =>
        {
            var next = TimeSpan.FromHours(6);
            // Without a message: the row shows when the last one was made, and the next turn tries again.
            try { if (_busy || !_dataLoaded || !_model.LibraryViewUsable) next = TimeSpan.FromMinutes(5); else await UploadBackupAsync(onlyChanges: true, _lifetime.Token); }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException or InvalidDataException or OperationCanceledException or System.ComponentModel.Win32Exception) { }
            if (ReferenceEquals(timer, _backupTimer)) ArmAutomaticBackup(next);
        };
        timer.Start();
    }

    private async Task UploadBackupAsync(bool onlyChanges, CancellationToken token)
    {
        if (_backupFolder is not { } settings || CurrentContent().IsEmpty) return;
        var now = DateTimeOffset.UtcNow;
        var digest = BackupFolderSettings.DigestOf(BackupEntries(DateTimeOffset.UnixEpoch));
        if (onlyChanges && digest == settings.Digest) return;
        var entries = BackupEntries(now);
        using var folder = new BackupFolder(settings);
        await folder.UploadAsync(await Task.Run(() => BackupFile.Encrypt(entries, settings.Passphrase), token), now, token);
        // The settings may have been replaced or removed while the upload ran.
        if (!_closed && ReferenceEquals(settings, _backupFolder)) SaveBackupFolder(settings with { Digest = digest, UploadedAt = now });
    }

    private async void BackupFolder_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || _shuttingDown || !_dataLoaded || RejectUnavailableLibrary()) return;
        if (_backupFolder is null) { await EditBackupFolderAsync(); return; }
        var menu = new MenuFlyout();
        void Add(string text, Func<Task> action)
        {
            var item = new MenuFlyoutItem { Text = text };
            item.Click += async (_, _) => await action();
            menu.Items.Add(item);
        }
        Add(L.T("现在备份"), () => RunCancellableAsync(async token =>
        {
            if (CurrentContent().IsEmpty) { Toast(L.T("还没有可以备份的内容。"), MessageKind.Info); return; }
            await UploadBackupAsync(onlyChanges: false, token);
            Toast(L.T("已备份到 WebDAV。"), MessageKind.Success);
        }));
        Add(L.T("从 WebDAV 恢复"), () => RunCancellableAsync(RestoreFromFolderAsync));
        Add(L.T("WebDAV 设置"), EditBackupFolderAsync);
        menu.ShowAt(BackupFolderRow);
    }

    private async Task RestoreFromFolderAsync(CancellationToken token)
    {
        if (_backupFolder is not { } settings) return;
        using var folder = new BackupFolder(settings);
        var names = await folder.ListAsync(token);
        if (names.Length == 0) { Toast(L.T("这个文件夹里还没有 Weave 备份。"), MessageKind.Info); return; }
        var list = new ListView { SelectedIndex = -1, MaxHeight = 320, MinWidth = 320, ItemsSource = names.Select(name => BackupFolder.Time(name).ToLocalTime().ToString("yyyy-MM-dd HH:mm")).ToArray() };
        list.Loaded += (_, _) => list.SelectedIndex = 0;
        var dialog = new ContentDialog { Title = L.T("选择备份"), Content = list, PrimaryButtonText = L.T("继续"), CloseButtonText = L.T("取消"),
            DefaultButton = ContentDialogButton.Primary, XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme };
        if (!await ConfirmCancellableOperationAsync(dialog, token) || list.SelectedIndex < 0) return;
        var file = await folder.DownloadAsync(names[list.SelectedIndex], token);
        await RestoreBackupAsync(file, settings.Passphrase, token);
    }

    private async Task EditBackupFolderAsync()
    {
        if (_busy || RootGrid.XamlRoot is not { } root) return;
        var before = _backupFolder;
        var address = new TextBox { Header = L.T("文件夹地址"), PlaceholderText = "https://dav.example.com/weave/", Text = before?.Address ?? "" };
        var user = new TextBox { Header = L.T("用户名"), Text = before?.User ?? "" };
        var password = new PasswordBox { Header = L.T("密码"), Password = before?.Password ?? "" };
        var passphrase = new PasswordBox { Header = L.F($"备份密码，至少 {BackupFile.MinPassphrase} 个字符"), Password = before?.Passphrase ?? "" };
        var automatic = new ToggleSwitch { Header = L.T("内容有变化时自动备份"), IsOn = before?.Automatic ?? true };
        var problem = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed, Foreground = (Brush)Application.Current.Resources["WeaveDangerBrush"] };
        var panel = new StackPanel { Spacing = 12, MinWidth = 340 };
        foreach (var field in new FrameworkElement[] { address, user, password, passphrase, automatic, problem }) panel.Children.Add(field);
        var dialog = new ContentDialog { Title = L.T("WebDAV 备份"), Content = new ScrollViewer { Content = panel, MaxHeight = 480 }, PrimaryButtonText = L.T("保存"),
            SecondaryButtonText = before is null ? "" : L.T("停用"), CloseButtonText = L.T("取消"), DefaultButton = ContentDialogButton.Primary, XamlRoot = root, RequestedTheme = RootGrid.ActualTheme };
        BackupFolderSettings? next = null;
        dialog.PrimaryButtonClick += async (_, args) =>
        {
            // Saved only once the server answers, so a typing mistake shows here and not days later.
            var deferral = args.GetDeferral();
            args.Cancel = true;
            dialog.IsPrimaryButtonEnabled = false;
            try
            {
                var draft = new BackupFolderSettings(address.Text.Trim(), user.Text.Trim(), password.Password, passphrase.Password, automatic.IsOn);
                using (var folder = new BackupFolder(draft)) await folder.ListAsync(_lifetime.Token);
                next = before is not null && before.Address == draft.Address && before.Passphrase == draft.Passphrase ? draft with { Digest = before.Digest, UploadedAt = before.UploadedAt } : draft;
                args.Cancel = false;
            }
            catch (Exception error) when (error is IOException or InvalidDataException) { problem.Text = error.Message; problem.Visibility = Visibility.Visible; }
            catch (OperationCanceledException) { }
            finally
            {
                dialog.IsPrimaryButtonEnabled = true;
                // A button that was off loses the focus to Cancel.
                if (args.Cancel) address.Focus(FocusState.Programmatic);
                deferral.Complete();
            }
        };
        try
        {
            var result = await dialog.ShowAsync();
            if (_closed || _shuttingDown || result == ContentDialogResult.None) return;
            SaveBackupFolder(result == ContentDialogResult.Primary ? next : null);
            ArmAutomaticBackup(TimeSpan.FromSeconds(5));
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception) { Toast(L.T("偏好暂未保存"), MessageKind.Error); }
    }
}
