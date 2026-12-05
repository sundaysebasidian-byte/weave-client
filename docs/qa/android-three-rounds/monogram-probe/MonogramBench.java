import io.weave.client.domain.ExitMonogram;
import java.util.*;
public class MonogramBench {
 static volatile int sink;
 static int run(String[] names,int loops) {int h=1;for(int l=0;l<loops;l++)for(String name:names)h=h*31+Objects.hashCode(ExitMonogram.INSTANCE.of(name));return h;}
 public static void main(String[]args) {
 String[] names=new String[512];String[] s={"⭐ US Seoul", "日本 大阪","Node 029","東京 tokyo A","Hong Kong / UK", "US 🇺🇸 25", "temporary","alpha-sydney","Jerusalem","West Paris","San Jose 03","South Korea","Europe","澳门 深圳","Australia","🇯🇵"};
 for(int i=0;i<names.length;i++)names[i]=s[i%s.length]+"-"+(i*31);
 long n=System.nanoTime();sink=run(names,1);System.out.print((System.nanoTime()-n)/1000+" ");
 for(int k=0;k<12;k++)sink=run(names,8);
 long[] t=new long[31];for(int k=0;k<t.length;k++){n=System.nanoTime();sink=run(names,12);t[k]=(System.nanoTime()-n)/(12*names.length);}
 Arrays.sort(t);System.out.println(t[15]+" "+t[29]+" "+sink);
 }
}
