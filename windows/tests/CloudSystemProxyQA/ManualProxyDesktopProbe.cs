using System.ComponentModel;
using System.Diagnostics;
using System.Net.Http.Headers;
using System.Runtime.InteropServices;
using System.Text;

namespace Weave.Windows.Core.Tests;

// Source-preflight only. Must be rebound to independently approved disposable
// Windows ordinary-user identity/guardian before native activation.
internal static class ManualProxyDesktopProbe
{
    private static readonly bool NativeActivation = true;
    internal const string PublicDoH = "https://1.1.1.1/dns-query?name=example.com&type=A";
    private const uint PreconfigWithoutAutoProxy = 4;
    private const uint RequestFlagsOption = 23;
    private const uint ViaProxy = 0x00000004, CacheWriteDisabled = 0x00000040;
    private const uint ContentTypeQuery = 1, StatusNumberQuery = 19 | 0x20000000;
    private const uint RequestOptions = 0x80000000 | 0x04000000 | 0x00200000 |
                                        0x00080000 | 0x00040000 | 0x00000200;
    private const int MaxAnswer = 64 * 1024;
    internal sealed record Receipt(int Http, bool UsedManualProxy, bool FromCache, string[] PublicA, long ElapsedMs);

    // Uses the same independently verified public IPv4 DNS parser as the
    // previously passed shipping mixed-proxy canary; no arbitrary endpoint.
    internal static Receipt Validate(uint status, string? contentType, uint flags,
        bool expectedProxy, ReadOnlyMemory<byte> response, long elapsed,Action<string>? observeFailurePhase=null)
    {
        const string denied="Manual-system-proxy path proof rejected.";
        observeFailurePhase?.Invoke("response-status");
        if(status!=200||elapsed<0||elapsed>30_000)throw new InvalidDataException(denied);
        observeFailurePhase?.Invoke("response-media");
        if(!MediaTypeHeaderValue.TryParse(contentType,out var type)||
            !string.Equals(type.MediaType,"application/dns-json",StringComparison.OrdinalIgnoreCase)||
            type.Parameters.Count>1||type.Parameters.Any(parameter=>
                !string.Equals(parameter.Name,"charset",StringComparison.OrdinalIgnoreCase)||
                !string.Equals(parameter.Value?.Trim('"'),"utf-8",StringComparison.OrdinalIgnoreCase)))
            throw new InvalidDataException(denied);
        observeFailurePhase?.Invoke("response-flags-unknown");
        if((flags&~(ViaProxy|CacheWriteDisabled))!=0)throw new InvalidDataException(denied);
        observeFailurePhase?.Invoke("response-proxy-mismatch");
        if(((flags&ViaProxy)!=0)!=expectedProxy)throw new InvalidDataException(denied);
        observeFailurePhase?.Invoke("dns-answer");
        return new((int)status, expectedProxy, false, CloudPublicProxyTransitTests.ExactDns(response), elapsed);
    }

    // Neither this probe nor any test in this source-preflight executes a
    // native request. Actual use additionally needs separate test user,
    // same-user DPAPI guardian, and independently witnessed relay traffic.
    internal static Receipt Probe(bool expectedProxy,Action<string>? observeFailurePhase=null,Action<uint,uint,long>? observeNative=null)
    {
        observeFailurePhase?.Invoke("platform");
        if (!NativeActivation || !OperatingSystem.IsWindows())
            throw new InvalidOperationException("Inert manual proxy source; no native caller admitted.");
        IntPtr session = IntPtr.Zero, request = IntPtr.Zero;
        var watch = Stopwatch.StartNew();
        try
        {
            // PRECONFIG_WITH_NO_AUTOPROXY reads the account's actual manual
            // Internet Options. No explicit proxy URI, PAC/WPAD or override.
            observeFailurePhase?.Invoke("session");
            session = InternetOpenW("Weave-Cloud-Manual-Proxy-QA", PreconfigWithoutAutoProxy, null, null, 0);
            Require(session != IntPtr.Zero, "WinINet manual session");
            uint timeout = 10_000;
            observeFailurePhase?.Invoke("timeout");
            foreach (uint option in new uint[] { 2, 5, 6 })
                Require(InternetSetOptionW(session, option, ref timeout, 4), "WinINet session timeout");
            const string headers = "Accept: application/dns-json\r\nConnection: close\r\n";
            observeFailurePhase?.Invoke("fixed-url");
            request = InternetOpenUrlW(session, PublicDoH, headers, (uint)headers.Length, RequestOptions, UIntPtr.Zero);
            Require(request != IntPtr.Zero, "WinINet fixed TLS request");
            observeFailurePhase?.Invoke("status");
            uint size = 4, index = 0;
            Require(HttpQueryInfoNumber(request, StatusNumberQuery, out var status, ref size, ref index) && size == 4, "HTTP status number");
            observeFailurePhase?.Invoke("media");
            var content = new StringBuilder(256);
            size = (uint)(content.Capacity * sizeof(char)); index = 0;
            Require(HttpQueryInfoText(request, ContentTypeQuery, content, ref size, ref index) && size <= 512, "HTTP media type");
            observeFailurePhase?.Invoke("body");
            using var body = new MemoryStream();
            var buffer = new byte[4096];
            while (true)
            {
                Require(watch.ElapsedMilliseconds <= 30_000, "WinINet response deadline");
                observeFailurePhase?.Invoke("read");
            Require(InternetReadFile(request, buffer, (uint)buffer.Length, out var count) && count <= buffer.Length, "WinINet response read");
                if (count == 0) break;
                if (body.Length + count > MaxAnswer) throw new InvalidDataException("WinINet response cap.");
                body.Write(buffer, 0, checked((int)count));
            }
            observeFailurePhase?.Invoke("flags");
            size = 4;
            Require(InternetQueryOptionW(request, RequestFlagsOption, out var flags, ref size) && size == 4, "WinINet actual request flags");
            observeFailurePhase?.Invoke("validate");
            observeNative?.Invoke(status,flags,watch.ElapsedMilliseconds);
            return Validate(status, content.ToString(), flags, expectedProxy, body.ToArray(), watch.ElapsedMilliseconds,observeFailurePhase);
        }
        finally
        {
            if (request != IntPtr.Zero) InternetCloseHandle(request);
            if (session != IntPtr.Zero) InternetCloseHandle(session);
        }
        // The actual later child runner also has a hard process deadline,
        // so per-handle network timeouts cannot strand the guardian.
    }

    private static void Require(bool ok, string phase)
    {
        if (!ok) throw new Win32Exception(Marshal.GetLastWin32Error(), phase);
    }
    [DllImport("wininet.dll", CharSet = CharSet.Unicode, ExactSpelling = true, SetLastError = true)]
    private static extern IntPtr InternetOpenW(string agent, uint access, string? proxy, string? bypass, uint flags);
    [DllImport("wininet.dll", CharSet = CharSet.Unicode, ExactSpelling = true, SetLastError = true)]
    private static extern IntPtr InternetOpenUrlW(IntPtr session, string url, string headers, uint length, uint flags, UIntPtr context);
    [DllImport("wininet.dll", ExactSpelling = true, SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool InternetSetOptionW(IntPtr handle, uint option, ref uint value, uint bytes);
    [DllImport("wininet.dll", EntryPoint = "HttpQueryInfoW", ExactSpelling = true, SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool HttpQueryInfoNumber(IntPtr handle, uint query, out uint value, ref uint bytes, ref uint index);
    [DllImport("wininet.dll", EntryPoint = "HttpQueryInfoW", CharSet = CharSet.Unicode, ExactSpelling = true, SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool HttpQueryInfoText(IntPtr handle, uint query, StringBuilder value, ref uint bytes, ref uint index);
    [DllImport("wininet.dll", ExactSpelling = true, SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool InternetReadFile(IntPtr handle, [Out] byte[] buffer, uint bytes, out uint read);
    [DllImport("wininet.dll", ExactSpelling = true, SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool InternetQueryOptionW(IntPtr handle, uint option, out uint value, ref uint bytes);
    [DllImport("wininet.dll", ExactSpelling = true, SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool InternetCloseHandle(IntPtr handle);
}
