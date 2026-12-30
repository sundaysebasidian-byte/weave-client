using System.Globalization;
using System.Net;
using System.Net.Http.Headers;

namespace Weave.Windows.Core;

// Safe, ephemeral HTTP evidence only. No request URL, header/body text,
// credential, exception details or provider identity is retained.
internal sealed record SubscriptionHttpFailure(int Status, DateTimeOffset? RetryAtUtc)
{
    internal static SubscriptionHttpFailure FromResponse(HttpResponseMessage response, DateTimeOffset receivedAt)
    {
        var status = (int)response.StatusCode;
        var now = receivedAt.ToUniversalTime();
        DateTimeOffset? retryAt = null;
        if (status is 429 or 503 && response.Headers.NonValidated.TryGetValues("Retry-After", out var entries))
        {
            // Do not merge conflicting headers or parse arbitrary long strings.
            // Only show a plausible future hint (up to one year), never clamp
            // or schedule a request from an out-of-range response.
            var values = entries.Take(2).ToArray();
            if (values is [{ Length: > 0 and <= 128 } raw] && !raw.Any(char.IsControl) &&
                RetryConditionHeaderValue.TryParse(raw, out var condition))
            {
                if (condition.Date is { } date && date > now && date - now <= TimeSpan.FromDays(365))
                    retryAt = date.ToUniversalTime();
                else if (condition.Delta is { } delta && delta > TimeSpan.Zero &&
                    delta <= TimeSpan.FromDays(365) && delta <= DateTimeOffset.MaxValue - now)
                    retryAt = now.Add(delta);
            }
        }
        return new(status, retryAt);
    }

    internal string ShortText(string language) => L.Translate(Status switch
    {
        206 => "订阅响应不完整",
        401 or 403 or 407 => "订阅访问受限",
        404 or 410 => "订阅地址不可用",
        429 => "请求过于频繁",
        408 or 504 => "服务器响应超时",
        >= 500 and <= 599 => "订阅服务器异常",
        _ => "订阅 HTTP 响应未成功",
    }, language) + $" (HTTP {Status.ToString(CultureInfo.InvariantCulture)})";

    internal string Describe(string language)
    {
        var advice = L.Translate(Status switch
        {
            206 => "服务器仅返回部分内容，未使用为完整订阅。请重新获取完整订阅。",
            401 or 403 or 407 => "请检查订阅链接的访问权限。",
            404 or 410 => "请核对订阅链接是否仍有效。",
            429 => "订阅服务器限制请求频率，请稍后手动重试。",
            408 or 504 => "订阅服务器响应超时，请稍后手动重试。",
            >= 500 and <= 599 => "订阅服务器返回错误，请稍后手动重试。",
            _ => "服务器未返回可用的订阅响应，请检查链接或服务状态。",
        }, language);
        var text = ShortText(language) + "\n" + advice;
        if (RetryAtUtc is { } at)
            text += "\n" + L.Translate("服务器建议最早重试时间", language) + ": " +
                at.ToLocalTime().ToString("g", CultureInfo.GetCultureInfo(language == "en" ? "en-US" : "zh-CN"));
        return text;
    }
}

// A received non-success HTTP status is distinct from DNS/transport failure
// and from successfully downloaded but invalid subscription content.
internal sealed class SubscriptionHttpFailureException(SubscriptionHttpFailure failure)
    : HttpRequestException(failure.Describe(L.Language), null, (HttpStatusCode)failure.Status)
{
    internal SubscriptionHttpFailure Failure { get; } = failure;
}
