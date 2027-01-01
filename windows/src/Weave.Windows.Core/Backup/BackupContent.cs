using System.Diagnostics.CodeAnalysis;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Weave.Windows.Core;

/// <summary>What this app keeps and a backup carries. The same shape describes what a restore adds.</summary>
internal sealed record BackupContent(
    IReadOnlyList<SubscriptionRecord> Subscriptions, string Rules, string NameRules,
    IReadOnlyList<ServiceRoute> Services, IReadOnlyList<WindowsAppRoute> Apps)
{
    /// <summary>Entries that this app cannot use.</summary>
    internal int Skipped { get; init; }
    internal IReadOnlyList<NamedExitGroup> Groups { get; init; } = [];
    internal bool GroupsVerified { get; init; } = true;
    internal int RuleCount => Lines(Rules).Count();
    internal int NameCount => Lines(NameRules).Count();
    internal bool IsEmpty => Subscriptions.Count + RuleCount + NameCount + Services.Count + Apps.Count + Groups.Count == 0 && GroupsVerified;

    internal static IEnumerable<string> Lines(string text) =>
        text.Split('\n', '\r').Select(line => line.Trim()).Where(line => line.Length > 0 && line[0] != '#');
}

/// <summary>
/// The JSON files inside a backup. Android and the Mac read their own part; what only Windows has
/// (programs, names and every rule kind) goes into the manifest, which they ignore.
/// </summary>
internal static partial class BackupDocument
{
    private const string Manifest = "manifest.json", Windows = "windows";
    private static readonly JsonSerializerOptions Json = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    // What Android accepts. One row outside of this would make it refuse the whole file.
    [GeneratedRegex(@"^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}\z")]
    private static partial Regex AndroidDomain();
    [GeneratedRegex(@"^[a-z0-9][a-z0-9._-]{0,63}\z")]
    private static partial Regex AndroidKeyword();

    internal static Dictionary<string, string> Write(BackupContent content, RoutingMode mode, DateTimeOffset now, string version)
    {
        var groups = EncodeNamedGroups(content);
        var references = content.Subscriptions.ToDictionary(record => record.Id, NodeKeys, StringComparer.Ordinal);
        JsonObject? Target(RouteTarget target)
        {
            var label = target.Kind switch { RouteKind.Direct => "直连", RouteKind.Block => "阻止", _ => "自动选择" };
            if (target.Kind is RouteKind.Direct or RouteKind.Block)
                return new() { ["kind"] = target.Kind == RouteKind.Direct ? "DIRECT" : "BLOCK", ["label"] = label };
            if (target.Kind==RouteKind.NamedGroup)
            {
                var group=NamedExitGroupGraph.RouteGroup(target);
                var match=content.Groups.SingleOrDefault(g=>g.Id==group) ??
                    throw new InvalidDataException(L.T("策略组不可用"));
                return new() { ["kind"]="GROUP", ["label"]=match.Name, ["group"]=group };
            }
            if (target.IsShared) return new() { ["kind"] = "AUTO", ["label"] = label, ["subscription"] = target.SubscriptionId };
            if (target.SubscriptionId is not { } id || !references.TryGetValue(id, out var keys)) return null;
            if (target.Kind == RouteKind.Automatic) return new() { ["kind"] = "AUTO", ["label"] = label, ["subscription"] = PublicId(id) };
            return keys.FirstOrDefault(pair => pair.Value.Id == target.NodeId) is { Key: { } key, Value: var node }
                ? new() { ["kind"] = "FIXED", ["label"] = node.Name, ["subscription"] = PublicId(id), ["node"] = key } : null;
        }

        var subscriptions = new JsonArray();
        foreach (var record in content.Subscriptions)
        {
            var options = record.Options ?? new();
            var row = new JsonObject { ["id"] = PublicId(record.Id), ["name"] = record.Name, ["source"] = record.Source, ["payload"] = record.ProviderYaml };
            if (options.HiddenWords.Length > 0) row["hiddenWords"] = Strings(options.HiddenWords.Split(", "));
            if (options.UserAgent.Length > 0) row["userAgent"] = options.UserAgent;
            if (options.CheckHours is { } hours) row["cadence"] = hours <= 6 ? "SIX" : hours <= 24 ? "DAILY" : "WEEKLY";
            if (options.CheckHours is not null) row["checkHours"] = options.CheckHours;
            if (options.MaxMultiplier is { } limit) row["maxMultiplier"] = limit;
            subscriptions.Add(row);
        }

        var rules = new JsonArray();
        foreach (var rule in DomainRoute.Parse(content.Rules))
        {
            var value = rule.Value.ToLowerInvariant();
            var accepted = rule.Kind switch
            {
                "DOMAIN" or "DOMAIN-SUFFIX" => value.Length <= 253 && AndroidDomain().IsMatch(value),
                "DOMAIN-KEYWORD" => AndroidKeyword().IsMatch(value),
                "IP-CIDR" or "IP-CIDR6" => true,
                _ => false,
            };
            if (accepted && rules.Count < 256)
                rules.Add(new JsonObject { ["id"] = PublicId(rule.Kind + value + rules.Count), ["type"] = rule.Kind.Replace('-', '_'), ["value"] = value,
                    ["action"] = rule.Target == "PROXY" ? "DEFAULT" : rule.Target, ["enabled"] = true });
        }

        var exits = new JsonObject();
        var (custom, services, names) = (new JsonArray(), new JsonArray(), new HashSet<string>());
        foreach (var service in content.Services)
        {
            if (Target(service.Target) is not { } target) continue;
            var own = target.DeepClone();
            if (service.Target.Words is { } words) own["words"] = words;
            var row = new JsonObject { ["id"] = service.Id, ["name"] = service.Name, ["entries"] = service.Entries, ["target"] = own };
            if (service.Source is { } source) { row["source"] = source; row["updated"] = service.Updated; }
            services.Add(row);
            // Android has no such exit or list, and any other one would be a different choice.
            if (service.Target.Words is not null || service.Target.IsShared || service.FromList) continue;
            var entries = service.Entries.Split('\n').Where(entry => entry.Contains('/') || AndroidDomain().IsMatch(entry)).Take(128).ToArray();
            if (service.BuiltIn) exits[service.Id] = target;
            else if (custom.Count < 16 && entries.Length > 0 && service.Name.Length <= 48 && names.Add(service.Name.ToLowerInvariant()))
                custom.Add(new JsonObject { ["id"] = PublicId(service.Id), ["name"] = service.Name, ["icon"] = "development", ["entries"] = Strings(entries), ["target"] = target });
        }
        if (custom.Count > 0) exits["custom"] = custom;
        var settings = new JsonObject { ["routingMode"] = mode.ToString().ToUpperInvariant() };
        if (exits.Count > 0) settings["serviceExits"] = exits;

        var apps = new JsonArray();
        foreach (var app in content.Apps)
            if (Target(app.Target) is { } target) apps.Add(new JsonObject { ["process"] = app.ProcessName, ["name"] = app.DisplayName, ["target"] = target });

        var manifest = new JsonObject
        {
            ["format"] = "weave-backup", ["version"] = 2, ["createdAt"] = now.ToUnixTimeMilliseconds(), ["app"] = version,
            [Windows] = new JsonObject { ["rules"] = content.Rules, ["names"] = content.NameRules, ["services"] = services, ["apps"] = apps },
        };
        return new(StringComparer.Ordinal)
        {
            [Manifest] = manifest.ToJsonString(Json), ["subscriptions.json"] = subscriptions.ToJsonString(Json), ["routes.json"] = "[]",
            ["settings.json"] = settings.ToJsonString(Json), ["local-rules.json"] = rules.ToJsonString(Json), ["rule-sets.json"] = "[]",
            ["custom-groups.json"] = groups.ToJsonString(Json), ["policy-packs.json"] = "[]",
        };
    }

    /// <summary>
    /// What the backup adds to <paramref name="current"/>. Nothing that is already there changes, so an exit in the
    /// backup may point to a subscription that was kept.
    /// </summary>
    internal static BackupContent ReadAdditions(IReadOnlyDictionary<string, string> entries, BackupContent current, SubscriptionImporter importer, CancellationToken token)
    {
        try { return Read(entries, current, importer, token); }
        catch (Exception error) when (error is JsonException or InvalidOperationException or FormatException or KeyNotFoundException or ArgumentException)
        { throw BackupFile.NotABackup(); }
    }

    private static BackupContent Read(IReadOnlyDictionary<string, string> entries, BackupContent current, SubscriptionImporter importer, CancellationToken token)
    {
        JsonArray Rows(string name) => entries.TryGetValue(name, out var text) ? JsonNode.Parse(text)!.AsArray() : [];
        var manifest = JsonNode.Parse(entries[Manifest])!.AsObject();
        if ((string?)manifest["format"] != "weave-backup") throw BackupFile.NotABackup();
        if ((int?)manifest["version"] is not (1 or 2)) throw new InvalidDataException(L.T("这份备份来自更新的版本，请先更新 Weave。"));
        var skipped = 0;

        var library = current.Subscriptions.ToList();
        var added = new List<SubscriptionRecord>();
        var known = new Dictionary<string, SubscriptionRecord>(StringComparer.OrdinalIgnoreCase);
        var seenBackupIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var row in Rows("subscriptions.json"))
        {
            token.ThrowIfCancellationRequested();
            var (id, source, payload) = (Text(row, "id"), Text(row, "source"), Text(row, "payload"));
            var uniqueBackupId=seenBackupIds.Add(id);
            if(!uniqueBackupId) known.Remove(id); // no first/last-wins route binding
            SubscriptionRecord record;
            try
            {
                record = importer.ImportText((Text(row, "name")).Trim(), source, payload, Options(row));
                _ = ProxyProviderSecurity.Validate(record);
            }
            catch (Exception error) when (error is InvalidDataException or YamlDotNet.Core.YamlException) { skipped++; continue; }
            var existing = library.FirstOrDefault(item => item.ProviderYaml == record.ProviderYaml) ?? DirectProfileImport.Existing(library, record);
            if (existing is null)
            {
                existing = DirectProfileImport.IndependentIdentity(record, library);
                library.Add(existing);
                added.Add(existing);
            }
            if(uniqueBackupId) known.Add(id, existing);
        }

        var decoded = DecodeNamedGroups(Rows("custom-groups.json"),current,known,library);
        skipped += decoded.Skipped;
        RouteTarget? Target(JsonNode? value)
        {
            var kind = (string?)value?["kind"];
            if (kind == "DIRECT") return RouteTarget.Direct();
            if (kind == "BLOCK") return RouteTarget.Block();
            if (kind=="GROUP")
                return value?["group"] is JsonValue g && g.TryGetValue<string>(out var group) &&
                    decoded.Resolved.Contains(group) ? RouteTarget.NamedGroup(group) : null;
            var limit = (string?)value?["words"] is { Length: > 0 } text ? SubscriptionOptions.NormalizeWords(text) : null;
            if (kind == "AUTO" && (string?)value?["subscription"] == RouteTarget.AllSubscriptions) return RouteTarget.Automatic(RouteTarget.AllSubscriptions, limit);
            if ((string?)value?["subscription"] is not { } id || !known.TryGetValue(id, out var record)) return null;
            if (kind == "AUTO") return RouteTarget.Automatic(record.Id, limit);
            return kind == "FIXED" && (string?)value["node"] is { } key && NodeKeys(record).TryGetValue(key, out var node) ? RouteTarget.Fixed(record.Id, node.Id) : null;
        }

        var own = manifest[Windows] as JsonObject;
        var rules = new List<string>();
        if (own is not null) rules.AddRange(DomainRoute.Parse(Text(own, "rules")).Select(rule => $"{rule.Kind},{rule.Value},{rule.Target}"));
        else foreach (var row in Rows("local-rules.json"))
        {
            var (type, action) = (Text(row, "type"), Text(row, "action"));
            // A rule for a group would block here, and one that is off would come on.
            if (row["groupId"] is not null || !(row["enabled"]?.GetValue<bool>() ?? false) || action is not ("DEFAULT" or "DIRECT" or "REJECT")) { skipped++; continue; }
            try
            {
                var rule = DomainRoute.Parse($"{type.Replace('_', '-')},{Text(row, "value")},{(action == "DEFAULT" ? "PROXY" : action)}").Single();
                rules.Add($"{rule.Kind},{rule.Value},{rule.Target}");
            }
            catch (InvalidDataException) { skipped++; }
        }
        static string RuleKey(string line) => line[..line.LastIndexOf(',')];
        var ruleKeys = DomainRoute.Parse(current.Rules).Select(rule => $"{rule.Kind},{rule.Value}").ToHashSet(StringComparer.OrdinalIgnoreCase);
        rules = rules.Where(line => ruleKeys.Add(RuleKey(line))).ToList();

        var names = own is null ? "" : Text(own, "names");
        _ = NameRules.Parse(names);
        static string NameKey(string line) => line.Before('=').Trim();
        var nameKeys = BackupContent.Lines(current.NameRules).Select(NameKey).ToHashSet(StringComparer.OrdinalIgnoreCase);
        names = string.Join('\n', BackupContent.Lines(names).Where(line => nameKeys.Add(NameKey(line))));

        var services = new List<ServiceRoute>();
        void Add(string id, string name, string list, JsonNode? target, string? source = null, DateTimeOffset? updated = null)
        {
            if (current.Services.Concat(services).Any(service => service.Id == id || service.Entries.Length > 0 && service.Entries == list)) return;
            if (Target(target) is { } exit) services.Add(new(id, name, list, exit, source, updated)); else skipped++;
        }
        if (own is not null)
            foreach (var row in own["services"] as JsonArray ?? []) Add(Text(row, "id"), Text(row, "name"), Text(row, "entries"), row["target"], (string?)row["source"], (DateTimeOffset?)row["updated"]);
        else if (entries.TryGetValue("settings.json", out var text) && JsonNode.Parse(text)!["serviceExits"] is JsonObject exits)
        {
            foreach (var id in ServiceCatalog.Ids) if (exits[id] is { } target) Add(id, "", "", target);
            foreach (var row in exits["custom"] as JsonArray ?? [])
            {
                if (row!["target"] is null) continue; // set up, but following the default exit
                try { Add("c-" + Text(row, "id").Replace("-", "")[..12], Text(row, "name"), ServiceRoutes.NormalizeEntries(string.Join('\n', (row["entries"] as JsonArray ?? []).Select(entry => (string)entry!))), row["target"]); }
                catch (InvalidDataException) { skipped++; }
            }
        }
        ServiceRoutes.Validate([.. current.Services, .. services]);

        var apps = new List<WindowsAppRoute>();
        foreach (var row in own?["apps"] as JsonArray ?? [])
        {
            var process = Text(row, "process");
            if (current.Apps.Concat(apps).Any(app => app.ProcessName.Equals(process, StringComparison.OrdinalIgnoreCase))) continue;
            if (Target(row["target"]) is { } exit) apps.Add(new() { ProcessName = process, DisplayName = Text(row, "name"), Target = exit }); else skipped++;
        }
        // Android app packages, rule sets and policy packs have no counterpart here.
        skipped += Rows("routes.json").Count + Rows("rule-sets.json").Count + Rows("policy-packs.json").Count;
        return new(added, string.Join('\n', rules), names, services, apps) { Skipped = skipped, Groups = decoded.Adds };
    }

    private static string Text([NotNull] JsonNode? row, string key) => (string?)(row ?? throw new JsonException())[key] ?? throw new JsonException();

    private static SubscriptionOptions? Options(JsonNode row)
    {
        var options = new SubscriptionOptions
        {
            HiddenWords = row["hiddenWords"] is JsonArray words ? SubscriptionOptions.NormalizeWords(string.Join('\n', words.Select(word => (string)word!))) ?? "" : "",
            UserAgent = (string?)row["userAgent"] is { } agent && SubscriptionOptions.ValidUserAgent(agent) ? agent : "",
            CheckHours = (int?)row["checkHours"] is { } hours && SubscriptionCheckOptions.Choices.Contains(hours) ? hours : (string?)row["cadence"] switch { "SIX" => 6, "DAILY" => 24, "WEEKLY" => 168, _ => null },
            MaxMultiplier = (double?)row["maxMultiplier"] is > 0 and var limit ? limit : null,
        };
        return options == new SubscriptionOptions() ? null : options;
    }

    /// <summary>Nodes by the identifier that Android derives for them.</summary>
    internal static Dictionary<string, ProxyNode> NodeKeys(SubscriptionRecord record)
    {
        var (counts, keys) = (new Dictionary<string, int>(StringComparer.Ordinal), new Dictionary<string, ProxyNode>(StringComparer.Ordinal));
        foreach (var node in record.Nodes)
        {
            var print = node.Protocol + "\0" + node.RawName;
            var count = counts[print] = counts.GetValueOrDefault(print) + 1;
            keys[Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(FormattableString.Invariant($"{print}\0{count - 1}"))).AsSpan(0, 8))] = node;
        }
        return keys;
    }

    /// <summary>Android wants UUIDs, and the same one each time so that its restore recognises what it has.</summary>
    private static string PublicId(string id) => new Guid(SHA256.HashData(Encoding.UTF8.GetBytes("weave-windows\0" + id)).AsSpan(0, 16)).ToString("D", CultureInfo.InvariantCulture);

    private static JsonArray Strings(IEnumerable<string> values) => new([.. values.Select(value => (JsonNode)value)]);
}
