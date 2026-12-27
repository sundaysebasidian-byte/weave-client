namespace Weave.Windows.Core.Tests;

public sealed class PrivacySessionLeaseTests
{
    private sealed class Model
    {
        internal ConnectionEndpoint? Endpoint = new(43210, false, new Dictionary<string,int>());
        internal long Revision = 7;
        internal bool Connected = true, Preview, Owner = true;
        internal long ReadRevision() => Revision;
        internal ConnectionEndpoint? ReadEndpoint() => Endpoint;
        internal bool Eligible() => PrivacySessionLease.Eligible(Endpoint, Connected, Preview);
        internal bool Accept(PrivacySessionLease lease, bool granted = true) =>
            lease.AcceptConsent(granted, Owner, ReadRevision, ReadEndpoint, Eligible);
        internal bool Use(PrivacySessionLease lease) => lease.RequireActive(Owner, ReadRevision, ReadEndpoint, Eligible);
        internal PrivacySessionLease Lease(CancellationToken token = default) => new(Endpoint!, Revision, token);
    }

    [Theory]
    [InlineData(0, true, false, false)]
    [InlineData(65536, true, false, false)]
    [InlineData(43210, true, true, false)]
    [InlineData(43210, false, false, false)]
    [InlineData(1, true, false, true)]
    [InlineData(65535, true, false, true)]
    public void OnlyRealConnectedUsableEndpointCanBeginPrivacyLab(int port,bool connected,bool preview,bool eligible)
    {
        Assert.Equal(eligible,PrivacySessionLease.Eligible(new(port,false,new Dictionary<string,int>()),connected,preview));
        Assert.False(PrivacySessionLease.Eligible(null,connected,preview));
    }

    [Theory]
    [InlineData("close")]
    [InlineData("revision")]
    [InlineData("endpoint")]
    [InlineData("disconnect")]
    [InlineData("owner")]
    [InlineData("preview")]
    [InlineData("window")]
    public async Task LateTemplateReadNeverNavigatesAfterOwnerOrNetworkRetires(string cause)
    {
        var model=new Model();using var window=new CancellationTokenSource();using var lease=model.Lease(window.Token);
        Assert.True(model.Accept(lease));
        var started=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release=new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        int navigations=0,prepares=0;
        var pending=lease.NavigateTemplateAsync(async token=>{started.TrySetResult();return await release.Task;},
            html=>{prepares++;return html+" localized";},()=>model.Use(lease),html=>navigations++);
        await started.Task;
        switch(cause)
        {
            case "close":lease.Retire();break;
            case "revision":model.Revision++;break;
            case "endpoint":model.Endpoint=model.Endpoint! with {};break;
            case "disconnect":model.Connected=false;break;
            case "owner":model.Owner=false;break;
            case "preview":model.Preview=true;break;
            case "window":window.Cancel();break;
        }
        release.SetResult("synthetic html");
        Assert.False(await pending);
        Assert.Equal(0,navigations);Assert.Equal(0,prepares);
        Assert.False(model.Use(lease));
    }

    [Fact]
    public async Task MutationDuringLocalizationStillCannotNavigate()
    {
        var model=new Model();using var lease=model.Lease();Assert.True(model.Accept(lease));int navigations=0;
        Assert.False(await lease.NavigateTemplateAsync(_=>Task.FromResult("synthetic"),html=>{model.Revision++;return html;},
            ()=>model.Use(lease),_=>navigations++));
        Assert.Equal(0,navigations);
    }

    [Fact]
    public async Task ActualOwnedCurrentTemplateNavigatesOnceWithPreparedText()
    {
        var model=new Model();using var lease=model.Lease();Assert.True(model.Accept(lease));
        var passed=new List<string>();int reads=0;
        Assert.True(await lease.NavigateTemplateAsync(token=>{reads++;Assert.False(token.IsCancellationRequested);return Task.FromResult("synthetic");},
            text=>text+" localized",()=>model.Use(lease),passed.Add));
        Assert.Equal(1,reads);Assert.Equal("synthetic localized",Assert.Single(passed));
    }

    [Fact]
    public async Task AlreadyRetiredDoesNotReadOrLocalizeOrNavigate()
    {
        var model=new Model();using var lease=model.Lease();Assert.True(model.Accept(lease));lease.Retire();
        Assert.False(await lease.NavigateTemplateAsync(_=>throw new Exception("no read"),_=>throw new Exception("no prepare"),
            ()=>model.Use(lease),_=>throw new Exception("no navigation")));
    }

    [Theory]
    [InlineData(false,false,"about:blank",false)]
    [InlineData(false,true,"about:blank",false)]
    [InlineData(false,true,"https://browserleaks.com/dns",false)]
    [InlineData(true,false,"about:blank",true)]
    [InlineData(true,true,"about:blank",true)]
    [InlineData(true,true,"https://browserleaks.com/dns",true)]
    [InlineData(true,true,"https://browserleaks.com/dns/",true)]
    [InlineData(true,false,"https://browserleaks.com/dns",false)]
    [InlineData(true,true,"http://browserleaks.com/dns",false)]
    [InlineData(true,true,"https://browserleaks.com/not-dns",false)]
    [InlineData(true,true,"https://browserleaks.example/dns",false)]
    [InlineData(true,true,"file:///dns",false)]
    public void TopLevelNavigationRequiresActiveConsentAndOriginalUriScope(bool active,bool dns,string uri,bool permitted)=>
        Assert.Equal(permitted,PrivacySessionLease.AllowsNavigation(active,dns,uri));

    [Fact]
    public void StaleConsentCannotBecomeActiveEvenIfEndpointPortMatches()
    {
        var model=new Model();using var lease=model.Lease();
        model.Endpoint=model.Endpoint! with {};
        Assert.False(model.Accept(lease));Assert.True(lease.IsRetired);Assert.False(model.Use(lease));
    }

    [Fact]
    public void CanceledConsentNeverAllowsBrowserActions()
    {
        var model=new Model();using var lease=model.Lease();
        Assert.False(model.Accept(lease,false));Assert.False(model.Use(lease));Assert.True(lease.Token.IsCancellationRequested);
    }

    [Fact]
    public void QueuedModelNotificationForCurrentNewOwnerDoesNotRetireCurrentSession()
    {
        var model=new Model();using var lease=model.Lease();Assert.True(model.Accept(lease));
        Assert.True(lease.CheckCurrent(model.ReadRevision,model.ReadEndpoint,model.Eligible));
        Assert.True(model.Use(lease));Assert.False(lease.IsRetired);
        model.Revision++;
        Assert.False(lease.CheckCurrent(model.ReadRevision,model.ReadEndpoint,model.Eligible));
        model.Revision--;
        Assert.False(model.Use(lease));Assert.True(lease.IsRetired);
    }

    [Fact]
    public void NetworkRevisionDuringSnapshotObservationFailsClosed()
    {
        var model=new Model();using var lease=model.Lease();Assert.True(model.Accept(lease));
        Assert.False(lease.RequireActive(true,model.ReadRevision,()=>{model.Revision++;return model.Endpoint;},model.Eligible));
        Assert.True(lease.Token.IsCancellationRequested);
    }

    [Fact]
    public void OldPanelRetirementCannotReactivateOrAffectFreshPanel()
    {
        var model=new Model();using var old=model.Lease();Assert.True(model.Accept(old));old.Retire();
        using var fresh=model.Lease();Assert.True(model.Accept(fresh));
        Assert.False(model.Use(old));Assert.False(model.Accept(old));Assert.True(model.Use(fresh));
    }
}
