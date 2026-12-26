using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;
using WinRT.Interop;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private async void ChooseExecutable_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || !_dataLoaded || _page != "2" || RejectUnavailableLibrary()) return;
        string? filled = null;
        await RunActionAsync(async () =>
        {
            if (!_dataLoaded || RejectUnavailableLibrary()) return;
            var draft = ProcessNameBox.Text;
            var selectedPath = DesktopFilePicker.Open(WindowNative.GetWindowHandle(this),
                L.T("Windows 程序\0*.exe\0\0"));
            if (selectedPath is null || !_dataLoaded || RejectUnavailableLibrary()) return;
            var name = ExecutableRouteDraft.NameFromSelectedPath(selectedPath);
            // Only the filename can enter the draft; never retain the selected path.
            selectedPath = null;
            var state = ExecutableRouteDraft.Assess(name, draft, _model.AppRoutes);
            if (state == ObservedRouteDraftState.Unavailable)
            {
                Toast(L.T("请选择有效的 .exe 程序文件名，不含逗号或控制字符。"), MessageKind.Warning);
                return;
            }
            if (state == ObservedRouteDraftState.AlreadySaved)
            {
                Toast(L.T("该程序名已有分流规则，草稿未改动。请先核对已保存的规则。"), MessageKind.Info);
                return;
            }

            if (state == ObservedRouteDraftState.ConfirmReplacement)
            {
                var confirmation = new ContentDialog
                {
                    Title = L.T("替换草稿进程名"),
                    Content = L.T("已有未保存的进程名。只替换进程名，当前出口和其他设置不变。"),
                    PrimaryButtonText = L.T("替换草稿进程名"),
                    CloseButtonText = L.T("取消"),
                    DefaultButton = ContentDialogButton.Close,
                    XamlRoot = RootGrid.XamlRoot,
                    RequestedTheme = RootGrid.ActualTheme,
                };
                if (await confirmation.ShowAsync() != ContentDialogResult.Primary) return;
            }

            // Modal consent covers only the captured draft and the unrouted basename.
            if (_closed || _page != "2" || !_dataLoaded || RejectUnavailableLibrary() || ProcessNameBox.Text != draft) return;
            var latest = ExecutableRouteDraft.Assess(name, ProcessNameBox.Text, _model.AppRoutes);
            if (latest == ObservedRouteDraftState.AlreadySaved)
            {
                Toast(L.T("该程序名已有分流规则，草稿未改动。请先核对已保存的规则。"), MessageKind.Info);
                return;
            }
            if (latest != ObservedRouteDraftState.Ready &&
                !(latest == ObservedRouteDraftState.ConfirmReplacement && state == ObservedRouteDraftState.ConfirmReplacement))
                return;
            ProcessNameBox.Text = filled = name!;
            Toast(L.T("已填入程序名。同名 .exe 共享该规则；选择出口并保存后，重新连接生效。"), MessageKind.Info);
        });

        // RunAction restores panel interaction first. Let the owned picker/dialog
        // release focus, and do not steal focus after later navigation or editing.
        if (filled is not null)
            DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
            {
                if (_closed || _page != "2" || !_dataLoaded || !_model.LibraryViewUsable || ProcessNameBox.Text != filled) return;
                RoutesPanel.UpdateLayout();
                ProcessNameBox.Focus(FocusState.Keyboard);
            });
    }
}
