using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private string _defaultNodeGroups = "";
    private (string Encoded,string Profile,string[] Members,bool Valid)? _groupCache;
    private (string[] Members,bool Valid) ReadGroupForDisplay(string profileId)
    {
        if (_groupCache is { } prior && prior.Profile==profileId && prior.Encoded==_defaultNodeGroups)
            return (prior.Members,prior.Valid);
        string[] members; bool valid;
        try { members=DefaultNodeSubset.ForProfile(_defaultNodeGroups,profileId);valid=true; }
        catch(InvalidDataException){members=[];valid=false;}
        _groupCache=(_defaultNodeGroups,profileId,members,valid);
        return(members,valid);
    }
    private string[] DraftGroupForDisplay()
    {
        if (RoutingSelector.SelectedIndex == (int)RoutingMode.Direct || ChainToggle.IsOn ||
            NodeComboBox.SelectedItem is ProxyNode || _missingFixedNodeId is not null ||
            SubscriptionComboBox.SelectedItem is not SubscriptionRecord profile) return [];
        return ReadGroupForDisplay(profile.Id).Members; // actual preflight never ignores invalid saved groups
    }

    private void UpdateDefaultGroupDetail()
    {
        if (!_initialized || _closed || DefaultGroupRow is null) return;
        UpdateNamedGroupDetail();
        if (SubscriptionComboBox.SelectedItem is not SubscriptionRecord profile) { DefaultGroupRow.Detail=""; return; }
        var (selected,valid)=ReadGroupForDisplay(profile.Id);
        if(!valid){DefaultGroupRow.Detail=L.T("节点组待检查");return;}
        if (selected.Length==0) { DefaultGroupRow.Detail=L.T("全部节点"); return; }
        var missing=selected.Any(id=>profile.Nodes.All(n=>n.Id!=id));
        DefaultGroupRow.Detail=missing ? L.T("有成员不可用") : L.F($"限定 {selected.Length} 个节点");
    }

    private async void EditDefaultGroup_Click(object sender,RoutedEventArgs e)
    {
        if (_closed||_shuttingDown||_busy||!_dataLoaded||!_model.LibraryViewUsable||RootGrid.XamlRoot is null)return;
        if (SubscriptionComboBox.SelectedItem is not SubscriptionRecord profile || !_model.IsCurrentProfileReference(profile))
        { Toast(L.T("请先选择订阅"),MessageKind.Info);return; }
        await RunCancellableAsync(async token=>
        {
            var original=_defaultNodeGroups;
            string[] previous;
            bool invalid=false;
            try { previous=DefaultNodeSubset.ForProfile(original,profile.Id); }
            catch(InvalidDataException){previous=[];invalid=true;}
            var selected=new ListView { SelectionMode=ListViewSelectionMode.Multiple, ItemsSource=profile.Nodes,
                DisplayMemberPath="DisplayName", Height=300, MinWidth=260 };
            var prior=previous.ToHashSet(StringComparer.Ordinal);
            foreach(var node in profile.Nodes.Where(n=>prior.Contains(n.Id)))selected.SelectedItems.Add(node);
            var panel=new StackPanel {Spacing=10};
            panel.Children.Add(new TextBlock { Text=profile.Name,TextWrapping=TextWrapping.Wrap });
            panel.Children.Add(new TextBlock {Text=L.T(invalid ? "旧节点组数据无法读取。保存将重建该设置。":
                "选择 2 至 16 个节点，仅限制此订阅的默认自动出口。固定节点、链式代理及独立分流规则不受影响。故障切换沿订阅原有顺序。"),TextWrapping=TextWrapping.Wrap});
            panel.Children.Add(selected);
            var count=new TextBlock {TextWrapping=TextWrapping.Wrap};panel.Children.Add(count);
            var dialog=new ContentDialog {Title=L.T("默认自动节点组"),Content=panel,CloseButtonText=L.T("取消"),
                PrimaryButtonText=L.T("保存"),SecondaryButtonText=L.T("使用全部节点"),DefaultButton=ContentDialogButton.Close,
                XamlRoot=RootGrid.XamlRoot,RequestedTheme=RootGrid.ActualTheme};
            void Validate()
            {
                count.Text=L.F($"已选 {selected.SelectedItems.Count} 个节点");
                dialog.IsPrimaryButtonEnabled=selected.SelectedItems.Count is >=2 and <=DefaultNodeSubset.MaxMembers;
            }
            selected.SelectionChanged+=(_,_)=>Validate();Validate();
            // Both explicit actions are mutually exclusive; old source data is
            // not silently repaired just because the chooser was opened.
            var answer=await ShowCancellableOperationAsync(dialog,token);
            if(token.IsCancellationRequested||answer==ContentDialogResult.None||_closed||_shuttingDown||
                !_model.LibraryViewUsable||original!=_defaultNodeGroups||!_model.IsCurrentProfileReference(profile)||
                !ReferenceEquals(SubscriptionComboBox.SelectedItem,profile))return;
            var ids=answer==ContentDialogResult.Secondary ? Array.Empty<string>() :
                selected.SelectedItems.OfType<ProxyNode>().Where(node=>profile.Nodes.Contains(node)).Select(node=>node.Id).ToArray();
            if(answer==ContentDialogResult.Primary&&(ids.Length is <2 or >DefaultNodeSubset.MaxMembers))return;
            _defaultNodeGroups=DefaultNodeSubset.Update(invalid?"":original,profile.Id,ids);
            if(!TrySavePreferences()){_defaultNodeGroups=original;UpdateDefaultGroupDetail();return;}
            MarkSettingsDirty();UpdateDefaultGroupDetail();UpdateDashboard();
        });
    }
}
