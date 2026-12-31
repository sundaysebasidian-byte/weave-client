using System.Text.Json;
using System.Text.Json.Nodes;

namespace Weave.Windows.Core;

internal static partial class BackupDocument
{
    // The same custom-groups.json contract as Android's CustomProxyGroup.kt:
    // UUID, strategy, ordered [{s,n}] node identities OR ordered childGroups.
    // Android ignores the additional Windows selection hint. Without an
    // explicit hint a manual SELECT group is not silently assigned a member.
    private static JsonArray EncodeNamedGroups(BackupContent content)
    {
        if (!content.GroupsVerified) throw new InvalidDataException(L.T("策略组存储无法验证，未覆盖原数据。"));
        if(content.Subscriptions.Select(x=>x.Id).Distinct(StringComparer.Ordinal).Count()!=content.Subscriptions.Count)
            throw new InvalidDataException(L.T("订阅标识无效"));
        var source = content.Subscriptions.ToDictionary(x => x.Id, NodeKeys, StringComparer.Ordinal);
        _ = NamedExitGroupGraph.Validate(content.Groups);
        if (content.Groups.Count > 0)
            _ = NamedExitGroupGraph.Resolve(content.Groups, content.Groups.Select(x => x.Id), content.Subscriptions);
        JsonObject Member(NamedExitMember m)
        {
            if(m.Kind == NamedExitMemberKind.Group) return new() { ["group"] = m.GroupId };
            if(m.SubscriptionId is not { } id || !source.TryGetValue(id,out var keys))
                throw new InvalidDataException(L.T("策略组引用的节点已不存在"));
            var key = keys.SingleOrDefault(x => x.Value.Id == m.NodeId).Key;
            if(key is null) throw new InvalidDataException(L.T("策略组引用的节点已不存在"));
            return new() { ["s"] = PublicId(id), ["n"] = key };
        }
        var result = new JsonArray();
        foreach(var g in content.Groups)
        {
            var row = new JsonObject
            {
                ["id"] = g.Id, ["name"] = g.Name,
                ["strategy"] = g.Strategy switch
                {
                    NamedExitStrategy.Select => "SELECT", NamedExitStrategy.Latency => "LOWEST_LATENCY",
                    NamedExitStrategy.Failover => "FAILOVER", NamedExitStrategy.LoadBalance => "LOAD_BALANCE",
                    _ => throw new InvalidDataException(L.T("策略组 ID 无效")),
                },
                ["members"] = new JsonArray(), ["entry"] = null,
            };
            if(g.Members[0].Kind == NamedExitMemberKind.Group)
                row["childGroups"] = Strings(g.Members.Select(m => m.GroupId!));
            else row["members"] = new JsonArray([.. g.Members.Select(m => (JsonNode)Member(m))]);
            if(g.Selection is { } selected) row["windowsSelection"] = Member(selected);
            result.Add(row);
        }
        return result;
    }

    private sealed record DecodedGroups(NamedExitGroup[] Adds, IReadOnlySet<string> Resolved, int Skipped);
    private static DecodedGroups DecodeNamedGroups(JsonArray rows, BackupContent current,
        IReadOnlyDictionary<string, SubscriptionRecord> known, IReadOnlyList<SubscriptionRecord> library)
    {
        if (!current.GroupsVerified) throw new InvalidDataException(L.T("策略组存储无法验证，未覆盖原数据。"));
        if(rows.Count > NamedExitGroupGraph.MaxGroups) throw BackupFile.NotABackup();
        var input = new Dictionary<string, JsonNode>(StringComparer.Ordinal);
        foreach(var row in rows)
        {
            var id = Text(row,"id");
            if(!NamedExitGroupGraph.ValidId(id) || !input.TryAdd(id,row!)) throw BackupFile.NotABackup();
        }
        var own = NamedExitGroupGraph.Validate(current.Groups);
        var combined = current.Groups.ToList();var adds = new List<NamedExitGroup>();
        var resolved = new HashSet<string>(StringComparer.Ordinal);
        var visiting = new HashSet<string>(StringComparer.Ordinal);
        var rejected = new HashSet<string>(StringComparer.Ordinal);
        var nodeKeys = new Dictionary<string,IReadOnlyDictionary<string,ProxyNode>>(StringComparer.Ordinal);
        NamedExitMember Member(JsonNode? row)
        {
            var id = Text(row,"s");var key = Text(row,"n");
            if(!known.TryGetValue(id,out var profile)) throw BackupFile.NotABackup();
            if(!nodeKeys.TryGetValue(profile.Id,out var keys)) nodeKeys[profile.Id] = keys = NodeKeys(profile);
            if(!keys.TryGetValue(key,out var node)) throw BackupFile.NotABackup();
            return NamedExitMember.Node(profile.Id,node.Id);
        }
        bool Resolve(string id)
        {
            if(resolved.Contains(id)) return true;
            if(rejected.Contains(id) || !input.TryGetValue(id,out var row) || !visiting.Add(id)) return false;
            try
            {
                // Unsupported forwarding chains/filters must not be flattened.
                if(row["entry"] is not null || row["memberFilter"] is not null ||
                    row["via"] is not null and not JsonArray { Count:0 } ||
                    row["entryFallbacks"] is not null and not JsonArray { Count:0 }) throw BackupFile.NotABackup();
                var strategy = Text(row,"strategy") switch
                {
                    "SELECT"=>NamedExitStrategy.Select, "LOWEST_LATENCY"=>NamedExitStrategy.Latency,
                    "FAILOVER"=>NamedExitStrategy.Failover, "LOAD_BALANCE"=>NamedExitStrategy.LoadBalance,
                    _=>throw BackupFile.NotABackup(),
                };
                if(row["members"] is not JsonArray members || members.Count > NamedExitGroupGraph.MaxMembers)
                    throw BackupFile.NotABackup();
                NamedExitMember[] refs;
                if(row["childGroups"] is JsonArray children && children.Count>0)
                {
                    if(members.Count!=0 || children.Count>NamedExitGroupGraph.MaxChildren) throw BackupFile.NotABackup();
                    refs=children.Select(x=>NamedExitMember.Group((string?)x ?? throw BackupFile.NotABackup())).ToArray();
                    foreach(var child in refs) if(!Resolve(child.GroupId!)) throw BackupFile.NotABackup();
                }
                else
                {
                    if(row["childGroups"] is not null and not JsonArray { Count:0 }) throw BackupFile.NotABackup();
                    refs=members.Select(Member).ToArray();
                }
                NamedExitMember? selected=null;
                if(strategy==NamedExitStrategy.Select)
                {
                    var marker=row["windowsSelection"] as JsonObject ?? throw BackupFile.NotABackup();
                    selected=marker["group"] is { } g ? NamedExitMember.Group(g.GetValue<string>()) : Member(marker);
                }
                else if(row["windowsSelection"] is not null) throw BackupFile.NotABackup();
                var group = new NamedExitGroup(id, Text(row,"name"), strategy, refs, selected);
                if(own.TryGetValue(id,out var local))
                {
                    if(local.Name!=group.Name || local.Strategy!=group.Strategy || local.Selection!=group.Selection ||
                        !local.Members.SequenceEqual(group.Members)) throw BackupFile.NotABackup();
                    _=NamedExitGroupGraph.Resolve(combined,[id],library);
                }
                else
                {
                    NamedExitGroup[] proposed=[..combined,group];
                    _=NamedExitGroupGraph.Resolve(proposed,[id],library);
                    combined.Add(group);adds.Add(group);
                }
                resolved.Add(id); return true;
            }
            catch(Exception error) when(error is InvalidDataException or JsonException or InvalidOperationException or ArgumentException or FormatException)
            { rejected.Add(id);return false; }
            finally { visiting.Remove(id); }
        }
        foreach(var id in input.Keys) _=Resolve(id);
        return new([..adds],resolved,input.Count-resolved.Count);
    }
}
