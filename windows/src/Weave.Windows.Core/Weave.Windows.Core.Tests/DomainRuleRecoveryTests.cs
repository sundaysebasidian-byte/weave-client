namespace Weave.Windows.Core.Tests;

public sealed class DomainRuleRecoveryTests
{
    private const string Saved="DOMAIN-SUFFIX,saved.example,DIRECT";
    private const string Draft="DOMAIN-SUFFIX,draft.example,PROXY";

    [Fact]
    public void RestoreReturnsExactSavedTextWithoutWritingOrMutatingCommitted()
    {
        var draft=new DomainRuleDraft();draft.Restore(Saved+"\r\n# note");
        var captured=draft.CaptureRestore(Draft);
        Assert.NotNull(captured);
        Assert.Equal(Saved+"\r\n# note",draft.ResolveRestore(captured,Draft));
        Assert.Equal(Saved+"\r\n# note",draft.Committed);
        Assert.True(draft.Differs(Draft)); // only the UI can actually replace its draft
    }

    [Fact]
    public void EmptyCommittedTextIsAValidRestoreNotCancellation()
    {
        var draft=new DomainRuleDraft();
        var capture=draft.CaptureRestore(Draft);
        Assert.NotNull(capture);
        Assert.Equal("",draft.ResolveRestore(capture,Draft));
        Assert.Equal("",draft.Committed);
    }

    [Theory]
    [InlineData("edited")]
    [InlineData("saved-changed")]
    [InlineData("already-restored")]
    [InlineData("line-ending-changed-after-consent")]
    public void StaleRestoreConfirmationCannotOverwriteLaterText(string change)
    {
        var draft=new DomainRuleDraft();draft.Restore(Saved);
        var capture=draft.CaptureRestore(Draft+"\n# note");
        Assert.NotNull(capture);
        var current=Draft+"\n# note";
        switch(change)
        {
            case "edited":current+=" updated";break;
            case "saved-changed":draft.Restore(Saved+"\n# new saved");break;
            case "already-restored":current=Saved;break;
            case "line-ending-changed-after-consent":current=current.Replace("\n","\r\n",StringComparison.Ordinal);break;
        }
        Assert.Null(draft.ResolveRestore(capture,current));
    }

    [Fact]
    public void EquivalentLineEndingsDoNotCreateRestoreOrDirtyChange()
    {
        var draft=new DomainRuleDraft();draft.Restore(Saved+"\r\n# note");
        Assert.False(draft.Differs(Saved+"\n# note"));
        Assert.Null(draft.CaptureRestore(Saved+"\n# note"));
        Assert.Null(draft.CaptureRestore(draft.Committed));
    }

    [Fact]
    public void InvalidLegacySavedTextIsNotSilentlyDeletedOrRewritten()
    {
        var draft=new DomainRuleDraft();draft.Restore("bad old rule");
        Assert.Throws<InvalidDataException>(()=>DomainRoute.Parse(draft.Committed));
        var capture=draft.CaptureRestore(Draft);Assert.NotNull(capture);
        Assert.Equal("bad old rule",draft.ResolveRestore(capture,Draft));
        Assert.Equal("bad old rule",draft.Committed);
        Assert.Equal(1,draft.ValidateAndSave(Draft,text=>text==Draft));
        Assert.Equal(Draft,draft.Committed);
    }

    [Theory]
    [InlineData(true,RoutingMode.Rule,RoutingMode.Rule,true)]
    [InlineData(true,RoutingMode.Rule,RoutingMode.Global,true)]
    [InlineData(true,RoutingMode.Global,RoutingMode.Rule,true)]
    [InlineData(true,RoutingMode.Direct,RoutingMode.Direct,false)]
    [InlineData(true,RoutingMode.Global,RoutingMode.Global,false)]
    [InlineData(true,RoutingMode.Direct,RoutingMode.Global,false)]
    [InlineData(true,RoutingMode.Global,RoutingMode.Direct,false)]
    [InlineData(false,RoutingMode.Rule,RoutingMode.Rule,false)]
    [InlineData(false,RoutingMode.Direct,RoutingMode.Rule,false)]
    public void ReconnectOnlyForChangedRuleModeInputs(bool changed,RoutingMode selected,RoutingMode applied,bool expected)
        =>Assert.Equal(expected,DomainRuleDraft.NeedsReconnect(changed,selected,applied));
}
