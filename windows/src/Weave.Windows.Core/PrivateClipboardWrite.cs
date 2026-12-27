using System.Runtime.InteropServices;

namespace Weave.Windows.Core;

// The platform can reject a private clipboard write without throwing. A result
// is acknowledged only by that exact one call; never downgrade to a regular
// clipboard write, retry, read back, flush, or clear other clipboard content.
internal static class PrivateClipboardWrite
{
    internal static bool TryWrite(Func<bool> write)
    {
        try { return write(); }
        catch (Exception error) when (error is COMException or InvalidOperationException or UnauthorizedAccessException)
        {
            return false;
        }
    }
}
