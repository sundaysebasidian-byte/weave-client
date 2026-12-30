using System.Diagnostics;
using System.Security.Cryptography;
using System.Text.Json;
namespace Weave.CloudProxyIdentity;

internal sealed class ReceiptDirectory
{
    internal string Root {get;}
    internal string Control {get;}
    internal string Data {get;}
    internal string Bin {get;}
    internal string Core {get;}
    internal string Proxy {get;}
    internal string Exe => Path.Combine(Bin,LeaseContract.WorkerExe);
    internal ReceiptDirectory(string root,string nonce,Action<string>? observeFailurePhase=null) {
        observeFailurePhase?.Invoke("directory-platform");
        if(!OperatingSystem.IsWindows()||!LeaseContract.Hex(nonce,32))throw new InvalidOperationException("Windows dedicated test only");
        observeFailurePhase?.Invoke("directory-root-normalize");
        Root=Path.GetFullPath(root);
        observeFailurePhase?.Invoke("directory-knownfolder");
        var known=Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData);
        var expected=Path.Combine(known,LeaseContract.Prefix+nonce);
        if(!string.Equals(Root,expected,StringComparison.OrdinalIgnoreCase)) {
            observeFailurePhase?.Invoke(string.IsNullOrWhiteSpace(known)?"directory-knownfolder-empty":
                !Path.IsPathFullyQualified(known)?"directory-knownfolder-relative":"directory-root-mismatch");
            throw new InvalidDataException("task root mismatch");
        }
        Control=Path.Combine(Root,"control");Data=Path.Combine(Root,"data");Bin=Path.Combine(Root,"bin");Core=Path.Combine(Root,"core");Proxy=Path.Combine(Data,"proxy-backup");
        foreach(var (label,p) in new[]{("root",Root),("control",Control),("data",Data),("bin",Bin)}) {
            observeFailurePhase?.Invoke("directory-"+label+"-ancestry");
            RequireRegularDirectory(p,reason=>observeFailurePhase?.Invoke("directory-"+label+"-"+reason));
        }
        observeFailurePhase?.Invoke("directory-exe-path");
        if(!string.Equals(Path.GetFullPath(Environment.ProcessPath??""),Exe,StringComparison.OrdinalIgnoreCase))throw new InvalidDataException("task executable mismatch");
        observeFailurePhase?.Invoke("directory-exe-ancestry");
        RequireRegularFile(Exe,512*1024*1024,reason=>observeFailurePhase?.Invoke("directory-exe-"+reason));
    }
    internal static void RequireRegularDirectory(string p,Action<string>? observeFailure=null) {
        for(DirectoryInfo? d=new(p);d is not null;d=d.Parent) {
            if(!d.Exists){observeFailure?.Invoke("missing");throw new InvalidDataException("directory ancestry");}
            if(d.Attributes.HasFlag(FileAttributes.ReparsePoint)){observeFailure?.Invoke("reparse");throw new InvalidDataException("directory ancestry");}
        }
    }
    internal static FileInfo RequireRegularFile(string p,int cap,Action<string>? observeFailure=null) {
        RequireRegularDirectory(Path.GetDirectoryName(p)!,reason=>observeFailure?.Invoke("ancestor-"+reason));
        observeFailure?.Invoke("file");var f=new FileInfo(p);
        if(!f.Exists){observeFailure?.Invoke("file-missing");throw new InvalidDataException("regular bounded file");}
        if(f.Attributes.HasFlag(FileAttributes.ReparsePoint)){observeFailure?.Invoke("file-reparse");throw new InvalidDataException("regular bounded file");}
        if(f.Length<=0||f.Length>cap){observeFailure?.Invoke("file-size");throw new InvalidDataException("regular bounded file");}
        return f;
    }
    internal static string Sha(string path,int cap) {RequireRegularFile(path,cap);using var f=File.OpenRead(path);return Convert.ToHexString(SHA256.HashData(f)).ToLowerInvariant();}
    private string PathAt(bool control,string name) {
        // All caller names are literals, no path from incoming data.
        if(name.Length is < 3 or > 64||!name.All(c=>char.IsAsciiLetterOrDigit(c)||c is '-' or '.')||name.Contains("..",StringComparison.Ordinal))throw new InvalidDataException("receipt name");
        string d=control?Control:Data;RequireRegularDirectory(d);return Path.Combine(d,name);
    }
    internal void Write<T>(bool control,string name,T value) where T:class => WriteBytes(control,name,JsonSerializer.SerializeToUtf8Bytes(value,LeaseContract.Json));
    internal void WriteBytes(bool control,string name,ReadOnlySpan<byte> data) {
        if(data.Length is <=0 or >LeaseContract.MaxReceipt)throw new InvalidDataException("bounded receipt");
        string path=PathAt(control,name);
        string pending=path+"."+Guid.NewGuid().ToString("N")+".tmp";
        try {using(var stream=new FileStream(pending,FileMode.CreateNew,FileAccess.Write,FileShare.None,4096,FileOptions.WriteThrough)){stream.Write(data);stream.Flush(true);}File.Move(pending,path,false);}
        finally {if(File.Exists(pending))File.Delete(pending);}
    }
    internal byte[] ReadBytes(bool control,string name) {var path=PathAt(control,name);RequireRegularFile(path,LeaseContract.MaxReceipt);return File.ReadAllBytes(path);}
    internal T Read<T>(bool control,string name) where T:class => LeaseContract.Parse<T>(ReadBytes(control,name));
    internal async Task<T> Wait<T>(bool control,string name,TimeSpan time,CancellationToken token) where T:class {
        var clock=Stopwatch.StartNew();
        do {
            token.ThrowIfCancellationRequested();var p=PathAt(control,name);
            if(File.Exists(p))return Read<T>(control,name);
            await Task.Delay(75,token).ConfigureAwait(false);
        }while(clock.Elapsed<time);
        throw new TimeoutException("receipt deadline");
    }
}
