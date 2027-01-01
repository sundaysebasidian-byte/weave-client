using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private string? _namedDefaultId;
    private bool _namedGroupsDialogOpen;

    // Only a real explicit subscription/node choice retires the authored
    // default. Library refresh, row virtualization and language changes don't.
    private void ClearNamedDefaultForExplicitChoice()
    {
        if (_namedDefaultId is null) return;
        _namedDefaultId=null;
        _missingSubscriptionId=null;
        MarkSettingsDirty();
    }

    private sealed record GroupRow(NamedExitGroup Group,string Label);
    private sealed record MemberRow(NamedExitMember Member,string Label);
    private static TextBlock GroupHint(string text)=>new(){Text=text,TextWrapping=TextWrapping.Wrap};
    private static Button GroupButton(string text)=>new(){Content=text};
    private static string StrategyName(NamedExitStrategy value)=>L.T(value switch
    {
        NamedExitStrategy.Select=>"手动选择",
        NamedExitStrategy.Latency=>"最低延迟",
        NamedExitStrategy.Failover=>"故障转移",
        _=>"负载均衡"
    });
    private IReadOnlyList<NamedExitGroup>? _routeGroupChoicesSource;
    private void RefreshRouteNamedGroupChoices()
    {
        var source = _model.NamedGroups?.Groups;
        if (ReferenceEquals(source,_routeGroupChoicesSource)) return;
        _routeGroupChoicesSource = source;
        // A new immutable catalog invalidates any previous picker consent.
        RouteNamedGroupComboBox.ItemsSource = SavedRouteEditor.GroupChoices(source ?? []);
        RouteNamedGroupComboBox.SelectedItem = null;
        _routeLabels?.RefreshProfileLabels();
        if (_dataLoaded) RefreshServices();
    }

    // Availability belongs to the current UI action state, not the last
    // subscription selection notification. Imports publish their new library
    // while busy; clearing that busy state must re-enable this real row.
    private void SyncNamedGroupAvailability()
    {
        if(!_initialized||_closed||NamedGroupsRow is null)return;
        var available=CanChooseExit&&!_busy&&!_namedGroupsDialogOpen;
        if(NamedGroupsRow.IsEnabled!=available)NamedGroupsRow.IsEnabled=available;
    }
    private void UpdateNamedGroupDetail()
    {
        if(!_initialized||_closed||NamedGroupsRow is null)return;
        SyncNamedGroupAvailability();
        RefreshRouteNamedGroupChoices();
        var snapshot=_model.NamedGroups;
        NamedGroupsRow.Detail=snapshot is null?L.T("待检查"):L.F($"{snapshot.Groups.Length} 个策略组");
    }

    private async void OpenNamedGroups_Click(object sender,RoutedEventArgs e)=>await ManageNamedGroupsAsync();
    private async void OpenNamedGroupsFromExit_Click(object sender,RoutedEventArgs e)
    {
        ExitFlyout.Hide();
        await Task.Delay(100);
        await ManageNamedGroupsAsync();
    }
    private async Task ManageNamedGroupsAsync()
    {
        if(!CanChooseExit||_namedGroupsDialogOpen||_busy||RootGrid.XamlRoot is null)return;
        _namedGroupsDialogOpen=true;
        SyncNamedGroupAvailability();
        try
        {
            if(_model.NamedGroups is null)
            {
                // Explicit user opened this editor; one read-only retry, not
                // an attempt to clear a damaged independent store.
                await _model.ReloadNamedGroupsAsync();
            }
            while(!_closed&&!_shuttingDown&&_model.NamedGroups is { } snapshot)
            {
                var rows=snapshot.Groups.Select(g=>new GroupRow(g,g.Name+" · "+StrategyName(g.Strategy)+
                    " · "+L.F($"{g.Members.Length} 个成员"))).ToArray();
                var list=new ListView{ItemsSource=rows,DisplayMemberPath="Label",SelectionMode=ListViewSelectionMode.Single,MaxHeight=300};
                AutomationProperties.SetName(list,L.T("自定义策略组"));
                AutomationProperties.SetAutomationId(list,"NamedGroupCatalogList");
                if(_namedDefaultId is { } active)list.SelectedItem=rows.FirstOrDefault(r=>r.Group.Id==active);
                var hint=GroupHint(L.T("创建独立策略组，可引用不同订阅的节点或其他组。连接时保持明确的成员与顺序。"));
                var controls=new StackPanel{Orientation=Orientation.Horizontal,Spacing=8};
                var create=GroupButton(L.T("新建"));var edit=GroupButton(L.T("编辑"));var remove=GroupButton(L.T("删除"));
                AutomationProperties.SetAutomationId(create,"NamedGroupCreate");
                AutomationProperties.SetAutomationId(edit,"NamedGroupEdit");
                AutomationProperties.SetAutomationId(remove,"NamedGroupDelete");
                controls.Children.Add(create);controls.Children.Add(edit);controls.Children.Add(remove);
                var panel=new StackPanel{Spacing=12};panel.Children.Add(hint);panel.Children.Add(list);panel.Children.Add(controls);
                var dialog=new ContentDialog{Title=L.T("自定义策略组"),Content=panel,PrimaryButtonText=L.T("使用所选策略组"),
                    CloseButtonText=L.T("取消"),XamlRoot=RootGrid.XamlRoot,RequestedTheme=RootGrid.ActualTheme};
                var action="";
                void Update()
                {
                    var available=list.SelectedItem is GroupRow;
                    edit.IsEnabled=remove.IsEnabled=dialog.IsPrimaryButtonEnabled=available;
                    create.IsEnabled=rows.Length<NamedExitGroupGraph.MaxGroups;
                }
                Update();list.SelectionChanged+=(_,_)=>Update();
                create.Click+=(_,_)=>{action="create";dialog.Hide();};
                edit.Click+=(_,_)=>{action="edit";dialog.Hide();};
                remove.Click+=(_,_)=>{action="remove";dialog.Hide();};
                var result=await dialog.ShowAsync();
                if(_closed||_shuttingDown||!ReferenceEquals(snapshot,_model.NamedGroups))return;
                if(result==ContentDialogResult.Primary&&list.SelectedItem is GroupRow picked)
                {
                    if(ChainToggle.IsOn) { Toast(L.T("自定义策略组不能同时选择固定节点、链式代理或默认自动子集。"),MessageKind.Warning);continue; }
                    _=NamedExitGroupGraph.Resolve(snapshot.Groups,[picked.Group.Id],_model.Subscriptions.ToArray());
                    _namedDefaultId=picked.Group.Id;
                    SubscriptionComboBox.SelectedIndex=-1;NodeComboBox.SelectedItem=null;
                    _missingSubscriptionId=_missingFixedNodeId=null;
                    UpdateDashboard();MarkSettingsDirty();TrySavePreferences();return;
                }
                if(action=="create"||action=="edit"&&list.SelectedItem is GroupRow)
                {
                    var original=action=="edit"?((GroupRow)list.SelectedItem).Group:null;
                    var changed=await EditNamedGroupAsync(snapshot,original);
                    if(changed is null)continue;
                    NamedExitGroup[] desired=original is null?[..snapshot.Groups,changed]:snapshot.Groups.Select(g=>g.Id==changed.Id?changed:g).ToArray();
                    await _model.SaveNamedGroupsAsync(snapshot,desired,ReadPreferenceControls().SubscriptionId);
                    MarkSettingsDirty();UpdateDashboard();continue;
                }
                if(action=="remove"&&list.SelectedItem is GroupRow deleting)
                {
                    var confirm=new ContentDialog{Title=L.T("删除策略组"),Content=GroupHint(deleting.Group.Name),PrimaryButtonText=L.T("删除"),
                        CloseButtonText=L.T("取消"),XamlRoot=RootGrid.XamlRoot,RequestedTheme=RootGrid.ActualTheme};
                    if(await confirm.ShowAsync()!=ContentDialogResult.Primary)continue;
                    await _model.SaveNamedGroupsAsync(snapshot,snapshot.Groups.Where(g=>g.Id!=deleting.Group.Id).ToArray(),ReadPreferenceControls().SubscriptionId);
                    MarkSettingsDirty();UpdateDashboard();continue;
                }
                return;
            }
        }
        catch(Exception ex) when(ex is InvalidDataException or IOException or UnauthorizedAccessException or InvalidOperationException or System.Runtime.InteropServices.COMException)
        {if(!_closed&&!_shuttingDown)Toast(ex.Message,MessageKind.Warning);}
        finally{_namedGroupsDialogOpen=false;UpdateNamedGroupDetail();}
    }

    private async Task<NamedExitGroup?> EditNamedGroupAsync(NamedExitGroupSnapshot snapshot,NamedExitGroup? original)
    {
        var groups=snapshot.Groups;
        var name=new TextBox{Header=L.T("名称"),MaxLength=40,Text=original?.Name??""};
        AutomationProperties.SetAutomationId(name,"NamedGroupName");
        var strategy=new ComboBox{Header=L.T("策略"),HorizontalAlignment=HorizontalAlignment.Stretch,
            ItemsSource=Enum.GetValues<NamedExitStrategy>().Select(StrategyName).ToArray(),SelectedIndex=(int)(original?.Strategy??NamedExitStrategy.Failover)};
        var kind=new ComboBox{Header=L.T("成员类型"),HorizontalAlignment=HorizontalAlignment.Stretch,
            ItemsSource=new[]{L.T("订阅节点"),L.T("子策略组")},SelectedIndex=original?.Members[0].Kind==NamedExitMemberKind.Group?1:0};
        var query=new TextBox{PlaceholderText=L.T("搜索节点或策略组"),MaxLength=120};
        var candidates=new ListView{SelectionMode=ListViewSelectionMode.Single,DisplayMemberPath="Label",MaxHeight=148};
        AutomationProperties.SetName(candidates,L.T("可用成员"));
        AutomationProperties.SetAutomationId(candidates,"NamedGroupCandidates");
        var chosen=new ListView{SelectionMode=ListViewSelectionMode.Single,DisplayMemberPath="Label",MaxHeight=148};
        AutomationProperties.SetName(chosen,L.T("已选成员与顺序"));
        AutomationProperties.SetAutomationId(chosen,"NamedGroupMembers");
        var profiles=SavedRouteEditor.GroupNodeLabels(_model.Subscriptions);
        var nodeLabels=profiles.ToDictionary(p=>p.Id,p=>p.Nodes,StringComparer.Ordinal);
        string MemberName(NamedExitMember member) => member.Kind==NamedExitMemberKind.Group
            ? groups.FirstOrDefault(g=>g.Id==member.GroupId)?.Name ?? L.T("成员不可用")
            : nodeLabels.GetValueOrDefault(member.SubscriptionId!)?.Value.GetValueOrDefault(member.NodeId!) ?? L.T("成员不可用");
        var members=original?.Members.ToList()??new List<NamedExitMember>();
        var selection=original?.Selection;
        var add=GroupButton(L.T("添加成员"));var up=GroupButton(L.T("上移"));var down=GroupButton(L.T("下移"));var remove=GroupButton(L.T("移除成员"));var select=GroupButton(L.T("设为手动出口"));
        AutomationProperties.SetAutomationId(strategy,"NamedGroupStrategy");
        AutomationProperties.SetAutomationId(kind,"NamedGroupMemberKind");
        AutomationProperties.SetAutomationId(query,"NamedGroupMemberSearch");
        AutomationProperties.SetAutomationId(add,"NamedGroupAdd");
        AutomationProperties.SetAutomationId(up,"NamedGroupUp");
        AutomationProperties.SetAutomationId(down,"NamedGroupDown");
        AutomationProperties.SetAutomationId(remove,"NamedGroupRemove");
        AutomationProperties.SetAutomationId(select,"NamedGroupSelect");
        var row1=new StackPanel{Orientation=Orientation.Horizontal,Spacing=8};row1.Children.Add(add);
        var row2=new FlowPanel();foreach(var child in new[]{up,down,remove,select})row2.Children.Add(child);
        var preview=GroupHint("");
        var validation=GroupHint("");
        validation.Visibility=Visibility.Collapsed;
        AutomationProperties.SetAutomationId(validation,"NamedGroupValidation");
        var body=new StackPanel{Spacing=8};foreach(var child in new FrameworkElement[]{validation,name,strategy,kind,query,candidates,row1,chosen,row2,preview})body.Children.Add(child);
        var scroll=new ScrollViewer{Content=body,MaxHeight=520,VerticalScrollBarVisibility=ScrollBarVisibility.Auto};
        AutomationProperties.SetAutomationId(scroll,"NamedGroupEditorScroll");
        var dialog=new ContentDialog{Title=L.T("编辑策略组"),Content=scroll,PrimaryButtonText=L.T("保存"),
            CloseButtonText=L.T("取消"),XamlRoot=RootGrid.XamlRoot,RequestedTheme=RootGrid.ActualTheme};
        NamedExitMember? ActiveSelection() => strategy.SelectedIndex==(int)NamedExitStrategy.Select ? selection : null;
        void RefreshCandidates()
        {
            kind.IsEnabled=members.Count==0;
            var nested=kind.SelectedIndex==1;var text=query.Text.Trim();
            IEnumerable<MemberRow> source=nested
                ? groups.Where(g=>g.Id!=original?.Id&&g.Name.Contains(text,StringComparison.OrdinalIgnoreCase))
                    .Select(g=>new MemberRow(NamedExitMember.Group(g.Id),g.Name)).Where(row=>!members.Contains(row.Member))
                : SavedRouteEditor.GroupNodeCandidates(profiles,members,text).Select(n=>new MemberRow(n.Member,n.Label));
            var available=source.Take(301).ToArray();
            var priorCandidate=(candidates.SelectedItem as MemberRow)?.Member;
            candidates.ItemsSource=available.Take(300).ToArray();
            if(priorCandidate is not null)candidates.SelectedItem=((MemberRow[])candidates.ItemsSource).FirstOrDefault(r=>r.Member==priorCandidate);
            var max=nested?NamedExitGroupGraph.MaxChildren:NamedExitGroupGraph.MaxMembers;
            preview.Text=L.F($"{members.Count} / {max} 个成员")+(available.Length>300?" · "+L.T("请输入筛选词查看更多成员"):"");
            RefreshButtons();
        }
        void RefreshSave()
        {
            validation.Visibility=Visibility.Collapsed;
            dialog.IsPrimaryButtonEnabled=name.Text.Trim().Length>0&&members.Count>0&&strategy.SelectedIndex is >=0 and <4&&
                (strategy.SelectedIndex!=(int)NamedExitStrategy.Select||selection is not null&&members.Contains(selection));
        }
        void RefreshMembers()
        {
            var selected=chosen.SelectedItem as MemberRow;
            var active=ActiveSelection();
            chosen.ItemsSource=members.Select(m=>new MemberRow(m,(m==active?"✓ ":"")+MemberName(m))).ToArray();
            if(selected is not null)chosen.SelectedItem=((MemberRow[])chosen.ItemsSource).FirstOrDefault(r=>r.Member==selected.Member);
            RefreshSave();
            RefreshButtons();
        }
        void Update()
        {
            RefreshCandidates();
            RefreshMembers();
        }
        void RefreshButtons()
        {
            var max=kind.SelectedIndex==1?NamedExitGroupGraph.MaxChildren:NamedExitGroupGraph.MaxMembers;
            var picked=chosen.SelectedItem as MemberRow;
            var index=picked is null?-1:members.IndexOf(picked.Member);
            add.IsEnabled=members.Count<max&&candidates.SelectedItem is MemberRow;
            remove.IsEnabled=index>=0;
            up.IsEnabled=index>0;
            down.IsEnabled=index>=0&&index<members.Count-1;
            select.IsEnabled=strategy.SelectedIndex==(int)NamedExitStrategy.Select&&index>=0;
        }
        // User must remove existing members before changing the source kind;
        // changing the drop-down must never silently discard chosen identities.
        kind.SelectionChanged+=(_,_)=>{if(members.Count>0){var expected=members[0].Kind==NamedExitMemberKind.Group?1:0;if(kind.SelectedIndex!=expected){kind.SelectedIndex=expected;return;}}Update();};
        query.TextChanged+=(_,_)=>RefreshCandidates();name.TextChanged+=(_,_)=>RefreshSave();
        candidates.SelectionChanged+=(_,_)=>RefreshButtons();chosen.SelectionChanged+=(_,_)=>RefreshButtons();
        strategy.SelectionChanged+=(_,_)=>RefreshMembers();
        add.Click+=(_,_)=>{if(candidates.SelectedItem is MemberRow row&&!members.Contains(row.Member)&&members.Count<(kind.SelectedIndex==1?NamedExitGroupGraph.MaxChildren:NamedExitGroupGraph.MaxMembers)){members.Add(row.Member);Update();}};
        remove.Click+=(_,_)=>{if(chosen.SelectedItem is MemberRow row){members.Remove(row.Member);if(selection==row.Member)selection=null;Update();}};
        void Move(int direction){if(chosen.SelectedItem is not MemberRow row)return;var i=members.IndexOf(row.Member);var j=i+direction;if(i<0||j<0||j>=members.Count)return;(members[i],members[j])=(members[j],members[i]);RefreshMembers();}
        up.Click+=(_,_)=>Move(-1);down.Click+=(_,_)=>Move(1);
        select.Click+=(_,_)=>{if(chosen.SelectedItem is MemberRow row){selection=row.Member;RefreshMembers();}};
        NamedExitGroup? draft=null;
        dialog.PrimaryButtonClick+=(sender,args)=>
        {
            var group=new NamedExitGroup(original?.Id??NamedExitGroupGraph.NewId(),name.Text.Trim(),
                (NamedExitStrategy)strategy.SelectedIndex,members.ToArray(),ActiveSelection());
            NamedExitGroup[] desired=original is null?[..groups,group]:groups.Select(x=>x.Id==group.Id?group:x).ToArray();
            try
            {
                _=NamedExitGroupGraph.Resolve(desired,[group.Id],_model.Subscriptions.ToArray());
                draft=group;
            }
            catch(InvalidDataException error)
            {
                args.Cancel=true;
                validation.Text=error.Message;
                validation.Visibility=Visibility.Visible;
                scroll.ChangeView(null,0,null,true);
            }
        };
        Update();
        if(await dialog.ShowAsync()!=ContentDialogResult.Primary)return null;
        if(!ReferenceEquals(snapshot,_model.NamedGroups))throw new IOException(L.T("策略组已变化，请重新打开后再保存。"));
        return draft;
    }
}
