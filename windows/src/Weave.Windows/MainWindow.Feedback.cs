using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Weave.Windows.Core;
using global::Windows.ApplicationModel.DataTransfer;

namespace Weave.Windows;

internal enum MessageKind { Info, Success, Warning, Error }

/// <summary>
/// Feedback: messages become floating notices with a tone and an end (success and info fade by themselves, errors wait to be
/// dismissed), plus drag-and-drop and paste import, copy confirmations and the like.
/// </summary>
public sealed partial class MainWindow
{
    private MessageKind _messageKind = MessageKind.Info;
    private DispatcherQueueTimer? _messageTimer;

    // Every `MessageText.Text = ...` in the window lands here; the kind is set just before for failures.
    private void ObserveMessages() =>
        MessageText.RegisterPropertyChangedCallback(TextBlock.TextProperty, (_, _) => OnMessageChanged());

    private void OnMessageChanged()
    {
        _messageTimer?.Stop();
        if (string.IsNullOrEmpty(MessageText.Text))
        {
            MessageBar.Opacity = 0;
            MessageBar.IsHitTestVisible = false;
            _messageKind = MessageKind.Info;
            return;
        }
        var kind = _messageKind;
        _messageKind = MessageKind.Info;
        MessageDot.Fill = ThemeBrush(kind switch
        {
            MessageKind.Error => "WeaveDangerBrush", MessageKind.Warning => "WeaveCautionBrush",
            MessageKind.Success => "WeaveSuccessBrush", _ => "WeaveAccentBrush",
        });
        MessageBar.Opacity = 1;
        MessageBar.IsHitTestVisible = true;
        var seconds = kind switch { MessageKind.Error => 0, MessageKind.Warning => 9, _ => 5 };
        if (seconds == 0) return; // errors stay until dismissed
        var timer = _messageTimer ??= DispatcherQueue.CreateTimer();
        timer.IsRepeating = false;
        timer.Interval = TimeSpan.FromSeconds(seconds);
        timer.Tick -= MessageTimerTick;
        timer.Tick += MessageTimerTick;
        timer.Start();
    }

    private void MessageTimerTick(DispatcherQueueTimer sender, object args)
    {
        sender.Stop();
        if (!_closed) MessageText.Text = "";
    }

    private void MessageClose_Click(object sender, RoutedEventArgs e) => MessageText.Text = "";

    private void Toast(string text, MessageKind kind = MessageKind.Info)
    {
        MessageText.Text = "";
        // A blank message is a dismissal even if the Text property was
        // already empty, so no changed callback will consume a pending kind.
        if (string.IsNullOrEmpty(text))
        {
            _messageKind = MessageKind.Info;
            return;
        }
        _messageKind = kind;
        MessageText.Text = text;
    }

    private void CopyText(string text, string confirmation)
    {
        if (_closed) return;
        bool copied = PrivateClipboardWrite.TryWrite(() =>
        {
            var package = new DataPackage();
            package.SetText(text);
            return Clipboard.SetContentWithOptions(package,
                new ClipboardContentOptions { IsAllowedInHistory = false, IsRoamable = false });
        });
        if (!_closed)
            Toast(copied ? confirmation : L.T("无法写入剪贴板，请重试"),
                copied ? MessageKind.Success : MessageKind.Error);
    }

    // ---------------------------------------------------------------- drag and drop, paste

    private static bool IsImportReadFailure(Exception error) =>
        error is System.Runtime.InteropServices.COMException or UnauthorizedAccessException or IOException or
            InvalidOperationException or ArgumentException or NotSupportedException;

    private static bool CanImport(DataPackageView view)
    {
        try { return view.Contains(StandardDataFormats.StorageItems) || view.Contains(StandardDataFormats.WebLink) || view.Contains(StandardDataFormats.Text); }
        catch (Exception error) when (IsImportReadFailure(error)) { return false; }
    }

    private void Root_DragOver(object sender, DragEventArgs e)
    {
        if (_closed || _busy || !_dataLoaded || !_model.LibraryViewUsable || !CanImport(e.DataView))
        {
            e.AcceptedOperation = DataPackageOperation.None;
            DropHint.Opacity = 0;
            return;
        }
        e.AcceptedOperation = DataPackageOperation.Copy;
        e.DragUIOverride.Caption = L.T("松开以导入");
        e.DragUIOverride.IsGlyphVisible = false;
        DropHint.Opacity = 1;
    }

    private void Root_DragLeave(object sender, DragEventArgs e) => DropHint.Opacity = 0;

    private async void Root_Drop(object sender, DragEventArgs e)
    {
        DropHint.Opacity = 0;
        if (_closed || _busy || !_dataLoaded || !_model.LibraryViewUsable) return;
        var deferral = e.GetDeferral();
        try
        {
            // Acquire the existing busy/cancellation owner BEFORE any asynchronous
            // platform data read. The same operation handles the resulting intent.
            await RunCancellableAsync(async token =>
            {
                bool storage = false;
                int count = 0;
                string? path = null, text = null;
                try
                {
                    var view = e.DataView;
                    storage = view.Contains(StandardDataFormats.StorageItems);
                    if (storage)
                    {
                        var items = await view.GetStorageItemsAsync().AsTask(token);
                        count = items.Count;
                        if (count == 1 && items[0] is global::Windows.Storage.StorageFile file) path = file.Path;
                    }
                    else if (view.Contains(StandardDataFormats.WebLink))
                    {
                        var link = await view.GetWebLinkAsync().AsTask(token);
                        if (link is null) throw new InvalidDataException(L.T("无法读取拖入的文件或文本，请重试。"));
                        text = link.AbsoluteUri;
                    }
                    else if (view.Contains(StandardDataFormats.Text))
                        text = await view.GetTextAsync().AsTask(token);
                }
                catch (Exception error) when (IsImportReadFailure(error) || (error is OperationCanceledException && !token.IsCancellationRequested))
                {
                    token.ThrowIfCancellationRequested();
                    if (!_closed) Toast(L.T("无法读取拖入的文件或文本，请重试。"), MessageKind.Error);
                    return;
                }
                token.ThrowIfCancellationRequested();
                if (_closed || !_dataLoaded || !_model.LibraryViewUsable) return;
                if (storage) path = ImportIngress.SingleStoragePath(count, path);
                await ImportSourceCoreAsync(path, text, token);
            });
        }
        finally { deferral.Complete(); }
    }

    // A focused text control may expose an internal visual child; never
    // convert its ordinary paste into an import while focus is ambiguous.
    private bool IsEditablePasteFocus()
    {
        try
        {
            var focused = FocusManager.GetFocusedElement(RootGrid.XamlRoot);
            if (focused is TextBox or ComboBox or RichEditBox or PasswordBox) return true;
            var current = focused as DependencyObject;
            for (var depth = 0; current is not null && depth < 64; depth++)
            {
                if (current is TextBox or ComboBox or RichEditBox or PasswordBox) return true;
                current = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetParent(current);
            }
            return current is not null;
        }
        catch (Exception error) when (IsImportReadFailure(error)) { return true; }
    }

    // Ctrl+V on Library is an explicit import/receive intent. Text controls
    // keep normal paste; no clipboard read outside this page.
    private async void PasteAccelerator_Invoked(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        if (_page != "1" || _closed || _busy || !_dataLoaded || !_model.LibraryViewUsable || IsEditablePasteFocus()) return;
        DataPackageView view;
        try
        {
            view = Clipboard.GetContent();
            if (!view.Contains(StandardDataFormats.Text)) return;
        }
        catch (Exception error) when (IsImportReadFailure(error))
        {
            args.Handled = true;
            Toast(L.T("无法读取剪贴板内容，请重试。"), MessageKind.Error);
            return;
        }
        args.Handled = true;
        await RunCancellableAsync(async token =>
        {
            string text;
            try { text = await view.GetTextAsync().AsTask(token); }
            catch (Exception error) when (IsImportReadFailure(error) || (error is OperationCanceledException && !token.IsCancellationRequested))
            {
                token.ThrowIfCancellationRequested();
                if (!_closed) Toast(L.T("无法读取剪贴板内容，请重试。"), MessageKind.Error);
                return;
            }
            token.ThrowIfCancellationRequested();
            if (_page != "1" || _closed || !_dataLoaded || !_model.LibraryViewUsable) return;
            await ImportSourceCoreAsync(null, text, token);
        });
    }

    // Keep the same native acceptance entrypoint used by the library fixture.
    private async Task ImportSourceAsync(string? path, string? text)
    {
        if (_closed || !_dataLoaded || RejectUnavailableLibrary()) return;
        await RunCancellableAsync(token => ImportSourceCoreAsync(path, text, token));
    }

    private async Task ImportSourceCoreAsync(string? path, string? text, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (_closed || !_dataLoaded || RejectUnavailableLibrary()) return;
        var kind = ImportIngress.Classify(path, text);
        if (kind == ImportIngressKind.None) return;
        if (kind == ImportIngressKind.TransferInvitation)
        {
            // The exact existing six-digit/decrypt/preview/confirm process still
            // governs this invitation. Pasting or dropping it never fetches.
            AcceptLanInvitation(text!.Trim(), scanned: false);
            return;
        }

        if (kind == ImportIngressKind.EncryptedBackup)
        {
            await RestoreBackupAsync(path!, token);
            return;
        }

        NavigateTo("1");
        if (kind == ImportIngressKind.QrImage)
        {
            await ReadOwnedQrImageAsync(() => path!, token);
            return;
        }
        if (kind == ImportIngressKind.ProviderArchive)
        {
            await PreviewProviderArchiveAsync(path!, token);
            return;
        }
        if (kind == ImportIngressKind.SubscriptionText)
        {
            await ImportClipboardTextWithDetailsAsync(string.Empty, text!.Trim(), token, updateGlobalDetails: true);
            return;
        }
        // The same receipt and replacement review govern explicit form,
        // pasted URLs and single-file drop. Preserve any unsent form draft.
        await ImportAndSelectNewAsync(() => kind switch
        {
            ImportIngressKind.SubscriptionFile => _model.ImportFileWithReceiptAsync(string.Empty, path!, token,
                (before, after) => ConfirmSubscriptionReplacementAsync(before, after, token)),
            ImportIngressKind.RemoteSubscription => _model.ImportUrlWithReceiptAsync(string.Empty, text!.Trim(), token,
                (before, after) => ConfirmSubscriptionReplacementAsync(before, after, token)),
            _ => throw new InvalidOperationException(L.T("无法识别导入内容"))
        }, updateGlobalDetails: true);
    }

}
