namespace Weave.Windows.Core.Tests;

public sealed class ConnectionInputPreflightTests
{
    private static SubscriptionRecord Import(string id,string type="http",string extra="")
    {
        using var importer=new SubscriptionImporter();
        return importer.ImportText(id,"https://"+id+".invalid/sub",
            $"proxies: [{{name: shared, type: {type}, server: {id}.invalid, port: 8080{extra}}}]");
    }
    private static WindowsAppRoute Rule(RouteTarget target,string process="fixture.exe")=>
        new(){ProcessName=process,DisplayName="Fixture",Target=target};
    private static WindowsNetworkOptions Options(RoutingMode mode=RoutingMode.Rule,SubscriptionRecord? entry=null,ProxyNode? node=null)=>
        new(){RoutingMode=mode,EnableTun=false,ChinaDirect=false,ChainEntrySubscriptionId=entry?.Id,ChainEntryNodeId=node?.Id};
    private static void Validate(IReadOnlyList<SubscriptionRecord> library,IReadOnlyList<WindowsAppRoute> routes,
        SubscriptionRecord? exit,ProxyNode? node,SubscriptionRecord? entry=null,ProxyNode? entryNode=null,
        bool chain=false,WindowsNetworkOptions? options=null)=>
        ConnectionInputPreflight.Validate(library,routes,exit,node,entry,entryNode,chain,options??Options());

    [Theory]
    [InlineData(RoutingMode.Rule)]
    [InlineData(RoutingMode.Global)]
    public void StartupAndTrayRecognizeNamedDefaultsWithoutBypassingValidation(RoutingMode mode)
    {
        var id = NamedExitGroupGraph.NewId();
        Assert.True(ConnectionInputPreflight.HasExitSelection(mode, null, id));
        Assert.True(ConnectionInputPreflight.HasExitSelection(mode, Import("alpha"), null));
        Assert.False(ConnectionInputPreflight.HasExitSelection(mode, null, null));
        Assert.True(ConnectionInputPreflight.HasExitSelection(RoutingMode.Direct, null, null));
        Assert.Throws<InvalidDataException>(() =>
            ConnectionInputPreflight.Validate([], [], null, null, null, null, false, Options(mode), id));
    }

    [Fact] public void ValidFixedAutomaticAndIndependentChainPreserveSameStableNodeIds()
    {
        var a=Import("alpha");var b=Import("beta");Assert.Equal(a.Nodes[0].Id,b.Nodes[0].Id);
        WindowsAppRoute[] routes=[Rule(RouteTarget.Fixed(b.Id,b.Nodes[0].Id)),Rule(RouteTarget.Direct(),"other.exe")];
        Validate([a,b],routes,a,a.Nodes[0]);
        Validate([a,b],routes,a,null);
        Validate([a,b],routes,a,a.Nodes[0],b,b.Nodes[0],true,Options(entry:b,node:b.Nodes[0]));
    }

    [Theory]
    [InlineData("missing")]
    [InlineData("replaced")]
    [InlineData("duplicate-profile")]
    [InlineData("foreign-node")]
    [InlineData("duplicate-node")]
    [InlineData("empty-profile")]
    [InlineData("invalid-provider-id")]
    public void InvalidExactExitIdentityIsRejected(string scenario)
    {
        var a=Import("alpha");var b=Import("beta");var old=Import("alpha");
        SubscriptionRecord? selected=a;ProxyNode? node=a.Nodes[0];SubscriptionRecord[] library=[a,b];
        switch(scenario)
        {
            case "missing":library=[b];break;
            case "replaced":library=[old,b];break;
            case "duplicate-profile":library=[a,old];break;
            case "foreign-node":node=b.Nodes[0];Assert.Equal(a.Nodes[0].Id,node.Id);break;
            case "duplicate-node":a.Nodes.Add(new(){Id=a.Nodes[0].Id,Name="dup",RawName="dup",Protocol="http",Index=1});break;
            case "empty-profile":a.Nodes.Clear();node=null;break;
            case "invalid-provider-id":
                selected=new(){Id="bad/id",Name="fixture",Source=a.Source,Payload=a.Payload,ProviderYaml=a.ProviderYaml,Nodes=a.Nodes};
                library=[selected];break;
        }
        Assert.Throws<InvalidDataException>(()=>Validate(library,[],selected,node));
    }

    [Theory]
    [InlineData("missing-entry")]
    [InlineData("missing-entry-node")]
    [InlineData("same-node")]
    [InlineData("auto-exit")]
    [InlineData("http-to-udp")]
    [InlineData("wrong-entry-ref")]
    [InlineData("wrong-entry-node-ref")]
    [InlineData("inconsistent-chain")]
    public void InvalidChainRejectedBeforeStopWithExistingCoreRules(string scenario)
    {
        var a=Import("alpha");var b=Import("beta");var udp=Import("udp","hysteria2",", password: test");
        SubscriptionRecord? exit=a,entry=b;ProxyNode? node=a.Nodes[0],entryNode=b.Nodes[0];bool chain=true;
        var opts=Options(entry:b,node:b.Nodes[0]);SubscriptionRecord[] library=[a,b,udp];
        switch(scenario)
        {
            case "missing-entry":entry=null;break;
            case "missing-entry-node":entryNode=null;break;
            case "same-node":entry=a;entryNode=a.Nodes[0];opts=Options(entry:a,node:entryNode);break;
            case "auto-exit":node=null;break;
            case "http-to-udp":exit=udp;node=udp.Nodes[0];break;
            case "wrong-entry-ref":entry=Import("beta");break;
            case "wrong-entry-node-ref":entryNode=a.Nodes[0];break;
            case "inconsistent-chain":opts=Options();break;
        }
        Assert.Throws<InvalidDataException>(()=>Validate(library,[],exit,node,entry,entryNode,chain,opts));
    }

    [Theory]
    [InlineData("missing-subscription")]
    [InlineData("missing-node")]
    [InlineData("invalid-process")]
    [InlineData("conflicting-target")]
    public void RuleModeUsesActualCompilerButOtherModesIgnoreDormantRules(string scenario)
    {
        var a=Import("alpha");
        WindowsAppRoute[] rules=scenario switch
        {
            "missing-subscription"=>[Rule(RouteTarget.Automatic("missing"))],
            "missing-node"=>[Rule(RouteTarget.Fixed(a.Id,"gone"))],
            "invalid-process"=>[Rule(RouteTarget.Block(),".exe")],
            _=>[Rule(RouteTarget.Block()),Rule(RouteTarget.Direct())],
        };
        Assert.Throws<InvalidDataException>(()=>Validate([a],rules,a,a.Nodes[0]));
        Validate([a],rules,a,a.Nodes[0],options:Options(RoutingMode.Global));
        Validate([],rules,null,null,options:Options(RoutingMode.Direct));
    }

    [Fact] public void DirectIgnoresInactiveChainAndRefsButStillRejectsActiveInvalidDns()
    {
        Validate([],[],null,null,null,null,true,Options(RoutingMode.Direct));
        var disabled=new WindowsNetworkOptions{RoutingMode=RoutingMode.Direct,DnsProfile=DnsProfile.Privacy,CustomDnsEndpoint="https://[::1]foo"};
        Validate([],[],null,null,options:disabled);
        var active=new WindowsNetworkOptions{RoutingMode=RoutingMode.Direct,DnsProfile=DnsProfile.Custom,CustomDnsEndpoint="https://[::1]foo"};
        Assert.Throws<InvalidDataException>(()=>Validate([],[],null,null,options:active));
    }

    [Fact] public void UnknownModeFailsClosedAndLocalizedFeedbackExists()
    {
        var a=Import("alpha");
        Assert.Throws<InvalidDataException>(()=>Validate([a],[],a,a.Nodes[0],options:Options((RoutingMode)99)));
        Assert.Equal("Invalid routing mode. Choose it again.",L.Translate("路由模式无效，请重新选择","en"));
    }
}
