namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionEditSourceTests
{
    private static SubscriptionRecord Record(string source)=>new()
    {Id="fixture",Name="Fixture",Source=source,Payload="",ProviderYaml=""};

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData(" ")]
    [InlineData("http://fixture.invalid/new")]
    [InlineData("ftp://fixture.invalid/new")]
    [InlineData("invalid scheme")]
    [InlineData("https://")]
    [InlineData("https://synthetic-user:synthetic-password@fixture.invalid/sub")]
    [InlineData("https://fixture.invalid/path#synthetic-fragment")]
    [InlineData("https://localhost/sub")]
    [InlineData("https://nested.localhost/sub")]
    [InlineData("https://local-host.local/sub")]
    [InlineData("https://fixture.invalid:0/sub")]
    [InlineData("https://fixture.invalid:65536/sub")]
    public void ExistingRemoteNeverFallsBackToLocalProviderForInvalidEdit(string? proposed)
    {
        var old=Record("https://fixture.invalid/sub");
        var e=Assert.Throws<InvalidDataException>(()=>SubscriptionImporter.ResolveEditedRemoteSource(old,proposed));
        Assert.DoesNotContain("synthetic-password",e.Message);
        Assert.DoesNotContain("synthetic-fragment",e.Message);
        Assert.Equal("https://fixture.invalid/sub",old.Source);
    }

    [Theory]
    [InlineData("https://fixture.invalid/new","https://fixture.invalid/new")]
    [InlineData("  https://fixture.invalid/new  ","https://fixture.invalid/new")]
    [InlineData("HTTPS://FIXTURE.INVALID/new","https://fixture.invalid/new")]
    [InlineData("https://fixture.invalid:8443/sub?fixture=1","https://fixture.invalid:8443/sub?fixture=1")]
    [InlineData("https://fixture.invalid/sub?x=%2F","https://fixture.invalid/sub?x=%2F")]
    [InlineData("https://fixture.invalid:443","https://fixture.invalid/")]
    public void ValidRemoteUsesCanonicalExistingDownloaderUri(string proposed,string canonical)
        =>Assert.Equal(canonical,SubscriptionImporter.ResolveEditedRemoteSource(Record("https://fixture.invalid/sub"),proposed));

    [Theory]
    [InlineData("fixture.yaml")]
    [InlineData("fixture file.yaml ")]
    [InlineData("clipboard://manual")]
    [InlineData("clipboard://manual/00000000000000000000000000000001")]
    public void OnlyExactlyUnchangedLocalSourceMayKeepLocalBody(string local)
    {
        var record=Record(local);
        Assert.Null(SubscriptionImporter.ResolveEditedRemoteSource(record,local));
        Assert.Throws<InvalidDataException>(()=>SubscriptionImporter.ResolveEditedRemoteSource(record,local+"different"));
        Assert.Throws<InvalidDataException>(()=>SubscriptionImporter.ResolveEditedRemoteSource(record,"http://fixture.invalid/new"));
        Assert.Equal("https://fixture.invalid/new",SubscriptionImporter.ResolveEditedRemoteSource(record," https://fixture.invalid/new "));
        Assert.Equal(local,record.Source);
    }

    [Fact]
    public void ExistingHttpsLengthPolicyRemainsInForce()
    {
        var uri="https://fixture.invalid/"+new string('x',8192);
        Assert.Throws<InvalidDataException>(()=>SubscriptionImporter.ResolveEditedRemoteSource(Record("https://fixture.invalid/sub"),uri));
    }

    [Fact]
    public void ExistingMalformedRemoteCanStillBeCorrectedToValidNewSource()
    {
        var record=Record("https://");
        Assert.Throws<InvalidDataException>(()=>SubscriptionImporter.ResolveEditedRemoteSource(record,record.Source));
        Assert.Equal("https://fixture.invalid/new",SubscriptionImporter.ResolveEditedRemoteSource(record,"https://fixture.invalid/new"));
    }
}
