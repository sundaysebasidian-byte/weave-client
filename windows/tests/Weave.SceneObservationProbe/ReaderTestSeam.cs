using static Weave.Windows.Core.WindowsNetworkSceneObservation;
using static Weave.Windows.Core.WindowsNetworkScenePolicy;

namespace Weave.Windows;

// Compiled in the disposable Windows probe only. Nothing in the shipped reader
// can select this adapter, and the probe never calls the production OS delegate.
internal static partial class WindowsNetworkSceneProfileReader
{
    internal static long? SampleFixture(Connection.Intake owner, CancellationToken token, Func<ProfileReading> read)
        => SampleCore(owner, token, read);
}
