using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private sealed record SettingsQuickFindIssue(string Query, string Language, SettingsQuickFindResult[] Results);

    private string? _settingsQuickFindLanguage;
    private string? _settingsQuickFindLiveText;
    private SettingsQuickFindIssue? _settingsQuickFindIssue;
    private long? _settingsQuickFindTextToken;
    private ContentControl? _settingsQuickFindAnchor;

    private void UpdateSettingsQuickFind(bool visible)
    {
        var box = SettingsQuickFind;
        var language = L.Language;
        if (!visible || box.Visibility != Visibility.Visible || _settingsQuickFindLanguage != language)
            ResetSettingsQuickFind(box);
        _settingsQuickFindLanguage = visible ? language : null;
        box.Visibility = visible ? Visibility.Visible : Visibility.Collapsed;
    }

    private bool SettingsQuickFindIsActive(AutoSuggestBox box) =>
        ReferenceEquals(box, SettingsQuickFind) && box.IsLoaded && _settingsQuickFindTextToken.HasValue &&
        _page == "3" && box.Visibility == Visibility.Visible && _settingsQuickFindLanguage == L.Language;

    private void SettingsQuickFind_Loaded(object sender, RoutedEventArgs args)
    {
        if (sender is not AutoSuggestBox box || !ReferenceEquals(box, SettingsQuickFind) ||
            _settingsQuickFindTextToken.HasValue) return;

        ResetSettingsQuickFind(box);
        _settingsQuickFindTextToken = box.RegisterPropertyChangedCallback(AutoSuggestBox.TextProperty, SettingsQuickFind_TextPropertyChanged);
    }

    private void SettingsQuickFind_Unloaded(object sender, RoutedEventArgs args)
    {
        if (sender is not AutoSuggestBox box || !ReferenceEquals(box, SettingsQuickFind) || box.IsLoaded) return;

        if (_settingsQuickFindTextToken is { } token)
        {
            _settingsQuickFindTextToken = null;
            box.UnregisterPropertyChangedCallback(AutoSuggestBox.TextProperty, token);
        }
        ResetSettingsQuickFind(box);
    }

    private void SettingsQuickFind_TextPropertyChanged(DependencyObject sender, DependencyProperty property)
    {
        if (sender is not AutoSuggestBox box || !SettingsQuickFindIsActive(box)) return;

        // Native filtering and click submission can be deferred. Invalidate on every actual text
        // change (including A → B → A) before a delayed choice can be submitted.
        _settingsQuickFindIssue = null;
        _settingsQuickFindLiveText = string.IsNullOrEmpty(box.Text) ? null : box.Text;
    }

    private bool TryDismissSettingsQuickFind()
    {
        var box = SettingsQuickFind;
        if (!SettingsQuickFindIsActive(box) || !box.IsSuggestionListOpen) return false;
        ResetSettingsQuickFind(box);
        return true;
    }

    private void SettingsQuickFind_PreviewKeyDown(object sender, KeyRoutedEventArgs args)
    {
        if (ReferenceEquals(sender, SettingsQuickFind) &&
            args.Key == global::Windows.System.VirtualKey.Escape && TryDismissSettingsQuickFind())
            args.Handled = true;
    }

    private void SettingsQuickFind_TextChanged(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs args)
    {
        if (!SettingsQuickFindIsActive(sender) || !args.CheckCurrent() ||
            args.Reason != AutoSuggestionBoxTextChangeReason.UserInput) return;

        var query = sender.Text;
        if (query.Length != 0 && !string.Equals(_settingsQuickFindLiveText, query, StringComparison.Ordinal)) return;

        var language = L.Language;
        var results = SettingsQuickFindIndex.Search(query, language);
        _settingsQuickFindIssue = results.Length == 0 ? null : new(query, language, results);
        sender.ItemsSource = results;
        sender.IsSuggestionListOpen = results.Length != 0;
    }

    private void SettingsQuickFind_QuerySubmitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs args)
    {
        if (!SettingsQuickFindIsActive(sender) || _settingsQuickFindLiveText is not { } query ||
            !string.Equals(query, sender.Text, StringComparison.Ordinal) ||
            !string.Equals(query, args.QueryText, StringComparison.Ordinal)) return;

        // A stock suggestion click is queued by WinUI. Do not reclaim focus if a newer
        // interaction already focused a different control in the ordinary window tree.
        if (args.ChosenSuggestion is SettingsQuickFindResult && SettingsQuickFindHasOutsidePageFocus(sender)) return;

        var language = L.Language;
        // A typed submission is synchronous and may precede the suggestions debounce.
        // An explicit item can be deferred; only its exact object in the latest list is eligible.
        SettingsQuickFindDestination? result = args.ChosenSuggestion switch
        {
            null => SettingsQuickFindIndex.Resolve(query, language, null),
            SettingsQuickFindResult choice when _settingsQuickFindIssue is { } issued &&
                issued.Query == query && issued.Language == language && issued.Results.Any(item => ReferenceEquals(item, choice))
                => choice.Destination,
            _ => null,
        };
        var target = result switch
        {
            SettingsQuickFindDestination.Appearance => SettingsAppearanceAnchor,
            SettingsQuickFindDestination.CloseBehavior => SettingsCloseBehaviorAnchor,
            SettingsQuickFindDestination.Language => SettingsLanguageAnchor,
            SettingsQuickFindDestination.Dns => SettingsDnsAnchor,
            SettingsQuickFindDestination.AppUpdates => SettingsUpdatesAnchor,
            _ => null,
        };
        if (target is null) return;

        ResetSettingsQuickFind(sender);
        if (!SettingsQuickFindIsActive(sender)) return;
        target.StartBringIntoView(new BringIntoViewOptions { AnimationDesired = false });
        // Focus a passive label, never a ListView item: WinUI single selection can follow focus.
        _settingsQuickFindAnchor = target;
        target.IsTabStop = true;
        if (!target.Focus(FocusState.Programmatic))
            ReleaseSettingsQuickFindAnchor();
    }

    private bool SettingsQuickFindHasOutsidePageFocus(AutoSuggestBox box)
    {
        if (RootGrid.XamlRoot is not { } root || !ReferenceEquals(root, box.XamlRoot) ||
            FocusManager.GetFocusedElement(root) is not UIElement focus) return false;

        // Search's template children are owned here; stock suggestions are in a separate Popup
        // focus tree. Block only a confirmed ordinary window control, not unknown focus.
        for (DependencyObject? element = focus; element is UIElement; element = VisualTreeHelper.GetParent(element))
        {
            if (ReferenceEquals(element, box)) return false;
            if (ReferenceEquals(element, RootGrid)) return true;
        }
        return false;
    }

    private void ResetSettingsQuickFind(AutoSuggestBox box)
    {
        _settingsQuickFindIssue = null;
        _settingsQuickFindLiveText = null;
        box.IsSuggestionListOpen = false;
        box.ItemsSource = null;
        box.Text = "";
        ReleaseSettingsQuickFindAnchor();
    }

    private void ReleaseSettingsQuickFindAnchor()
    {
        if (_settingsQuickFindAnchor is not { } anchor) return;
        _settingsQuickFindAnchor = null;
        anchor.IsTabStop = false;
    }

    private void SettingsQuickFindAnchor_LostFocus(object sender, RoutedEventArgs args)
    {
        if (sender is ContentControl anchor && ReferenceEquals(anchor, _settingsQuickFindAnchor) &&
            anchor.FocusState == FocusState.Unfocused)
            ReleaseSettingsQuickFindAnchor();
    }
}
