using System.Net;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionHttpEvidenceTests
{
    private const string Source = "https://fixture.invalid/sub?token=synthetic-only";
    private const string Child = "https://fixture.invalid/child";
    private const string Old = "proxies: [{name: old, type: http, server: example.com, port: 80}]";

    [Theory]
    [InlineData(401)]
    [InlineData(403)]
    [InlineData(404)]
    [InlineData(410)]
    [InlineData(429)]
    [InlineData(408)]
    [InlineData(500)]
    [InlineData(502)]
    [InlineData(503)]
    [InlineData(504)]
    [InlineData(304)]
    public async Task RealHttpResponseIsNotAnInvalidConfiguration(int status)
    {
        using var handler=new Reply(_ => new((HttpStatusCode)status) { Content = new StringContent("synthetic-body-must-not-be-reported") });
        using var http=new HttpClient(handler);
        using var importer=new SubscriptionImporter(http,(_,_)=>throw new InvalidOperationException("Unexpected DNS"));
        var old=importer.ImportText("fixture",Source,Old);var before=JsonSerializer.Serialize(old);
        var result=await RemoteProfileFetch.FetchAsync(importer,old,CancellationToken.None);
        Assert.Null(result.Candidate);
        Assert.Equal(before,JsonSerializer.Serialize(old));
        Assert.Single(handler.Requests);
        // Actual HTTP response is not a malformed YAML/JSON/proxy payload.
        Assert.Equal(ProfileRefreshResult.RemoteHttpFailure,result.OutcomeWithoutReview);
        Assert.Equal(status, result.HttpFailure?.Status);
        Assert.DoesNotContain("fixture.invalid",result.HttpFailure!.Describe("en"));
        Assert.DoesNotContain("synthetic-body",result.HttpFailure.Describe("zh-CN"));
    }

    [Fact]
    public async Task UnrequestedPartialContentCannotBecomeACompleteReplacementCandidate()
    {
        // A valid YAML subset with one proxy is still not a complete response.
        using var handler = new Reply(_ => {
            var response = new HttpResponseMessage(HttpStatusCode.PartialContent) { Content = new StringContent(Old.Replace("old", "subset")) };
            response.Content.Headers.ContentRange = new System.Net.Http.Headers.ContentRangeHeaderValue(0, 79, 8192);
            return response;
        });
        using var http = new HttpClient(handler);
        using var importer = new SubscriptionImporter(http, (_, _) => throw new InvalidOperationException("Unexpected DNS"));
        var old = importer.ImportText("fixture", Source, Old);
        var result = await RemoteProfileFetch.FetchAsync(importer, old, CancellationToken.None);
        Assert.Null(result.Candidate);
        Assert.Equal(ProfileRefreshResult.RemoteHttpFailure, result.OutcomeWithoutReview);
        Assert.Equal(206, result.HttpFailure?.Status);
        Assert.Single(handler.Requests);
    }

    [Theory]
    [InlineData(401, "Subscription access denied", "订阅访问受限")]
    [InlineData(403, "Subscription access denied", "订阅访问受限")]
    [InlineData(404, "Subscription address unavailable", "订阅地址不可用")]
    [InlineData(410, "Subscription address unavailable", "订阅地址不可用")]
    [InlineData(429, "Too many requests", "请求过于频繁")]
    [InlineData(408, "Server timed out", "服务器响应超时")]
    [InlineData(503, "Subscription server error", "订阅服务器异常")]
    [InlineData(504, "Server timed out", "服务器响应超时")]
    [InlineData(206, "Incomplete subscription response", "订阅响应不完整")]
    [InlineData(304, "Subscription HTTP error", "订阅 HTTP 响应未成功")]
    public void ShortAndDetailedPresentationAreLocalizedAndPreserveExactNumericStatus(int status,string en,string zh)
    {
        var failure=new SubscriptionHttpFailure(status,null);
        Assert.Equal($"{en} (HTTP {status})",failure.ShortText("en"));
        Assert.Equal($"{zh} (HTTP {status})",failure.ShortText("zh-CN"));
        Assert.StartsWith(failure.ShortText("en"), failure.Describe("en"));
        Assert.StartsWith(failure.ShortText("zh-CN"), failure.Describe("zh-CN"));
    }

    [Theory]
    [InlineData(429,"60",null,60)]
    [InlineData(503,"120",null,120)]
    [InlineData(429,"Tue, 01 Dec 2026 12:00:00 GMT",null,3600)]
    [InlineData(429,"0",null,-1)]
    [InlineData(429,"-1",null,-1)]
    [InlineData(429,"3.5",null,-1)]
    [InlineData(429,"99999999999999999999999999",null,-1)]
    [InlineData(429,"31536001",null,-1)]
    [InlineData(429,"Mon, 30 Nov 2026 12:00:00 GMT",null,-1)]
    [InlineData(429,"9999", "60",-1)]
    [InlineData(429,"60","60",-1)]
    [InlineData(403,"60",null,-1)]
    [InlineData(502,"60",null,-1)]
    [InlineData(503,"https://secret.invalid",null,-1)]
    [InlineData(429,"60, 90",null,-1)]
    public void RetryAfterIsStrictBoundedFutureMetadataAndOnlyForRelevantHttpStatuses(int status,string raw,string? second,int seconds)
    {
        var received=new DateTimeOffset(2026,12,1,11,0,0,TimeSpan.Zero);
        using var response=new HttpResponseMessage((HttpStatusCode)status);
        Assert.True(response.Headers.TryAddWithoutValidation("Retry-After",second is null ? [raw] : new[]{raw,second}));
        var evidence=SubscriptionHttpFailure.FromResponse(response,received);
        Assert.Equal(status,evidence.Status);
        Assert.Equal(seconds<0 ? (DateTimeOffset?)null : received.AddSeconds(seconds),evidence.RetryAtUtc);
        Assert.DoesNotContain("secret.invalid",evidence.Describe("en"));
        if(seconds>0) Assert.Contains("Server suggested earliest retry",evidence.Describe("en"));
        else Assert.DoesNotContain("Server suggested earliest retry",evidence.Describe("en"));
    }

    [Fact]
    public async Task ChildProviderHttpFailureDoesNotProducePartialCandidateOrLeakChildUrl()
    {
        using var handler=new Reply(request=>request.RequestUri!.AbsolutePath=="/sub"
            ? new(HttpStatusCode.OK){Content=new StringContent($"proxy-providers: {{ child: {{ type: http, url: '{Child}' }} }}")}
            : new(HttpStatusCode.ServiceUnavailable){Content=new StringContent("private body"),Headers={RetryAfter=new System.Net.Http.Headers.RetryConditionHeaderValue(TimeSpan.FromSeconds(23))}});
        using var http=new HttpClient(handler);using var importer=new SubscriptionImporter(http);
        var old=importer.ImportText("fixture",Source,Old);
        var result=await RemoteProfileFetch.FetchAsync(importer,old,CancellationToken.None);
        Assert.Equal(new[]{"/sub","/child"},handler.Requests);
        Assert.Null(result.Candidate);
        Assert.Equal(ProfileRefreshResult.RemoteHttpFailure,result.OutcomeWithoutReview);
        var failure=Assert.IsType<SubscriptionHttpFailure>(result.HttpFailure);
        Assert.Equal(503,failure.Status);
        Assert.NotNull(failure.RetryAtUtc);
        Assert.DoesNotContain(Child,failure.Describe("en"));
    }

    [Fact]
    public async Task ManualImportOrEditGetsSafeTypedErrorAndDoesNotReadErrorBody()
    {
        // Body would throw if the importer attempted to read it.
        using var handler=new Reply(_=>new(HttpStatusCode.TooManyRequests){Content=new PoisonContent()});
        using var http=new HttpClient(handler);using var importer=new SubscriptionImporter(http);
        var error=await Assert.ThrowsAsync<SubscriptionHttpFailureException>(()=>importer.ImportUrlAsync("fixture",Source));
        Assert.Equal(HttpStatusCode.TooManyRequests,error.StatusCode);
        Assert.Equal(429,error.Failure.Status);Assert.Single(handler.Requests);
        Assert.DoesNotContain("synthetic-only",error.Message);
        Assert.DoesNotContain("fixture.invalid",error.Message);
    }

    [Theory]
    [InlineData(300)]
    [InlineData(301)]
    [InlineData(302)]
    [InlineData(303)]
    [InlineData(307)]
    [InlineData(308)]
    public async Task ActualRedirectStillValidatesAndFetchesOneCompleteBody(int status)
    {
        using var handler=new Reply(request=>request.RequestUri!.AbsolutePath=="/sub"
            ? new((HttpStatusCode)status){Headers={Location=new Uri(Child)},Content=new PoisonContent()}
            : new(HttpStatusCode.OK){Content=new StringContent(Old)});
        using var http=new HttpClient(handler);using var importer=new SubscriptionImporter(http);
        var result=await importer.ImportUrlAsync("fixture",Source);
        Assert.Single(result.Nodes);Assert.Equal(new[]{"/sub","/child"},handler.Requests);
    }

    [Theory]
    [InlineData(302,null,"http-failure")]
    [InlineData(302,"http://fixture.invalid/child","invalid-profile")]
    [InlineData(302,"https://localhost/child","invalid-profile")]
    [InlineData(304,"https://fixture.invalid/child","http-failure")]
    [InlineData(305,"https://fixture.invalid/child","http-failure")]
    [InlineData(306,"https://fixture.invalid/child","http-failure")]
    public async Task InvalidRedirectOrNonRedirectStatusNeverCausesUnexpectedSecondRequest(int status,string? destination,string outcome)
    {
        using var handler=new Reply(_=>new((HttpStatusCode)status){Headers={Location=destination is null?null:new Uri(destination)},Content=new PoisonContent()});
        using var http=new HttpClient(handler);using var importer=new SubscriptionImporter(http);
        var old=importer.ImportText("fixture",Source,Old);
        var result=await RemoteProfileFetch.FetchAsync(importer,old,CancellationToken.None);
        Assert.Null(result.Candidate);Assert.Single(handler.Requests);
        Assert.Equal(outcome=="http-failure"?ProfileRefreshResult.RemoteHttpFailure:ProfileRefreshResult.InvalidProfile,result.OutcomeWithoutReview);
        Assert.Equal(outcome=="http-failure"?(int?)status:null,result.HttpFailure?.Status);
    }

    [Fact]
    public async Task CallerCancellationNeverBecomesTerminalHttpFailureReceipt()
    {
        using var cancel=new CancellationTokenSource();
        using var handler=new Reply(_=>{cancel.Cancel();return new(HttpStatusCode.TooManyRequests);});
        using var http=new HttpClient(handler);using var importer=new SubscriptionImporter(http);
        var old=importer.ImportText("fixture",Source,Old);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>RemoteProfileFetch.FetchAsync(importer,old,cancel.Token));
        Assert.Single(handler.Requests);
    }

    [Fact]
    public void ExactFailureReportIsTransientLocalizedAndRetiredOnNextAttemptOrResult()
    {
        using var importer=new SubscriptionImporter();
        var old=importer.ImportText("fixture",Source,Old);
        var before=JsonSerializer.Serialize(old);
        var status=new SubscriptionHttpFailure(429,DateTimeOffset.UnixEpoch.AddDays(1));
        var receipt=new ProfileRefreshReceipt(ProfileRefreshResult.RemoteHttpFailure,old,status);
        (var outcome,var subject)=receipt;
        Assert.Same(old,subject);
        var notifications=new List<string?>();
        old.PropertyChanged+=(_,args)=>notifications.Add(args.PropertyName);
        old.ReportRefresh(outcome,receipt.HttpFailure);
        Assert.Contains("HTTP 429",old.Meta);
        Assert.Contains("HTTP 429",old.RefreshStatusHelp!);
        Assert.Equal(old.RefreshStatusHelp,old.RefreshAccessibleHelp);
        Assert.Equal(before,JsonSerializer.Serialize(old));
        Assert.Contains(nameof(SubscriptionRecord.Meta),notifications);
        Assert.Contains(nameof(SubscriptionRecord.RefreshStatusHelp),notifications);
        old.RetireRefreshReport();
        Assert.DoesNotContain("429",old.Meta);
        Assert.Null(old.RefreshStatusHelp);Assert.Empty(old.RefreshAccessibleHelp);
        old.ReportRefresh(outcome,status);old.ReportRefresh(ProfileRefreshResult.Unchanged);
        Assert.DoesNotContain("429",old.Meta);Assert.Null(old.RefreshStatusHelp);
        Assert.Equal(before,JsonSerializer.Serialize(old));
    }

    [Fact]
    public async Task NewHttpFailureRetainsManualExactFailedOnlyRetryAndLegacyBatchClassification()
    {
        using var handler=new Reply(_=>new(HttpStatusCode.ServiceUnavailable));
        using var http=new HttpClient(handler);using var importer=new SubscriptionImporter(http);
        var old=importer.ImportText("fixture",Source,Old);
        var reported=new List<ProfileRefreshResult>();
        await ProfileRefresh.RunBatchAsync([old],async (row,token)=>{
            await importer.ImportUrlAsync(row.Name,row.Source,token);return ProfileRefreshResult.Updated;
        },(_,outcome)=>reported.Add(outcome),CancellationToken.None);
        Assert.Equal(new[]{ProfileRefreshResult.RemoteHttpFailure},reported);
        object generation=new();
        ProfileRetryAttempt[] attempts=[new(old,reported[0])];
        var offer=ProfileFailedRetry.Capture(generation,[old],attempts,true,false);
        Assert.Equal(new[]{old},offer.RemainingTargets(generation,[old],attempts,true,false));
        var replacement=importer.ImportText("replacement",Source,Old);
        Assert.Empty(offer.RemainingTargets(generation,[replacement],attempts,true,false));
        Assert.Single(handler.Requests); // no automatic background retry
    }

    private sealed class PoisonContent : HttpContent
    {
        protected override Task SerializeToStreamAsync(Stream stream,TransportContext? context) =>
            throw new InvalidOperationException("Error body must not be read");
        protected override bool TryComputeLength(out long length){length=0;return false;}
    }

    private sealed class Reply(Func<HttpRequestMessage,HttpResponseMessage> create) : HttpMessageHandler
    {
        internal List<string> Requests { get; }=[];
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            Assert.Equal(HttpMethod.Get,request.Method);
            Assert.Equal("https",request.RequestUri!.Scheme);
            Assert.Equal("fixture.invalid",request.RequestUri.Host);
            Requests.Add(request.RequestUri.AbsolutePath);
            return Task.FromResult(create(request));
        }
    }
}
