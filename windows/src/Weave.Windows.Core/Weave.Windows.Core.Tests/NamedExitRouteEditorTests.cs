namespace Weave.Windows.Core.Tests;

public sealed class NamedExitRouteEditorTests
{
    [Fact]
    public void NamedSavedRouteUsesExactCurrentIdentityAndRejectsDeletedOrStaleConsent()
    {
        var importer=new SubscriptionImporter();
        var record=importer.ImportText("A","","proxies:\n  - {name: A, type: trojan, server: a.example.com, port: 443, password: synthetic}\n");
        var member=NamedExitMember.Node(record.Id,record.Nodes[0].Id);
        var group=new NamedExitGroup(NamedExitGroupGraph.NewId(),"Policy",NamedExitStrategy.Select,[member],member);
        var original=new WindowsAppRoute{ProcessName="test.exe",DisplayName="Test",Target=RouteTarget.Block()};
        Assert.True(SavedRouteEditor.TryReplacement(original,[original],4,null,null,[record],out var next,group,[group]));
        Assert.Equal(RouteKind.NamedGroup,next!.Target.Kind);
        Assert.Same(group,SavedRouteEditor.Initial(next,[record],[group]).Named);
        Assert.False(SavedRouteEditor.TryTarget(4,null,null,[record],out _,group,[group with {Name="Changed"}]));
        Assert.False(SavedRouteEditor.TryTarget(4,null,null,[],out _,group,[group]));
        Assert.False(SavedRouteEditor.TryTarget(4,null,null,[record],out _,group,[]));
        Assert.False(SavedRouteEditor.TryReplacement(next,[next],4,null,null,[record],out _,group,[group]));
        Assert.Equal(RouteLabelState.NamedGroup,new RouteTargetLabelCatalog([record],[group]).Resolve(next.Target).State);
        Assert.Equal(RouteLabelState.MissingGroup,new RouteTargetLabelCatalog([record],[]).Resolve(next.Target).State);
    }
}
