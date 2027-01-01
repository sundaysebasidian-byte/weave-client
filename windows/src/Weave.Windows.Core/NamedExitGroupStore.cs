using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Weave.Windows.Core;

// Separate encrypted file preserves authored groups when an older app version
// rewrites its preferences. Existing sentinel route/default references fail
// closed in older versions, rather than becoming an unrestricted Automatic.
internal sealed record NamedExitGroupSnapshot(string Revision, NamedExitGroup[] Groups);

internal sealed class NamedExitGroupStore(string path, ISecretProtector protector)
{
    private const int MaxPlainBytes = 1024 * 1024, MaxCipherBytes = 2 * MaxPlainBytes;
    private readonly string _path = Path.GetFullPath(path);
    private readonly object _gate = new();
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        PropertyNameCaseInsensitive = false,
        MaxDepth = 12,
        RespectRequiredConstructorParameters = true,
        RespectNullableAnnotations = true,
        Converters = { new JsonStringEnumConverter(allowIntegerValues: false) }
    };

    internal NamedExitGroupSnapshot Read()
    {
        lock (_gate) return ReadUnsafe();
    }

    // Re-read and compare the exact stored ciphertext revision; no silent
    // replacement of a concurrent edit, failed decrypt, or invalid graph.
    internal NamedExitGroupSnapshot Replace(string expectedRevision, IReadOnlyCollection<NamedExitGroup> groups)
    {
        lock (_gate)
        {
            var before = ReadUnsafe();
            if (!string.Equals(expectedRevision,before.Revision,StringComparison.Ordinal))
                throw new IOException(L.T("策略组已变化，请重新打开后再保存。"));
            _ = NamedExitGroupGraph.Validate(groups);
            var snapshot = groups.Select(g => g with { Members = g.Members.ToArray() }).ToArray();
            _ = NamedExitGroupGraph.Validate(snapshot);
            var plain = JsonSerializer.SerializeToUtf8Bytes(snapshot, Json);
            byte[]? ciphertext = null;
            try
            {
                if (plain.Length is < 2 or > MaxPlainBytes) throw Invalid();
                ciphertext = protector.Protect(plain);
                if (ciphertext.Length is < 1 or > MaxCipherBytes) throw Invalid();
                AtomicFile.WriteAllBytes(_path, ciphertext);
                return new(Digest(ciphertext), snapshot);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(plain);
                if (ciphertext is not null) CryptographicOperations.ZeroMemory(ciphertext);
            }
        }
    }

    private NamedExitGroupSnapshot ReadUnsafe()
    {
        byte[] cipher;
        try
        {
            if ((File.GetAttributes(_path) & FileAttributes.ReparsePoint) != 0) throw Invalid();
            using var file = new FileStream(_path, FileMode.Open, FileAccess.Read, FileShare.Read | FileShare.Delete);
            if (file.Length is < 1 or > MaxCipherBytes) throw Invalid();
            cipher = new byte[(int)file.Length];
            file.ReadExactly(cipher);
            if (file.ReadByte() != -1) throw Invalid();
        }
        catch (FileNotFoundException) { return new("absent", []); }
        catch (DirectoryNotFoundException) { return new("absent", []); }
        byte[]? plain = null;
        try
        {
            var revision = Digest(cipher);
            plain = protector.Unprotect(cipher);
            if (plain.Length is < 2 or > MaxPlainBytes) throw Invalid();
            using var checkedDocument = JsonDocument.Parse(plain, new JsonDocumentOptions
            {
                MaxDepth = 12, AllowDuplicateProperties = false
            });
            if (checkedDocument.RootElement.ValueKind != JsonValueKind.Array ||
                checkedDocument.RootElement.GetArrayLength() > NamedExitGroupGraph.MaxGroups) throw Invalid();
            var rows = JsonSerializer.Deserialize<NamedExitGroup[]>(plain, Json) ?? throw Invalid();
            _ = NamedExitGroupGraph.Validate(rows);
            return new(revision, rows);
        }
        catch (JsonException) { throw Invalid(); }
        finally
        {
            CryptographicOperations.ZeroMemory(cipher);
            if (plain is not null) CryptographicOperations.ZeroMemory(plain);
        }
    }

    private static string Digest(byte[] value) => Convert.ToHexString(SHA256.HashData(value)).ToLowerInvariant();
    private static InvalidDataException Invalid() => new(L.T("策略组存储无法验证，未覆盖原数据。"));
}
