using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _savedRouteFilterScheduled;

    private void SavedRouteSearch_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_initialized && _dataLoaded && !_closed && !_shuttingDown) ApplySavedRouteSearch();
    }

    private void ClearSavedRouteSearch_Click(object sender, RoutedEventArgs e)
    {
        if (!_initialized || !_dataLoaded || _closed || _shuttingDown) return;
        SavedRouteSearchBox.Text = "";
        SavedRouteSearchBox.Focus(FocusState.Programmatic);
    }

    private bool CanActOnSavedRoute(WindowsAppRoute row) =>
        SavedRouteSearch.CanAct(row, _model.AppRoutes, SavedRouteSearchBox.Text);

    private bool CanDeleteSavedRoute(WindowsAppRoute row) =>
        SavedRouteSearch.CanDelete(row, _model.AppRoutes, SavedRouteSearchBox.Text);

    // Collection and route-label publication can happen in a durable writer's
    // event chain. Defer binding work and coalesce an entire label refresh,
    // rather than rebuilding in each row's PropertyChanged callback.
    private void ScheduleSavedRouteSearch()
    {
        if (!_initialized || !_dataLoaded || _closed || _shuttingDown || _savedRouteFilterScheduled) return;
        _savedRouteFilterScheduled = true;
        try
        {
            if (!DispatcherQueue.TryEnqueue(() =>
            {
                _savedRouteFilterScheduled = false;
                if (!_closed && !_shuttingDown && _dataLoaded) ApplySavedRouteSearch();
            })) _savedRouteFilterScheduled = false;
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { _savedRouteFilterScheduled = false; }
    }

    private void ApplySavedRouteSearch()
    {
        try
        {
            var routes = _model.AppRoutes;
            var rawQuery = SavedRouteSearchBox.Text;
            var term = SavedRouteSearch.Normalize(rawQuery);
            var searching = term.Length != 0;
            var source = RouteListView.ItemsSource;
            var total = routes.Count;
            int shown;
            if (!searching)
            {
                // Keep the original live binding and ordering when unfiltered.
                // No unnecessary ItemsSource reset or duplicated route objects.
                if (!ReferenceEquals(source, routes)) RouteListView.ItemsSource = routes;
                shown = total;
            }
            else
            {
                var filtered = SavedRouteSearch.Filter(routes, term);
                if (source is not WindowsAppRoute[] previous ||
                    !previous.SequenceEqual(filtered, ReferenceEqualityComparer.Instance))
                    RouteListView.ItemsSource = filtered;
                shown = filtered.Length;
            }

            RouteListView.Visibility = shown > 0 ? Visibility.Visible : Visibility.Collapsed;
            SavedRouteSearchSurface.Visibility = total > 0 || rawQuery.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
            ClearSavedRouteSearchButton.Visibility = rawQuery.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
            SavedRouteSearchCount.Visibility = searching ? Visibility.Visible : Visibility.Collapsed;
            SavedRouteSearchCount.Text = searching ? L.F($"匹配 {shown} / {total} 条规则") : "";
            SavedRouteSearchEmpty.Visibility = searching && shown == 0 ? Visibility.Visible : Visibility.Collapsed;
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            // Presentation failures must not surface as failed durable writes.
            // A stale row cannot pass either exact edit or deletion check.
            if (!_closed && !_shuttingDown)
                Toast(L.T("分流搜索未能刷新。请清除搜索后重试。"), MessageKind.Warning);
        }
    }
}
