import java.util.*;
class HostTiming {
    static volatile int sink;
    static String[] labels=new String[2048],pkgs=new String[2048],foldL=new String[2048],foldP=new String[2048];
    static String[] queries={"music","PLaYeR","org.example","app.17","absent query","2","BAT","com"};
    static boolean has(String h,String n){
        for(int i=0;i<=h.length()-n.length();i++) if(h.regionMatches(true,i,n,0,n.length())) return true;
        return false;
    }
    static int run(boolean prepared){
        int sum=0;
        for(int rep=0;rep<20;rep++) for(String q:queries) {
            String f=q.toLowerCase(Locale.ROOT);
            for(int i=0;i<2048;i++){
                if(prepared ? foldL[i].contains(f)||foldP[i].contains(f) : has(labels[i],q)||has(pkgs[i],q)) sum++;
            }
        }
        return sum;
    }
    public static void main(String[] args){
        String[] l={"Music Player","Photo Editor","Web Browser","Secure Notes","Calendar","Mail Client","Battery Monitor"};
        for(int i=0;i<2048;i++){labels[i]=l[i%7]+" "+i;pkgs[i]="org.example.app."+i;foldL[i]=labels[i].toLowerCase(Locale.ROOT);foldP[i]=pkgs[i].toLowerCase(Locale.ROOT);}
        boolean p=args.length>0; long[] times=new long[51];
        for(int rep=0;rep<61;rep++){
            long s=System.nanoTime();sink=run(p);
            if(rep>=10) times[rep-10]=(System.nanoTime()-s)/160;
        }
        Arrays.sort(times);
        System.out.println((p?"JVM prepared":"JVM regionMatches")+" median_ns/query="+times[25]+" p95="+times[48]+" checksum="+sink);
    }
}
