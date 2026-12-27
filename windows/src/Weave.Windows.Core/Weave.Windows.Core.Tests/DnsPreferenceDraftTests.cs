using Weave.Windows.Core;
using Xunit;

namespace Weave.Windows.Core.Tests;
public sealed class DnsPreferenceDraftTests
{
    const int Privacy = (int)DnsProfile.Privacy, Family = (int)DnsProfile.Family, Custom = (int)DnsProfile.Custom;
    [Fact]
    public void NewActiveInvalidDraftCannotReplaceSavedProfileAndEndpoint()
    {
        var saved = new DnsPreferenceSelection(Privacy, " legacy?# ");
        foreach (var text in new string?[]{null,"","https://resolver.invalid/dns-query?ignored=1","https://[::1]foo","tls://[fe80::1%25bad%2fzone]"})
        {
            Assert.False(DnsPreferenceDraft.CanConnect(Custom,text));
            Assert.Equal(saved,DnsPreferenceDraft.ForStorage(Custom,text,saved));
            Assert.True(DnsPreferenceDraft.CanConnect(Privacy,text));
        }
    }
    [Fact]
    public void LegacyInvalidActiveValueRetainsItsExactOriginalBytesAndMode()
    {
        var saved = new DnsPreferenceSelection(Custom, "  legacy?#  ");
        Assert.False(DnsPreferenceDraft.CanConnect(Custom,saved.Endpoint));
        Assert.Equal(saved,DnsPreferenceDraft.ForStorage(Custom,"legacy?#",saved));
        Assert.Equal(saved,DnsPreferenceDraft.ForStorage(Custom,"https://[::1]foo",saved));
        Assert.Equal("legacy?#",saved.Endpoint.Trim());
        Assert.Equal(new DnsPreferenceSelection(Family,saved.Endpoint),DnsPreferenceDraft.ForStorage(Family,"legacy?#",saved));
    }
    [Fact]
    public void InactiveUnchangedInvalidTextIsKeptAndAnExplicitInactiveEditRemainsInert()
    {
        var saved = new DnsPreferenceSelection(Privacy, " invalid query?# ");
        Assert.True(DnsPreferenceDraft.CanConnect(Family,"invalid query?#"));
        Assert.Equal(new DnsPreferenceSelection(Family,saved.Endpoint),DnsPreferenceDraft.ForStorage(Family,"invalid query?#",saved));
        Assert.Equal(new DnsPreferenceSelection(Family,"new invalid"),DnsPreferenceDraft.ForStorage(Family," new invalid ",saved));
    }
    [Fact]
    public void ValidCorrectionCanActivateCustomAndNormalizesOnlyOuterUiWhitespace()
    {
        var saved = new DnsPreferenceSelection(Privacy, "old invalid");
        foreach(var raw in new[]{"  https://resolver.invalid/dns%3Fquery%23tag  "," tls://[fe80::1%25en0]:853 ","https://resolver.invalid:443/"})
        {
            Assert.True(DnsPreferenceDraft.CanConnect(Custom,raw));
            Assert.Equal(new DnsPreferenceSelection(Custom,raw.Trim()),DnsPreferenceDraft.ForStorage(Custom,raw,saved));
        }
    }
    [Fact]
    public void InvalidNewEditDoesNotLoseLastValidCustomSelection()
    {
        var saved = new DnsPreferenceSelection(Custom, "https://resolver.invalid/dns-query");
        Assert.False(DnsPreferenceDraft.CanConnect(Custom,"https://resolver.invalid/%zz"));
        Assert.Equal(saved,DnsPreferenceDraft.ForStorage(Custom,"https://resolver.invalid/%zz",saved));
        Assert.Equal(new DnsPreferenceSelection(Custom,"tls://resolver.invalid"),DnsPreferenceDraft.ForStorage(Custom," tls://resolver.invalid ",saved));
    }
    [Fact]
    public void BlankInitialDraftCannotTurnDefaultPrivacyIntoInvalidCustom()
    {
        var defaults = new DnsPreferenceSelection(Privacy, "");
        Assert.Equal(defaults,DnsPreferenceDraft.ForStorage(Custom," ",defaults));
        Assert.True(DnsPreferenceDraft.CanConnect(Privacy," "));
        Assert.False(DnsPreferenceDraft.CanConnect(Custom," "));
    }
}
