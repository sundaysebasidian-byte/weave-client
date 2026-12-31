using System.Security.Cryptography;
using System.Text.Json;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>The exits of website groups, encrypted for the current user like the rules of apps.</summary>
internal sealed class ServiceRouteStore(string path)
{
    private static readonly WindowsDpapiProtector Protector = new();

    internal List<ServiceRoute> Load()
    {
        if (!File.Exists(path)) return [];
        var data = Protector.Unprotect(File.ReadAllBytes(path));
        try
        {
            var routes = JsonSerializer.Deserialize<List<ServiceRoute>>(data) ?? throw new JsonException();
            ServiceRoutes.Validate(routes);
            return routes;
        }
        finally { CryptographicOperations.ZeroMemory(data); }
    }

    internal void Save(IReadOnlyList<ServiceRoute> routes)
    {
        ServiceRoutes.Validate(routes);
        var data = JsonSerializer.SerializeToUtf8Bytes(routes);
        try { AtomicFile.WriteAllBytes(path, Protector.Protect(data)); }
        finally { CryptographicOperations.ZeroMemory(data); }
    }
}
