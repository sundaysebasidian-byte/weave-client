namespace Weave.Windows.Core;

/// <summary>The exact connection and revision that owned the diagnostic run.</summary>
internal sealed record DiagnosticEvidenceIdentity(ConnectionEndpoint Bundle, long Revision)
{
    // Callers can compare a coherently sampled state under their publication
    // lock. Reference identity, never record equality, owns the observation.
    internal bool Matches(ConnectionEndpoint? current, long revision, bool connected) =>
        connected && ReferenceEquals(Bundle, current) && revision == Revision;

    // Read the current model, not a delayed UI notification. The revision is monotonic and
    // read through Interlocked; the endpoint reference is published by a volatile field.
    // Reject a mismatch or missing identity; bracket the connection reads with revision reads.
    internal static bool IsHistoricalAtPreview(bool uiHistorical, bool hasEvidence,
        DiagnosticEvidenceIdentity? evidence, Func<long> readRevision,
        Func<ConnectionEndpoint?> readBundle, Func<bool> isConnected)
    {
        if (uiHistorical) return true;
        if (!hasEvidence) return false;
        if (evidence is null || readRevision() != evidence.Revision) return true;
        if (!ReferenceEquals(evidence.Bundle, readBundle()) || !isConnected()) return true;
        if (!ReferenceEquals(evidence.Bundle, readBundle()) || !isConnected()) return true;
        return readRevision() != evidence.Revision;
    }
}
