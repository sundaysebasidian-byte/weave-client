package io.weave.client.qa;

import java.util.*;
import java.util.regex.*;

/** Pure qualification for the dedicated, disposable picker. Android netd uses
 * per-interface policy tables; a successful empty main-table query is not
 * evidence that an application's default network is absent. No traffic sent. */
final class ManagedPickerNetworkGate {
    private static final Pattern IFACE = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");
    private static final Pattern SYSTEM = Pattern.compile("(?m)^\\s*Active default network:\\s*(none|[1-9][0-9]*)\\s*$");
    static final class RouteTables {
        final Set<String> ipv4,ipv6;
        RouteTables(String a,String b){this(a,b,"","");}
        RouteTables(String a,String b,String rules4,String rules6){
            ipv4=interfaces(a,"0.0.0.0/0",rules4);ipv6=interfaces(b,"::/0",rules6);
        }
    }
    /** Android16 netd DummyNetwork.cpp: the system-only dummy0 defaults
     * deliberately drop packets and application sockets cannot use them.
     * Exclude only the exact observed direct static dummy routes, and only
     * when both exact restricted oif policy rules and unreachable fallback
     * are independently present. Unknown dummy shapes remain real defaults. */
    static boolean dummyRules(String rules){
        int root=0,all=0,terminal=0;
        for(String line:rules.split("\\R")){
            String row=line.trim().replaceAll("\\s+"," ");
            if(row.equals("11000: from all iif lo oif dummy0 uidrange 0-0 lookup dummy0"))root++;
            else if(row.equals("17000: from all iif lo oif dummy0 lookup dummy0"))all++;
            else if(row.equals("32000: from all unreachable"))terminal++;
            else if(Pattern.compile("(?:^| )dummy0(?: |$)").matcher(row).find())return false;
        }
        return root==1&&all==1&&terminal==1;
    }
    static boolean canonicalDummy(String row,String family,String rules){
        String t=row.trim().replaceAll("\\s+"," ");
        String expected=family.equals("0.0.0.0/0")?
            "default dev dummy0 table dummy0 proto static scope link":
            "default dev dummy0 table dummy0 proto static metric 1024 pref medium";
        return t.equals(expected)&&dummyRules(rules);
    }
    static Set<String> interfaces(String text,String family,String rules){
        Set<String> out=new TreeSet<>();
        for(String line:text.split("\\R")){
            String t=line.trim();if(t.isEmpty())continue;
            if(canonicalDummy(t,family,rules))continue;
            String[] w=t.split("\\s+");int i=0;
            if(Arrays.asList("unreachable","blackhole","prohibit","throw").contains(w[0])){
                // Negative routes cannot provide an Internet default.
                continue;
            }
            if(w[0].equals("unicast"))i++;
            if(i>=w.length)throw new IllegalArgumentException("ambiguous route type");
            String dest=w[i];
            if(!dest.equals("default")&&!dest.equals(family)){
                if(i==0&&w.length>1&&(w[1].equals("default")||w[1].equals(family)))throw new IllegalArgumentException("unknown default route type");
                continue;
            }
            String dev=null;
            for(int j=i+1;j+1<w.length;j++)if(w[j].equals("dev")){
                if(dev!=null)throw new IllegalArgumentException("ambiguous default interface");
                dev=w[j+1];
            }
            if(dev==null||!IFACE.matcher(dev).matches())throw new IllegalArgumentException("unclassified unicast default route");
            out.add(dev);
        }
        return out;
    }
    static String defaultNetwork(String connectivity){
        Matcher m=SYSTEM.matcher(connectivity);if(!m.find())throw new IllegalArgumentException("missing system default network");
        String answer=m.group(1);if(m.find())throw new IllegalArgumentException("ambiguous system default network");return answer;
    }
    static final class Row {
        final String id,iface;
        final boolean internet,notVpn,vpn,ipv4,ipv6;
        Row(String id,String iface,boolean internet,boolean notVpn,boolean vpn,boolean ipv4,boolean ipv6){
            if(!id.matches("[1-9][0-9]*")||!(iface.isEmpty()||IFACE.matcher(iface).matches()))throw new IllegalArgumentException("bad network row");
            this.id=id;this.iface=iface;this.internet=internet;this.notVpn=notVpn;this.vpn=vpn;this.ipv4=ipv4;this.ipv6=ipv6;
        }
    }
    static boolean qualifies(boolean online,boolean complete,String activeBefore,String activeAfter,List<Row> rows,RouteTables tables,String system){
        if(!complete||!activeBefore.equals(activeAfter))return false;
        Set<String> seen=new HashSet<>();Row active=null;
        boolean internetDefault=false;
        for(Row row:rows){
            if(!seen.add(row.id))return false;
            if(row.id.equals(activeBefore))active=row;
            if(row.internet&&(row.ipv4||row.ipv6))internetDefault=true;
        }
        if(!online)return activeBefore.isEmpty()&&system.equals("none")&&!internetDefault&&tables.ipv4.isEmpty()&&tables.ipv6.isEmpty();
        if(activeBefore.isEmpty()||!system.equals(activeBefore)||active==null||!active.internet||!active.notVpn||active.vpn||active.iface.isEmpty()||active.iface.equals("dummy0")||! (active.ipv4||active.ipv6))return false;
        // Every default address family reported by the active framework network
        // must be backed by the matching interface's real unicast policy route.
        return (!active.ipv4||tables.ipv4.contains(active.iface))&&(!active.ipv6||tables.ipv6.contains(active.iface));
    }
}
