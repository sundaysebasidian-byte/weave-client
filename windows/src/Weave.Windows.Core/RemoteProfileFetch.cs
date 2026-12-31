namespace Weave.Windows.Core;

// A remote fetch/parse receipt is not a durable edit result. Only this direct
// call to the real importer is inside the remote-exception boundary. Callers
// must perform identity checks, review, persistence and publication afterwards;
// never wrap the latter in an exception-to-remote-failure catch.
internal sealed class RemoteProfileFetch
{
    // Exactly one arm is set. Parsed candidate does NOT mean Updated/Unchanged.
    internal SubscriptionRecord? Candidate { get; }
    internal ProfileRefreshResult? OutcomeWithoutReview { get; }
    internal SubscriptionHttpFailure? HttpFailure { get; }

    private RemoteProfileFetch(SubscriptionRecord candidate) => Candidate = candidate;
    private RemoteProfileFetch(ProfileRefreshResult outcome, SubscriptionHttpFailure? httpFailure = null)
    {
        OutcomeWithoutReview = outcome;
        HttpFailure = httpFailure;
    }

    internal static async Task<RemoteProfileFetch> FetchAsync(
        SubscriptionImporter importer, SubscriptionRecord submitted, CancellationToken token)
    {
        ArgumentNullException.ThrowIfNull(importer);
        ArgumentNullException.ThrowIfNull(submitted);
        token.ThrowIfCancellationRequested();
        if (!ProfileRefresh.CanRefresh(submitted))
            return new(ProfileRefreshResult.LocalFile);

        SubscriptionRecord candidate;
        try
        {
            candidate = await importer.ImportUrlAsync(submitted.Name, submitted.Source, token, submitted.Options)
                .ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            token.ThrowIfCancellationRequested();
            return new(ProfileRefreshResult.TimedOut);
        }
        catch (SubscriptionHttpFailureException error)
        {
            token.ThrowIfCancellationRequested();
            return new(ProfileRefreshResult.RemoteHttpFailure, error.Failure);
        }
        catch (HttpRequestException)
        {
            token.ThrowIfCancellationRequested();
            return new(ProfileRefreshResult.Offline);
        }
        catch (InvalidDataException)
        {
            token.ThrowIfCancellationRequested();
            return new(ProfileRefreshResult.InvalidProfile);
        }

        token.ThrowIfCancellationRequested();
        return new(candidate);
    }
}


// The existing success/subject deconstruction is retained. The safe HTTP
// receipt follows the exact acknowledged per-row fetch outcome to presentation;
// never attach it from an unexpected edit/publication exception.
internal readonly record struct ProfileRefreshReceipt(ProfileRefreshResult Outcome, SubscriptionRecord Subject,
    SubscriptionHttpFailure? HttpFailure = null, ArchivePresentation Presentation = ArchivePresentation.Published)
{
    internal void Deconstruct(out ProfileRefreshResult outcome, out SubscriptionRecord subject)
    {
        outcome = Outcome;
        subject = Subject;
    }
}
