using System.Security.Cryptography;
using Weave.Windows.Core;

namespace Weave.Windows;

internal sealed partial class WeaveAppModel
{
    // null means the independent encrypted catalog was not readable. Never
    // reinterpret a corrupt file as an empty catalog or overwrite it.
    internal NamedExitGroupSnapshot? NamedGroups { get; private set; }
    private NamedExitGroupSnapshot? ReadNamedGroupsOrHold()
    {
        try { return _namedGroupStore.Read(); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or
            InvalidDataException or CryptographicException or System.ComponentModel.Win32Exception)
        { return null; }
    }

    internal async Task ReloadNamedGroupsAsync()
    {
        RequireLibraryReady();
        var result=await Task.Run(ReadNamedGroupsOrHold);
        NamedGroups=result;
        if (result is null) throw new InvalidDataException(L.T("策略组存储无法验证，未覆盖原数据。"));
    }

    internal async Task SaveNamedGroupsAsync(NamedExitGroupSnapshot expected,
        IReadOnlyCollection<NamedExitGroup> desired,string? defaultSelection)
    {
        RequireLibraryReady();
        if (!ReferenceEquals(NamedGroups,expected))
            throw new IOException(L.T("策略组已变化，请重新打开后再保存。"));
        var next=NamedExitGroupEdits.Prepare(expected,desired,Subscriptions.ToArray(),defaultSelection,
            RoutesInUse.Select(r=>r.Target));
        // Single independent write and exact revision CAS; publishing a new
        // snapshot does not alter the currently applied runtime group.
        var saved=await Task.Run(()=>_namedGroupStore.Replace(expected.Revision,next));
        NamedGroups=saved;
    }

    private IReadOnlySet<string>? ResolveNamedTarget(RouteTarget target)
    {
        if (target.Kind!=RouteKind.NamedGroup) return null;
        var id=NamedExitGroupGraph.RouteGroup(target);
        var snapshot=NamedGroups ?? throw new InvalidDataException(L.T("策略组存储无法验证，未覆盖原数据。"));
        var plan=NamedExitGroupGraph.Resolve(snapshot.Groups,[id],Subscriptions.ToArray());
        return plan.Groups.Select(r=>r.Id).ToHashSet(StringComparer.Ordinal);
    }
}
