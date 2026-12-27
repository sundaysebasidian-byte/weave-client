namespace Weave.Windows.Core;

// Dispatcher-owned, one consent and one browser panel. Same endpoint identity
// but a changed network revision is not the consented session. No polling,
// external request, browser instance or profile belongs to this state helper.
internal sealed class PrivacySessionLease : IDisposable
{
    private enum Phase { Pending, Active, Retired }
    private readonly DiagnosticEvidenceIdentity _identity;
    private readonly CancellationTokenSource _life;
    private readonly CancellationToken _token;
    private Phase _phase;
    private bool _disposed;

    internal PrivacySessionLease(ConnectionEndpoint endpoint, long revision, CancellationToken windowLife)
    {
        _identity = new(endpoint, revision);
        _life = CancellationTokenSource.CreateLinkedTokenSource(windowLife);
        _token = _life.Token;
    }

    internal CancellationToken Token => _token;
    internal bool IsRetired => _phase == Phase.Retired;
    internal bool IsActive => _phase == Phase.Active && !_token.IsCancellationRequested && !_disposed;
    internal static bool Eligible(ConnectionEndpoint? endpoint, bool connected, bool preview) =>
        connected && !preview && endpoint is { MixedPort: >= 1 and <= 65535 };

    // Reuse the existing bracketed revision + exact endpoint observation.
    internal bool CheckCurrent(Func<long> revision, Func<ConnectionEndpoint?> endpoint, Func<bool> eligible)
    {
        if (_disposed || IsRetired) return false;
        if (_token.IsCancellationRequested || !Eligible(_identity.Bundle, true, false) ||
            DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, _identity, revision, endpoint, eligible))
        {
            Retire();
            return false;
        }
        return !_token.IsCancellationRequested;
    }

    internal bool AcceptConsent(bool accepted, bool ownsDialog, Func<long> revision,
        Func<ConnectionEndpoint?> endpoint, Func<bool> eligible)
    {
        if (_phase != Phase.Pending) return false;
        if (!accepted || !ownsDialog || !CheckCurrent(revision, endpoint, eligible))
        {
            Retire();
            return false;
        }
        _phase = Phase.Active;
        return true;
    }

    internal bool RequireActive(bool ownsDialog, Func<long> revision, Func<ConnectionEndpoint?> endpoint, Func<bool> eligible)
    {
        if (_phase != Phase.Active || _disposed) return false;
        if (!ownsDialog || !CheckCurrent(revision, endpoint, eligible))
        {
            Retire();
            return false;
        }
        return IsActive;
    }

    // The actual WebView action must resume on its caller's dispatcher.
    // Cancellation is advisory to an in-flight reader; its late completion
    // never confers authority to navigate, even if it ignores the token.
    internal async Task<bool> NavigateTemplateAsync(Func<CancellationToken, Task<string>> read,
        Func<string, string> prepare, Func<bool> requireActive, Action<string> navigate)
    {
        if (!requireActive()) return false;
        var template = await read(Token);
        if (!requireActive()) return false;
        var html = prepare(template);
        if (!requireActive()) return false;
        navigate(html);
        return true;
    }

    internal static bool AllowsNavigation(bool active, bool dns, string uri)
    {
        // NavigateToString also uses about:blank; it may contain the lab's
        // script, so about:blank is not an exemption from consent ownership.
        if (!active) return false;
        return uri == "about:blank" || (dns && Uri.TryCreate(uri, UriKind.Absolute, out var parsed) &&
            parsed.Scheme == "https" && parsed.Host == "browserleaks.com" &&
            (parsed.AbsolutePath == "/dns" || parsed.AbsolutePath == "/dns/"));
    }

    internal void Retire()
    {
        if (IsRetired || _disposed) return;
        _phase = Phase.Retired;
        try { _life.Cancel(); }
        catch (AggregateException error)
        { System.Diagnostics.Debug.WriteLine("Privacy lab cancellation callback failed: " + error.GetType().Name); }
    }

    public void Dispose()
    {
        if (_disposed) return;
        Retire();
        _disposed = true;
        _life.Dispose();
    }
}
