// QA-only, copied into a disposable publish source tree. Never a product file.
// Inspector-local synthetic session; does not change global WeaveAppModel state.
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

internal sealed class BatchAQaProbe : IDisposable
{
    private static readonly Guid SelectId = Guid.Parse("00000000-0000-0000-0000-000000000005");
    private static readonly Guid InsertId = Guid.Parse("00000000-0000-0000-0000-00000000000b");
    private static readonly Guid FaultId = Guid.Parse("00000000-0000-0000-0000-00000000000c");
    private readonly global::BatchAControllerFixture _fixture;
    private readonly MihomoController _controller;
    private readonly string _trace, _mode;
    private HashSet<FrameworkElement> _elements = new(ReferenceEqualityComparer.Instance);
    private HashSet<ListViewItem> _views = new(ReferenceEqualityComparer.Instance);
    private HashSet<ListViewItem> _priorViews = new(ReferenceEqualityComparer.Instance);
    private TaskCompletionSource<bool>? _hold;
    private TaskCompletionSource<bool>? _pendingCompletion;
    private int _generation, _events;
    private long _readStartTicks;
    private int _readTimingGeneration;
    private CancellationToken _readCaller;
    private bool _firstHeld, _faulted, _epochAway;
    internal ConnectionEndpoint Endpoint { get; } = new(0, false, new Dictionary<string,int>());
    internal bool Ready { get; private set; } = true;
    private string Locale => L.Language == "en" ? "en" : "zh";
    private bool LazyMode => !_mode.StartsWith("apps-", StringComparison.Ordinal);

    private BatchAQaProbe(string root, string mode)
    {
        _mode=mode;_trace=Path.Combine(root,"native-trace.jsonl");
        if (File.Exists(_trace)) throw new InvalidDataException("QA trace must be new.");
        string scenario=mode.StartsWith("apps-",StringComparison.Ordinal)?mode:"lazy100";
        _fixture=new global::BatchAControllerFixture(Path.Combine(root,"controller-fixtures.json"),scenario);
        _controller=new MihomoController(new RuntimeBundle {
            Directory=root,ConfigPath="",MixedPort=0,ControllerPort=1,ControllerSecret="",
            RequiresTun=false,ProxyTrafficLeaves=new HashSet<string>([global::BatchAControllerFixture.ProxyLeaf],StringComparer.Ordinal)},_fixture);
        Record("open",new { ready=Ready });
    }

    internal static BatchAQaProbe? Create()
    {
        var root=Environment.GetEnvironmentVariable("WEAVE_BATCH_A_QA_ROOT");
        if (string.IsNullOrEmpty(root))return null;
        var temp=Environment.GetEnvironmentVariable("RUNNER_TEMP")??throw new InvalidDataException("Missing disposable runner temp.");
        root=Path.GetFullPath(root);
        var rel=Path.GetRelativePath(Path.GetFullPath(temp),root);
        if (rel=="."||Path.IsPathRooted(rel)||rel==".."||rel.StartsWith(".."+Path.DirectorySeparatorChar,StringComparison.Ordinal))
            throw new InvalidDataException("QA path outside disposable runner temp.");
        if (!Directory.Exists(root))throw new DirectoryNotFoundException("QA root missing.");
        string mode=Environment.GetEnvironmentVariable("WEAVE_BATCH_A_QA_MODE")??"";
        if (mode is not ("baseline-lazy" or "candidate-lazy" or "fault-invalid" or "fault-com" or "cancel" or "epoch" or
            "apps-zero" or "apps-positive-zero" or "apps-25-75" or "apps-large"))
            throw new InvalidDataException("Unknown Batch A QA mode.");
        return new(root,mode);
    }

    private void Record(string kind,object value)
    {
        if (++_events>8000)throw new InvalidOperationException("QA trace event cap.");
        File.AppendAllText(_trace,JsonSerializer.Serialize(new { seq=_events,kind,mode=_mode,locale=Locale,generation=_generation,value })+"\n");
    }
    internal void BeginRead(bool apps)
    {
        if (apps || !LazyMode)return;
        _generation++;
        _priorViews=_views;_views=new(ReferenceEqualityComparer.Instance);_elements=new(ReferenceEqualityComparer.Instance);
        if (_generation==2 && _mode is not "cancel")_fixture.SetScenario("lazy100-fresh");
        if (_generation==1||(_generation==2&&(_mode is "cancel" or "epoch")))
        {
            _hold=_fixture.HoldNextConnectionsRead();_firstHeld=_generation==1;
        }
        Record("begin-read",new { apps,held=_hold is not null,requests=_fixture.Requests() });
    }
    internal void FilterChanged(string raw)
    {
        if (_firstHeld&&raw=="take-"&&_fixture.Requests().Any(x=>x.Op=="GET connections"))
        {
            _firstHeld=false;
            var h=_hold;_hold=null;
            Record("release-first-read",new { raw,requests=_fixture.Requests() });
            h?.TrySetResult(true);
        }
    }
    internal void TabChanged(bool apps)
    {
        if (_mode != "epoch" || _generation != 2 || _hold is null) return;
        if (apps) { _epochAway=true; Record("tab-away",new { requests=_fixture.Requests() }); }
        else if (_epochAway)
        {
            var h=_hold;_hold=null;
            Record("tab-back-release",new { requests=_fixture.Requests() });h.TrySetResult(true);
        }
    }
    internal async Task<ConnectionSnapshot> ReadAsync(ConnectionEndpoint session,CancellationToken token,bool apps)
    {
        if (!Ready||!ReferenceEquals(session,Endpoint))throw new IOException("Synthetic session expired.");
        var completion=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        _pendingCompletion=completion;
        try
        {
            _readCaller=token;
            _readTimingGeneration=_generation;
            // Timestamp before invoking the controller, which begins its own 4s deadline.
            _readStartTicks=Stopwatch.GetTimestamp();
            var pending=_controller.ListConnectionsAsync(token,apps);
            Record("read-start",new { apps,held=_hold is not null,readTimingGeneration=_readTimingGeneration,startTicks=_readStartTicks,frequency=Stopwatch.Frequency,requests=_fixture.Requests() });
            var value=await pending;
            if (!Ready||!ReferenceEquals(session,Endpoint))throw new IOException("Synthetic session expired.");
            Record("read-returned",new { apps,total=value.Total,requests=_fixture.Requests() });
            return value;
        }
        catch(OperationCanceledException)
        {
            Record("read-cancelled",new { apps,callerTokenCancelled=token.IsCancellationRequested,requests=_fixture.Requests() });throw;
        }
        finally
        {
            if(ReferenceEquals(_pendingCompletion,completion))_pendingCompletion=null;
            if(!_firstHeld)_hold=null;
            completion.TrySetResult(true);
        }
    }
    internal Task CloseAsync(ConnectionEndpoint session,Guid id,CancellationToken token)
    {
        if(!Ready||!ReferenceEquals(session,Endpoint))throw new IOException("Synthetic session expired.");
        return _controller.CloseConnectionAsync(id,token);
    }
    internal void BeforeFactory(Guid id,ListView list,Guid? selected)
    {
        if (_faulted||id!=FaultId||_mode is not ("fault-invalid" or "fault-com"))return;
        var actual=list.Items.OfType<ListViewItem>().Where(x=>x.Tag is Guid).Select(x=>(Guid)x.Tag!).ToArray();
        bool passed=actual.Length==11&&actual.Contains(InsertId)&&selected==SelectId;
        Record("before-fault",new { actualVisibleCount=actual.Length,visibleIds=actual,selected,inserted=actual.Contains(InsertId),faultAt=id,passed });
        if(!passed)throw new Exception("QA partial insertion precondition failed.");
        _faulted=true;
        if(_mode=="fault-invalid")throw new InvalidOperationException("Deliberate fixture failure.");
        throw new COMException("Deliberate fixture failure.",unchecked((int)0x80004005));
    }
    internal void CaughtFault(Exception error)=>Record("fault-caught",new { type=error.GetType().Name });
    internal void Element(FrameworkElement element)=>_elements.Add(element);
    internal void View(Guid id,ListViewItem view)
    {
        _views.Add(view);_elements.Add(view);
        AutomationProperties.SetAutomationId(view,"BatchA-row-"+id.ToString("D"));
    }
    internal void Rows(string kind,ConnectionSnapshot? current,int cached,int ordered,ListView list,
        string text,string term,bool canClose,Guid? selected)
    {
        if(!LazyMode)return;
        var visible=list.Items.OfType<ListViewItem>().Where(x=>x.Tag is Guid).ToArray();
        Record(kind,new { currentNull=current is null,cached,ordered,term,text,canClose,selected,
            visibleIds=visible.Select(x=>(Guid)x.Tag!).ToArray(),oldVisibleRefs=visible.Count(_priorViews.Contains),
            newViews=_views.Count,newElements=_elements.Count,oldFactoryRefs=_views.Count(_priorViews.Contains),requests=_fixture.Requests() });
    }
    internal void Apps(ConnectionSnapshot current,IEnumerable<(ActiveAppBytes Model,ListViewItem View)> rows)
    {
        if(LazyMode||current.Apps is not {} sample)return;
        var (down,up)=sample.ObservedBytes();
        var groups=rows.Select(x=>{
            if(x.View.Content is not StackPanel panel)throw new InvalidDataException("Wrong native app tile.");
            var labels=panel.Children.OfType<TextBlock>().ToArray();
            if(labels.Length!=2)throw new InvalidDataException("Wrong native app labels.");
            return new {name=x.Model.Name,connections=x.Model.Connections,download=x.Model.Download,upload=x.Model.Upload,
                visibleLabel=labels[0].Text,counterText=labels[1].Text,
                bars=panel.Children.OfType<ProgressBar>().Select(bar=>new {value=bar.Value,name=AutomationProperties.GetName(bar)}).ToArray()};
        }).ToArray();
        Record("apps-render",new { observedDownload=down,observedUpload=up,direct=sample.Direct,unclassified=sample.Unclassified,groups });
    }
    internal void PanelClosing()=>Record("panel-closing",new {
        readTimingGeneration=_readTimingGeneration,startTicks=_readStartTicks,nowTicks=Stopwatch.GetTimestamp(),frequency=Stopwatch.Frequency,
        callerTokenCancelled=_readCaller.IsCancellationRequested,readPending=_pendingCompletion is { Task.IsCompleted: false },requests=_fixture.Requests() });
    internal void PanelCancelled()=>Record("panel-cancelled",new {
        readTimingGeneration=_readTimingGeneration,startTicks=_readStartTicks,nowTicks=Stopwatch.GetTimestamp(),frequency=Stopwatch.Frequency,
        callerTokenCancelled=_readCaller.IsCancellationRequested,requests=_fixture.Requests() });
    internal async Task DrainAsync()
    {
        Ready=false;var p=_pendingCompletion?.Task;_hold?.TrySetCanceled();
        if(p is not null)
        {
            try { await p.WaitAsync(TimeSpan.FromSeconds(5)); }
            catch(Exception error) when(error is OperationCanceledException or TimeoutException or IOException)
            { Record("drain-observed",new { type=error.GetType().Name,requests=_fixture.Requests() }); }
        }
        Record("panel-closed",new { requests=_fixture.Requests() });
    }
    public void Dispose()=>_controller.Dispose();
}
