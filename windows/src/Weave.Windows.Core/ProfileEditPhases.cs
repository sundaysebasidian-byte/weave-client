namespace Weave.Windows.Core;

internal enum ProfileEditPhase { Review, Persistence }

internal sealed class ProfileEditPhaseFailure : InvalidOperationException
{
    internal ProfileEditPhase Phase { get; }
    internal ProfileEditPhaseFailure(ProfileEditPhase phase)
        : base(L.T(phase switch
        {
            ProfileEditPhase.Review => "订阅更新预览未能完成，尚未开始保存。",
            ProfileEditPhase.Persistence => "无法确认本地订阅保存阶段完成。请重新打开 Weave 核对后再继续，不要直接重试。",
            _ => throw new ArgumentOutOfRangeException(nameof(phase)),
        })) => Phase = phase;
}

// Never classify a review/write error as an importer/network result. Only
// expected local/transport-shaped failures are translated; true caller
// cancellation and unexpected programmer errors still propagate separately.
internal static class ProfileEditPhases
{
    internal static async Task<T> RunAsync<T>(ProfileEditPhase phase, Func<Task<T>> action, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        try
        {
            // Do not check the token AFTER an acknowledged operation: a durable
            // write result must reach publication/its caller even after cancel.
            return await action();
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception error) when (error is HttpRequestException or OperationCanceledException or InvalidDataException
            or IOException or UnauthorizedAccessException or System.Text.Json.JsonException
            or System.Security.Cryptography.CryptographicException or System.ComponentModel.Win32Exception)
        {
            // No source, credential, original exception text or inner exception
            // is carried into the user-visible phase message.
            throw new ProfileEditPhaseFailure(phase);
        }
    }
}
