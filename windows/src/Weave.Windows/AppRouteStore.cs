using System.Text.Json;
using Weave.Windows.Core;

namespace Weave.Windows;

internal sealed class AppRouteStore
{
    private static readonly JsonSerializerOptions Options = new(JsonSerializerDefaults.Web);
    private readonly string _path;
    private readonly ISecretProtector _protector;

    public AppRouteStore(string path, ISecretProtector protector)
    {
        _path = path;
        _protector = protector;
    }

    public IReadOnlyList<WindowsAppRoute> Load()
    {
        if (!File.Exists(_path))
        {
            return Array.Empty<WindowsAppRoute>();
        }

        var json = _protector.Unprotect(File.ReadAllBytes(_path));
        try { return JsonSerializer.Deserialize<List<WindowsAppRoute>>(json, Options) ?? []; }
        finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(json); }
    }

    public void Save(IEnumerable<WindowsAppRoute> routes)
    {
        var parent = Path.GetDirectoryName(_path);
        if (!string.IsNullOrWhiteSpace(parent))
        {
            Directory.CreateDirectory(parent);
        }

        var json = JsonSerializer.SerializeToUtf8Bytes(routes.ToList(), Options);
        try { AtomicFile.WriteAllBytes(_path, _protector.Protect(json)); }
        finally { System.Security.Cryptography.CryptographicOperations.ZeroMemory(json); }
    }
}
