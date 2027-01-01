using System.Diagnostics;
using System.Text.Json;
namespace Weave.Windows.Core.Tests;
public class PickerCostTests
{
    private sealed record MemberRow(NamedExitMember Member,string Label);
    private sealed record Row(ProxyNode Node,bool Tested,int? Delay);
    [Fact]
    public void Search()
    {
        var nodes=Enumerable.Range(0,10000).Select(i=>new ProxyNode{Id="n"+i,Name=$"Node {i:D5}",RawName=$"Node {i:D5}",Protocol="http",Index=i}).ToList();
        var profiles=SavedRouteEditor.GroupNodeLabels([new SubscriptionRecord{Id="p",Name="Provider",Nodes=nodes,Payload="",ProviderYaml="",Source=""}]);
        var members=nodes.Take(128).Select(n=>NamedExitMember.Node("p",n.Id)).ToList();
        MemberRow[] Old(string text) => profiles.SelectMany(p=>p.Nodes.Value.Select(n=>new MemberRow(NamedExitMember.Node(p.Id,n.Key),n.Value)))
            .Where(x=>!members.Contains(x.Member)&&(text.Length==0||x.Label.Contains(text,StringComparison.OrdinalIgnoreCase))).Take(301).ToArray();
        MemberRow[] New(string text) => SavedRouteEditor.GroupNodeCandidates(profiles,members,text).Select(n=>new MemberRow(n.Member,n.Label)).Take(301).ToArray();
        Row[] rows=nodes.Select(n=>new Row(n,n.Index%3!=0,n.Index%3==0?null:n.Index%89)).ToArray();
        Row[] Rank(Row[] input)=>NodeTableOrdering.Rank(input,NodeTableOrder.Latency,r=>r.Node,r=>r.Tested,r=>r.Delay);
        var ordered=Rank(rows);
        Row[] Reorder(string q)=>Rank(rows.Where(r=>NodeProbePlan.MatchesFilter(r.Node,"","*",q)).ToArray());
        Row[] Reuse(string q) {
            var list=new List<Row>();
            foreach(var row in ordered) if(NodeProbePlan.MatchesFilter(row.Node,"","*",q))list.Add(row);
            return list.ToArray();
        }
        var result = new List<object>();
        void Measure(string mode,string query,Func<Array> f){
            for(int i=0;i<4;i++) f();
            var times=new List<double>();var allocations=new List<long>();
            var hits=0;
            for(int i=0;i<21;i++){
                var a=GC.GetAllocatedBytesForCurrentThread();
                var t=Stopwatch.GetTimestamp();
                hits=f().Length;
                var ms=Stopwatch.GetElapsedTime(t).TotalMilliseconds;
                var bytes=GC.GetAllocatedBytesForCurrentThread()-a;
                times.Add(ms);allocations.Add(bytes);
            }
            result.Add(new{mode,query,hits,ms=times.Order().ElementAt(10),bytes=allocations.Order().ElementAt(10)});
        }
        foreach(var q in new[]{"node","0999","nomatch"}){
            Assert.Equal(Old(q),New(q));Assert.Equal(Reorder(q),Reuse(q));
            Measure("group-014",q,()=>Old(q));Measure("group-015",q,()=>New(q));
            Measure("filter-sort",q,()=>Reorder(q));Measure("ranked-filter",q,()=>Reuse(q));
        }
        File.WriteAllText(Path.Combine(Environment.GetEnvironmentVariable("RUNNER_TEMP")!,"picker.json"),JsonSerializer.Serialize(result));
    }
}