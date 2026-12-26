// Test-only adapter for the previous synthetic MihomoController(HttpMessageHandler)
// architecture. Do not include in product binary. No real socket or upstream handler.
// Compile and execute only in future authorized isolated Windows QA build.
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading;
using System.Threading.Tasks;

internal sealed class BatchAControllerFixture : HttpMessageHandler
{
    internal const string ProxyLeaf = "weave-fixture::Test node";
    private const string FixtureSha256 = "8BBC69685F3D8520A43F0E4827DCFA6CCA9B69968843AE6AED75A3F415ED5612";
    internal sealed record Observation(long Seq, string Op, string Scenario, Guid? SyntheticId);
    private readonly object _gate = new();
    private readonly Dictionary<string, string> _scenarios;
    private readonly List<Observation> _observations = new();
    private readonly HashSet<Guid> _deleted = new();
    private string _scenario;
    private long _seq;
    private TaskCompletionSource<bool>? _holdNext;
    internal BatchAControllerFixture(string fixtureFile, string initial)
    {
        if (new FileInfo(fixtureFile).Length > 1024 * 1024) throw new InvalidDataException("QA fixture too large.");
        var bytes = File.ReadAllBytes(fixtureFile);
        if (bytes.Length > 1024 * 1024 || Convert.ToHexString(SHA256.HashData(bytes)) != FixtureSha256)
            throw new InvalidDataException("QA fixture hash mismatch.");
        using var document = JsonDocument.Parse(bytes);
        var root = document.RootElement;
        if (root.GetProperty("schema").GetString() != "weave-batch-a-fixture-v1" ||
            !root.GetProperty("synthetic").GetBoolean() ||
            root.GetProperty("proxyLeaf").GetString() != ProxyLeaf)
            throw new InvalidDataException("Not the pinned synthetic Batch A fixture.");
        _scenarios = root.GetProperty("scenarioPayloads").EnumerateObject()
            .ToDictionary(p => p.Name, p => p.Value.GetRawText(), StringComparer.Ordinal);
        if (!_scenarios.ContainsKey(initial)) throw new ArgumentException("Unknown QA scenario.");
        _scenario = initial;
    }
    // Explicit generation changes made by prior test-only driver, never by the native app.
    internal void SetScenario(string name)
    {
        lock (_gate)
        {
            if (!_scenarios.ContainsKey(name)) throw new ArgumentException("Unknown QA scenario.");
            _scenario = name; _deleted.Clear();
        }
    }
    internal Observation[] Requests()
    {
        lock (_gate) return _observations.ToArray();
    }
    internal TaskCompletionSource<bool> HoldNextConnectionsRead()
    {
        lock (_gate)
        {
            if (_holdNext is not null) throw new InvalidOperationException("Already armed.");
            return _holdNext = new(TaskCreationOptions.RunContinuationsAsynchronously);
        }
    }
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var uri = request.RequestUri;
        // Reject all non-loopback or query-bearing requests; the supplied HttpMessageHandler
        // never forwards any request, accepts no host config and records no header or URL.
        if (uri is null || !uri.IsAbsoluteUri || uri.Scheme != "http" ||
            uri.Host != "127.0.0.1" || uri.Query.Length != 0 ||
            uri.Fragment.Length != 0 || uri.UserInfo.Length != 0)
            return new HttpResponseMessage(HttpStatusCode.BadRequest);
        var path = uri.AbsolutePath;
        TaskCompletionSource<bool>? held = null;
        string? json = null;
        HttpStatusCode status = HttpStatusCode.NotFound;
        lock (_gate)
        {
            if (request.Method == HttpMethod.Get && path == "/traffic")
            {
                _observations.Add(new(++_seq, "traffic", _scenario, null));
                json = "{\"down\":0,\"up\":0}\n";
                status = HttpStatusCode.OK;
            }
            else if (request.Method == HttpMethod.Get && path == "/connections")
            {
                _observations.Add(new(++_seq, "GET connections", _scenario, null));
                var root = JsonNode.Parse(_scenarios[_scenario])!.AsObject();
                var rows = root["connections"]!.AsArray();
                for (int i = rows.Count - 1; i >= 0; --i)
                    if (Guid.TryParse(rows[i]?["id"]?.GetValue<string>(), out var id) && _deleted.Contains(id))
                        rows.RemoveAt(i);
                json = root.ToJsonString();
                status = HttpStatusCode.OK;
                held = _holdNext; _holdNext = null;
            }
            else if (request.Method == HttpMethod.Delete && path.StartsWith("/connections/", StringComparison.Ordinal))
            {
                var possible = path.Substring("/connections/".Length);
                using var document = JsonDocument.Parse(_scenarios[_scenario]);
                var known = Guid.TryParseExact(possible, "D", out var id) &&
                    document.RootElement.GetProperty("connections").EnumerateArray()
                      .Any(row => row.GetProperty("id").GetGuid() == id);
                // Never log arbitrary/untrusted request data, including unrecognized IDs.
                _observations.Add(new(++_seq, "DELETE connection", _scenario, known ? id : null));
                if (known && _deleted.Add(id)) status = HttpStatusCode.NoContent;
            }
            else
                _observations.Add(new(++_seq, "unexpected", _scenario, null));
        }
        // Capture GET body and generation before releasing the lock; a delayed GET
        // cannot silently switch to a newer synthetic fixture mid-flight.
        if (held is not null) await held.Task.WaitAsync(token).ConfigureAwait(false);
        token.ThrowIfCancellationRequested();
        var response = new HttpResponseMessage(status);
        if (json is not null) response.Content = new StringContent(json, Encoding.UTF8, "application/json");
        return response;
    }
}
