using System.Text.Json;

namespace Weave.Windows.Core;

// Explicit local user groups, never an imported provider's arbitrary YAML,
// scripting, routes, nested groups or unspecified DIRECT fallback.
internal static class DefaultNodeSubset
{
    internal const int MaxMembers=16, MaxProfiles=64, MaxBytes=128*1024;
    internal const string GroupName="WEAVE-DEFAULT-SUBSET";
    internal static string[] ForProfile(string? encoded, string? profileId) =>
        profileId is null ? [] : Parse(encoded).GetValueOrDefault(profileId, []);
    internal static string Update(string? encoded, string profileId, IEnumerable<string> members)
    {
        if (!DefaultAutomaticExit.ValidId(profileId)) throw Invalid();
        var values=members.ToArray();
        var map=Parse(encoded);
        if (values.Length==0) map.Remove(profileId);
        else
        {
            ValidateIds(values);
            map[profileId]=values;
        }
        if (map.Count>MaxProfiles) throw Invalid();
        return JsonSerializer.Serialize(map.OrderBy(pair=>pair.Key,StringComparer.Ordinal).ToDictionary(pair=>pair.Key,pair=>pair.Value));
    }

    private static Dictionary<string,string[]> Parse(string? encoded)
    {
        var result=new Dictionary<string,string[]>(StringComparer.Ordinal);
        if (string.IsNullOrEmpty(encoded)) return result;
        if (System.Text.Encoding.UTF8.GetByteCount(encoded)>MaxBytes) throw Invalid();
        try
        {
            using var document=JsonDocument.Parse(encoded,new JsonDocumentOptions { MaxDepth=4,AllowDuplicateProperties=false });
            if (document.RootElement.ValueKind!=JsonValueKind.Object) throw Invalid();
            foreach (var row in document.RootElement.EnumerateObject())
            {
                if (!DefaultAutomaticExit.ValidId(row.Name)||row.Value.ValueKind!=JsonValueKind.Array ||
                    row.Value.GetArrayLength() is <2 or >MaxMembers || result.Count>=MaxProfiles) throw Invalid();
                var ids=row.Value.EnumerateArray().Select(item=>item.ValueKind==JsonValueKind.String ? item.GetString() : null).ToArray();
                if (ids.Any(id=>!DefaultAutomaticExit.ValidId(id))) throw Invalid();
                var values=ids.Select(id=>id!).ToArray();ValidateIds(values);
                if(!result.TryAdd(row.Name,values)) throw Invalid();
            }
        }
        catch(JsonException){throw Invalid();}
        return result;
    }

    internal static ProxyNode[] Validate(SubscriptionRecord? selected, string? fixedId, WindowsNetworkOptions options)
    {
        var ids=options.DefaultGroupNodeIds;
        if (ids is null) throw Invalid();
        if (ids.Count==0) return [];
        ValidateIds(ids);
        if (selected is null || fixedId is not null || options.RoutingMode==RoutingMode.Direct ||
            ProxyChain.Enabled(options)) throw Invalid();
        var set=ids.ToHashSet(StringComparer.Ordinal);
        var nodes=selected.Nodes.Where(node=>set.Contains(node.Id)).ToArray();
        if (nodes.Length!=set.Count || nodes.Select(n=>n.Id).Distinct(StringComparer.Ordinal).Count()!=set.Count)
            throw new InvalidDataException(L.T("默认自动节点组内有节点已移除或不受内核支持。请重新选择，不会自动扩大出口范围。"));
        return nodes; // provider order for failover, not arbitrary selection order
    }

    private static void ValidateIds(IReadOnlyCollection<string> ids)
    {
        if (ids.Count is <2 or >MaxMembers || ids.Any(id=>!DefaultAutomaticExit.ValidId(id)) ||
            ids.Distinct(StringComparer.Ordinal).Count()!=ids.Count) throw Invalid();
    }

    private static InvalidDataException Invalid() =>
        new(L.T("默认自动节点组无效。请在设置中重新选择同一订阅的 2 至 16 个节点，或清空限定。"));
}
