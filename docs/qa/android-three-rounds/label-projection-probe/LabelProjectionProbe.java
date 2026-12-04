import com.sun.management.ThreadMXBean;
import io.weave.client.domain.ProxyNode;
import io.weave.client.routing.NodeRef;
import io.weave.client.ui.RouteNodeNamesKt;
import io.weave.client.ui.RouteNodeNamesTrialKt;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.*;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

class LabelProjectionProbe {
    record Input(List<ProxyNode> nodes,List<NodeRef> selected) {}
    private static volatile Map<NodeRef,String> sink;
    private static final Function0<Unit> ACTIVE = () -> Unit.INSTANCE;
    private static final ThreadMXBean BEAN=(ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final long THREAD=Thread.currentThread().getId();

    static Input generate(int n,int selected,int seed) {
        Random r=new Random(seed);
        var nodes=new ArrayList<ProxyNode>(); var picks=new ArrayList<NodeRef>();
        for(int i=0;i<n;i++) {
            var p="provider-"+i%8; var id="id-"+i/9;
            nodes.add(new ProxyNode(id,"标签 "+i+"　🐈", "",p,"fixture",null,false));
        }
        for(int i=0;i<selected;i++) {
            var row=nodes.get(r.nextInt(n));
            picks.add(new NodeRef(row.getSubscriptionId(),row.getId()));
        }
        return new Input(nodes,picks);
    }
    static Map<NodeRef,String> run(Input x,boolean trial,Function0<Unit> check) {
        return trial ? RouteNodeNamesTrialKt.trialRouteNodeNames(x.nodes,x.selected,check)
                     : RouteNodeNamesKt.routeNodeNames(x.nodes,x.selected,check);
    }
    static byte[] labels(Map<NodeRef,String> result) {
        var s=new StringBuilder();
        result.forEach((ref,label)->s.append(ref.getSubscriptionId()).append(' ').append(ref.getNodeId()).append(' ').append(label).append('\n'));
        return s.toString().getBytes(StandardCharsets.UTF_8);
    }
    static void parity() {
        for(int i=0;i<600;i++) {
            var x=generate(40+i%250,i%95,i);
            var before=run(x,false,null);
            if (!Arrays.equals(labels(before),labels(run(x,true,null)))) throw new AssertionError("parity "+i);
            int terminal=i%5+1;
            for (boolean trial:List.of(false,true)) {
                int[] step={0};
                boolean cancelled=false;
                try {
                    run(x,trial,()->{if (++step[0]==terminal) throw new NoSuchElementException();return Unit.INSTANCE;});
                } catch(NoSuchElementException e){cancelled=true;}
                if (cancelled!=(!x.selected.isEmpty() && terminal<=(x.nodes.size()+127)/128))
                    throw new AssertionError("cancellation "+i);
            }
        }
    }
    static void batch(String label,Input x,boolean trial,int iterations,int round) {
        long mem=BEAN.getThreadAllocatedBytes(THREAD), t=System.nanoTime();
        for(int i=0;i<iterations;i++) sink=run(x,trial,ACTIVE);
        long elapsed=System.nanoTime()-t, allocated=BEAN.getThreadAllocatedBytes(THREAD)-mem;
        System.out.printf(Locale.ROOT,"%s\t%d\t%s\t%.2f\t%.2f\t%d%n",label,round,trial?"trial":"original",
                (double)elapsed/iterations/1000,(double)allocated/iterations,sink.size());
    }
    public static void main(String[] args) {
        parity();
        var inputs=List.of(generate(256,12,14),generate(4096,16,51),generate(16384,80,16));
        for(int m=0;m<inputs.size();m++) {
            var x=inputs.get(m); String label=x.nodes.size()+"/"+x.selected.size();
            int reps=Math.max(200,600_000/x.nodes.size());
            for(int i=0;i<1000;i++) {sink=run(x,false,ACTIVE);sink=run(x,true,ACTIVE);}
            boolean reverse=args.length>0 && args[0].equals("BA");
            for(int i=0;i<6;i++) {
                boolean first=reverse ^ (i%2==1);
                batch(label,x,first,reps,i);batch(label,x,!first,reps,i);
            }
        }
    }
}
