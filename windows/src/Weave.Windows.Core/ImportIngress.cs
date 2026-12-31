namespace Weave.Windows.Core;

internal enum ImportIngressKind
{
    None, SubscriptionFile, QrImage, ProviderArchive, EncryptedBackup, TransferInvitation, RemoteSubscription, SubscriptionText,
}

// Intent only: no clipboard access, parsing credentials, network or storage.
// A storage-item drop outranks secondary representations; reject ambiguity
// instead of silently importing the first file or falling back to a URL.
internal static class ImportIngress
{
    internal static string SingleStoragePath(int count, string? path)
    {
        if (count != 1)
            throw new InvalidDataException(L.T("请一次拖入一份文件；多份订阅可以使用 Weave ZIP 导出包。"));
        if (string.IsNullOrWhiteSpace(path))
            throw new InvalidDataException(L.T("无法读取所拖入的文件路径；请选择本机文件，而不是文件夹或不可用的文件。"));
        return path;
    }

    internal static ImportIngressKind Classify(string? path, string? text)
    {
        if (path is not null)
        {
            SingleStoragePath(1, path);
            var extension = Path.GetExtension(path);
            if (extension.Equals(".zip", StringComparison.OrdinalIgnoreCase)) return ImportIngressKind.ProviderArchive;
            if (extension.Equals(".weavebackup", StringComparison.OrdinalIgnoreCase)) return ImportIngressKind.EncryptedBackup;
            if (extension.ToLowerInvariant() is ".png" or ".jpg" or ".jpeg" or ".bmp" or ".webp") return ImportIngressKind.QrImage;
            return ImportIngressKind.SubscriptionFile;
        }

        var value = text?.Trim();
        if (string.IsNullOrEmpty(value)) return ImportIngressKind.None;
        if (value.StartsWith("weave://", StringComparison.OrdinalIgnoreCase) && SubscriptionLink.Read(value) is null)
        {
            if (value.Length > 2048 || value.Any(c => char.IsControl(c) || char.IsWhiteSpace(c)))
                throw new InvalidDataException(L.T("请一次粘贴一条有效的 Weave 局域网互传链接。"));
            return ImportIngressKind.TransferInvitation;
        }
        if (value.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            if (value.Any(c => char.IsControl(c) || char.IsWhiteSpace(c)))
                throw new InvalidDataException(L.T("请一次粘贴一条有效的 HTTPS 订阅地址。"));
            return ImportIngressKind.RemoteSubscription;
        }
        return SubscriptionLink.Read(SubscriptionLink.Upgraded(value)) is null ? ImportIngressKind.SubscriptionText : ImportIngressKind.RemoteSubscription;
    }
}
