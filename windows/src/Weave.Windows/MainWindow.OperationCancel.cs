using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    // A cancellable review can be open while ShutdownAsync awaits the
    // operation that owns it (including a scheduled subscription review).
    // Close only this exact owned native dialog, not a later modal; the
    // actual result is still denied after cancellation.
    private async Task<bool> ConfirmCancellableOperationAsync(ContentDialog dialog, CancellationToken token) =>
        await ShowCancellableOperationAsync(dialog,token) == ContentDialogResult.Primary;

    private async Task<ContentDialogResult> ShowCancellableOperationAsync(ContentDialog dialog, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        bool OwnsRoot() => !_closed && !_shuttingDown && RootGrid.XamlRoot is { } root &&
            ReferenceEquals(dialog.XamlRoot, root);
        if (!OwnsRoot()) return ContentDialogResult.None;
        var dispatcher = DispatcherQueue;
        bool closing = false, retired = false;
        void HideOwned()
        {
            if (retired || closing || OwnsRoot() && !token.IsCancellationRequested) return;
            try { dialog.Hide(); }
            catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        }
        void OnOpened(ContentDialog sender, ContentDialogOpenedEventArgs args) => HideOwned();
        void OnClosing(ContentDialog sender, ContentDialogClosingEventArgs args) => closing = true;
        dialog.Opened += OnOpened;
        dialog.Closing += OnClosing;
        try
        {
            using var registration = token.Register(() =>
            {
                try { dispatcher.TryEnqueue(HideOwned); }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
            });
            token.ThrowIfCancellationRequested();
            if (!OwnsRoot()) return ContentDialogResult.None;
            var result = await dialog.ShowAsync();
            token.ThrowIfCancellationRequested(); // primary arriving after cancel is never consent
            return OwnsRoot() ? result : ContentDialogResult.None;
        }
        finally
        {
            retired = true;
            dialog.Opened -= OnOpened;
            dialog.Closing -= OnClosing;
        }
    }

    private OperationCancellationTicket? _operationCancelTicket;
    private Button? _operationCancelButton;
    private TextBlock? _operationCancelLabel;
    private RoutedEventHandler? _operationCancelClick;

    private void PresentOperationCancellation(OperationCancellationTicket ticket)
    {
        if(_closed || _shuttingDown || !_initialized || !ReferenceEquals(ticket,_operationCancelTicket)) return;
        // A fresh control and an exact closure for each operation. A delayed
        // Click originating from a removed button cannot cancel a new token.
        var label=new TextBlock { FontSize=13, VerticalAlignment=VerticalAlignment.Center, Visibility=ThemeToggleLabel.Visibility };
        var content=new StackPanel { Orientation=Orientation.Horizontal, Spacing=8 };
        content.Children.Add(new FontIcon { Style=(Style)Application.Current.Resources["LineIcon"], Glyph="\uE029", FontSize=16 });
        content.Children.Add(label);
        var button=new Button { MinWidth=0, Padding=new Thickness(0), HorizontalAlignment=HorizontalAlignment.Stretch,
            Style=(Style)Application.Current.Resources["QuietPillButton"], Content=content };
        RoutedEventHandler click=(_,_)=>RequestOperationCancellation(ticket);
        _operationCancelButton=button;_operationCancelLabel=label;_operationCancelClick=click;
        button.Click+=click;
        OperationCancelSlot.Content=button;
        OperationCancelSlot.Visibility=Visibility.Visible;
        RefreshOperationCancellationLanguage();
    }

    private bool RequestOperationCancellation(OperationCancellationTicket ticket)
    {
        if(!ReferenceEquals(ticket,_operationCancelTicket) ||
           !ticket.Request(_operationCancellation,_closed||_shuttingDown)) return false;
        if(ReferenceEquals(ticket,_operationCancelTicket)) RefreshOperationCancellationLanguage();
        return true;
    }

    private void RefreshOperationCancellationLanguage()
    {
        if(_closed||_shuttingDown||_operationCancelTicket is not { } ticket||
           !ticket.Owns(_operationCancellation)||_operationCancelButton is not { } button||_operationCancelLabel is not { } label)return;
        label.Text=ticket.IsRequested?L.T("取消中"):L.T("取消");
        var name=ticket.IsRequested?L.T("正在请求取消当前操作"):L.T("取消当前操作 (Esc)");
        AutomationProperties.SetName(button,name);
        ToolTipService.SetToolTip(button,name);
        button.IsEnabled=!ticket.IsRequested;
    }

    private void RetireOperationCancellation(OperationCancellationTicket ticket)
    {
        if(!ReferenceEquals(ticket,_operationCancelTicket))return;
        _operationCancelTicket=null;
        if(_operationCancelButton is { } button)
        {
            if(_operationCancelClick is { } click)button.Click-=click;
            button.IsEnabled=false;
        }
        _operationCancelButton=null;_operationCancelLabel=null;_operationCancelClick=null;
        OperationCancelSlot.Content=null;
        OperationCancelSlot.Visibility=Visibility.Collapsed;
    }
}
