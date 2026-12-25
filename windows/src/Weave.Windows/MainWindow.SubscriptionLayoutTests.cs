using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    // Isolated acceptance only. A local-only import writes the fixture vault; never refresh a remote record.
    private async Task CheckLibrarySurfaceAsync(string capture)
    {
        var fixture = Environment.GetEnvironmentVariable("WEAVE_PREVIEW_LIBRARY");
        if (fixture is not ("empty" or "local" or "remote")) return;
        if (_page != "1" || string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT")) ||
            _model.IsConnected || _model.Subscriptions.Count != 0)
            throw new InvalidOperationException("Library acceptance requires an empty, isolated, disconnected profile.");
        void Require(bool condition, string message)
        {
            if (!condition) throw new InvalidOperationException(message);
        }
        static bool Shown(UIElement el) => el.Visibility == Visibility.Visible;
        var records = fixture == "remote" ? PreviewFixtures.Subscriptions().ToArray() : fixture == "local"
            ? new[] { new SubscriptionRecord { Id = "local", Name = "Offline fixture", Source = "clipboard://manual", Payload = "", ProviderYaml = "" } }
            : Array.Empty<SubscriptionRecord>();
        _model.AddPreviewSubscriptions(records);
        RootGrid.UpdateLayout();
        var add = records.Length == 0 ? EmptyAddButton : AddSubscriptionButton;
        Require(Shown(add) && !Shown(ImportPanel) && Shown(LibraryFirstImport) == (records.Length == 0), "Wrong initial Add hierarchy.");
        Require(Shown(LibraryToolsButton) == (records.Length > 0) && Shown(RefreshRemoteButton) == (fixture == "remote"), "Tools or remote refresh in wrong state.");
        AddSubscription_Click(add, new RoutedEventArgs());
        await Task.Delay(120);
        Require(Shown(ImportPanel) && SubscriptionUrlBox.FocusState != FocusState.Unfocused, "Add did not open or focus the URL field.");
        SubscriptionUrlBox.Text = "http://invalid.example.invalid/";
        SubscriptionNameBox.Text = "unsent name";
        SubscriptionTextBox.Text = "unsent text";
        CloseImport_Click(CloseImportButton, new RoutedEventArgs());
        await Task.Delay(120);
        Require(!Shown(ImportPanel) && add.FocusState != FocusState.Unfocused, "Close did not return focus.");
        AddSubscription_Click(add, new RoutedEventArgs());
        await Task.Delay(120);
        Require(SubscriptionUrlBox.Text == "http://invalid.example.invalid/" && SubscriptionNameBox.Text == "unsent name" &&
            SubscriptionTextBox.Text == "unsent text", "Closing the form lost the draft.");
        // HTTP is rejected locally before any request; drive the same action Enter and the submit button invoke.
        var count = _model.Subscriptions.Count;
        MessageText.Text = "";
        ImportUrlButton_Click(SubscriptionUrlBox, new RoutedEventArgs());
        for (var i = 0; _busy && i < 100; i++) await Task.Delay(20);
        Require(!_busy && !string.IsNullOrWhiteSpace(MessageText.Text) && _model.Subscriptions.Count == count &&
            SubscriptionUrlBox.Text == "http://invalid.example.invalid/" && Shown(ImportPanel), "Invalid import lost input, silently succeeded or stayed busy.");
        CloseImport_Click(CloseImportButton, new RoutedEventArgs());
        // Encode a real local PNG, then enter through the same file boundary used by Windows drag-and-drop.
        var qrPath = capture + ".fixture.PNG";
        var qr = new ZXing.BarcodeWriterPixelData
        {
            Format = ZXing.BarcodeFormat.QR_CODE,
            Options = new ZXing.Common.EncodingOptions { Width = 256, Height = 256, Margin = 4 },
        }.Write("https://example.invalid/synthetic-qr");
        using (var output = File.Create(qrPath))
        using (var random = output.AsRandomAccessStream())
        {
            var encoder = await global::Windows.Graphics.Imaging.BitmapEncoder.CreateAsync(
                global::Windows.Graphics.Imaging.BitmapEncoder.PngEncoderId, random);
            encoder.SetPixelData(global::Windows.Graphics.Imaging.BitmapPixelFormat.Bgra8,
                global::Windows.Graphics.Imaging.BitmapAlphaMode.Ignore, (uint)qr.Width, (uint)qr.Height, 96, 96, qr.Pixels);
            await encoder.FlushAsync();
        }
        await ImportSourceAsync(qrPath, null);
        await Task.Delay(120);
        Require(Shown(ImportPanel) && SubscriptionUrlBox.Text == "https://example.invalid/synthetic-qr" && _model.Subscriptions.Count == count,
            "Recognized QR must reveal its preview without importing or accessing the URL.");
        if (records.Length > 1)
        {
            SubscriptionListView.SelectedItems.Add(records[0]); SubscriptionListView.SelectedItems.Add(records[1]);
            Require(SubscriptionListView.SelectionMode == ListViewSelectionMode.Extended && SubscriptionListView.SelectedItems.Count >= 2, "Extended selection was lost.");
        }
        if (fixture == "local")
        {
            // Same import boundary as file drop / global paste. Only the isolated vault is written.
            const string yaml = "proxies: [{name: dedicated-fixture, type: http, server: 127.0.0.1, port: 1}]";
            await ImportSourceAsync(null, yaml);
            Require(_model.Subscriptions.Count == count + 1 && _model.Subscriptions.Any(record =>
                record.Nodes.Count == 1 && record.Name != "unsent name"), "Separate local import consumed a draft name or failed.");
            Require(SubscriptionNameBox.Text == "unsent name" && SubscriptionTextBox.Text == "unsent text" &&
                SubscriptionUrlBox.Text == "https://example.invalid/synthetic-qr", "Global import erased an unrelated draft.");
        }
        MessageClose_Click(this, new RoutedEventArgs());
        // Capture each hierarchy, including the expanded form in the compact local fixture.
        if (fixture != "local") CloseImport_Click(CloseImportButton, new RoutedEventArgs());
        await Task.Delay(120); RootGrid.UpdateLayout();
        foreach (var button in new[] { LibraryToolsButton, RefreshRemoteButton, AddSubscriptionButton, EmptyAddButton, CloseImportButton })
        {
            // A child can be Visible beneath a collapsed ancestor.
            if (!Shown(button) || button.ActualWidth <= 1 || (button == EmptyAddButton && !Shown(LibraryFirstImport)) ||
                (button == CloseImportButton && !Shown(ImportPanel))) continue;
            var point = button.TransformToVisual(SubscriptionsPanel).TransformPoint(new global::Windows.Foundation.Point());
            Require(point.X >= -1 && point.X + button.ActualWidth <= SubscriptionsPanel.ActualWidth + 1, "Library action was clipped: " + button.Name);
        }
        File.WriteAllText(capture + ".library.txt", $"PASS {fixture}: initial action hierarchy, focus return, preserved drafts, invalid import, QR preview, visible-action bounds; records={count}, titleWidth={SubscriptionsPanel.ActualWidth:F0}.");
    }
}
