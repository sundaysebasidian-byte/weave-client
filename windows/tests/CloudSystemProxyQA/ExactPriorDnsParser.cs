global using System;
global using System.IO;
global using System.Collections.Generic;
global using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text.Json;
namespace Weave.Windows.Core.Tests;
internal static class CloudPublicProxyTransitTests {
    private const int MaxAnswer=64*1024;
    internal static bool PublicV4(string? value)
    {
        if (!IPAddress.TryParse(value, out var ip) || ip.AddressFamily != AddressFamily.InterNetwork || ip.ToString()!=value) return false;
        var a=ip.GetAddressBytes();
        return a[0] is >0 and <224 and not 10 and not 127 &&
            !(a[0]==100 && a[1] is >=64 and <=127) && !(a[0]==169 && a[1]==254) &&
            !(a[0]==172 && a[1] is >=16 and <=31) &&
            !(a[0]==192 && (a[1]==168 || a[1]==0 && a[2] is 0 or 2 || a[1]==88 && a[2]==99)) &&
            !(a[0]==198 && (a[1] is 18 or 19 || a[1]==51 && a[2]==100)) &&
            !(a[0]==203 && a[1]==0 && a[2]==113);
    }

    internal static string[] ExactDns(ReadOnlyMemory<byte> bytes)
    {
        if (bytes.Length is <=0 or >MaxAnswer) throw new InvalidDataException("Invalid neutral answer length.");
        using var json=JsonDocument.Parse(bytes);
        var root=json.RootElement;
        if(root.ValueKind!=JsonValueKind.Object || root.EnumerateObject().Select(x=>x.Name).Distinct(StringComparer.Ordinal).Count()!=root.EnumerateObject().Count() ||
           !root.TryGetProperty("Status",out var status) || status.ValueKind!=JsonValueKind.Number || !status.TryGetInt32(out int code) || code!=0 ||
           !root.TryGetProperty("Question",out var questions) || questions.ValueKind!=JsonValueKind.Array || questions.GetArrayLength()!=1 ||
           !ExactRow(questions[0],answer:false,out _) ||
           !root.TryGetProperty("Answer",out var answers) || answers.ValueKind!=JsonValueKind.Array || answers.GetArrayLength() is <=0 or >32)
          throw new InvalidDataException("Neutral DNS response not verified.");
        var ips=new List<string>();
        foreach(var r in answers.EnumerateArray())
        {
            if(!ExactRow(r,answer:true,out var ip) || !PublicV4(ip)) throw new InvalidDataException("Unexpected neutral answer.");
            ips.Add(ip!);
        }
        if(ips.Distinct(StringComparer.Ordinal).Count()!=ips.Count) throw new InvalidDataException("Duplicate answer.");
        return ips.Order(StringComparer.Ordinal).ToArray();
    }
    private static bool ExactRow(JsonElement row,bool answer,out string? ip)
    {
        ip=null;
        if(row.ValueKind!=JsonValueKind.Object || row.EnumerateObject().Select(x=>x.Name).Distinct(StringComparer.Ordinal).Count()!=row.EnumerateObject().Count() ||
           !row.TryGetProperty("name",out var name) || name.ValueKind!=JsonValueKind.String ||
           name.GetString() is not ("example.com" or "example.com.") ||
           !row.TryGetProperty("type",out var t) || t.ValueKind!=JsonValueKind.Number || !t.TryGetInt32(out int ty) || ty!=1) return false;
        if(!answer)return true;
        if(!row.TryGetProperty("data",out var d)||d.ValueKind!=JsonValueKind.String)return false;
        ip=d.GetString();return true;
    }

}
