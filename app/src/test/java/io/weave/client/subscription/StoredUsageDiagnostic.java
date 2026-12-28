package io.weave.client.subscription;
import java.math.BigInteger;
import java.lang.management.ManagementFactory;
import java.util.*;
public final class StoredUsageDiagnostic {
 static volatile Object sink;
 static final BigInteger MAX=BigInteger.valueOf(Long.MAX_VALUE);
 static final com.sun.management.ThreadMXBean bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
 static SubscriptionUsage oracle(String s){
  String[] f=s.split(",",-1);if(f.length!=4)return null;long[] vals=new long[4];for(int i=0;i<4;i++){if(f[i].isEmpty())return null;for(int k=0;k<f[i].length();k++)if(f[i].charAt(k)<'0'||f[i].charAt(k)>'9')return null;BigInteger x=new BigInteger(f[i]);if(x.compareTo(MAX)>0)return null;vals[i]=x.longValueExact();}
  return new SubscriptionUsage(vals[0],vals[1],vals[2],vals[3]==0?null:vals[3]);
 }
 static int tests;
 static void check(String s){var want=oracle(s);var old=PriorStoredUsageDecoder.decodeAscii(s);var cur=StoredUsageDecoder.decodeAscii(s);if(!Objects.equals(old,want)||!Objects.equals(cur,want))throw new AssertionError("parity "+s);tests++;}
 static String valid(Random r){return (r.nextLong()&Long.MAX_VALUE)+","+(r.nextLong()&Long.MAX_VALUE)+","+(r.nextLong()&Long.MAX_VALUE)+","+(r.nextBoolean()?0:(r.nextLong()&Long.MAX_VALUE));}
 static void parity(int fork){
  for(String s:new String[]{"0,0,0,0","1,2,3,4","9223372036854775807,12,999,9223372036854775807","9223372036854775808,0,0,0","09223372036854775807,0,0,0","0,0,0,0000000","","0,0,0,","0,0,0,0,","0,0,0,0,0","0,,0,0","-1,0,0,0","+1,0,0,0","１,0,0,0","١,0,0,0","0, 0,0,0","0,0,0,0\n","0,0,0,0\0"})check(s);
  for(int i=-20;i<=20;i++)for(int pos=0;pos<4;pos++){String[] a={"1","2","3","0"};a[pos]=MAX.add(BigInteger.valueOf(i)).toString();check(String.join(",",a));for(int z:new int[]{1,2,128}){a[pos]="0".repeat(z)+MAX.add(BigInteger.valueOf(i));check(String.join(",",a));}}
  Random r=new Random(198+fork);for(int i=0;i<20000;i++){String s=valid(r);check(s);int at=r.nextInt(s.length());char replacement=new char[]{'-','+',',',' ','x','9','０','\n','\u0000'}[r.nextInt(9)];check(s.substring(0,at)+replacement+s.substring(at+1));}
 }
 record Timing(long cpu,long bytes,long wall){}
 static Timing sample(String[] data,boolean current,int repeat){
  long id=Thread.currentThread().getId(),a=bean.getThreadAllocatedBytes(id),c=bean.getCurrentThreadCpuTime(),w=System.nanoTime();
  for(int i=0;i<repeat;i++)for(String s:data)sink=current?StoredUsageDecoder.decodeAscii(s):PriorStoredUsageDecoder.decodeAscii(s);
  return new Timing(bean.getCurrentThreadCpuTime()-c,bean.getThreadAllocatedBytes(id)-a,System.nanoTime()-w);
 }
 static String[] workload(int n,String label,Random r){
  String[] rows=new String[n];for(int i=0;i<n;i++){
   rows[i]=switch(label){case "normal"->r.nextInt(1_000_000)+","+(r.nextInt(100_000_000)+1000L)+","+(r.nextInt(1_000_000_000)+1_000_000_000L)+","+(r.nextBoolean()?0:1_700_000_000+r.nextInt(10_000_000));case "wide"->valid(r);default->i%4==0?"9223372036854775808,0,0,0":i%4==1?"+1,2,3,4":i%4==2?"0,0,０,0":valid(r);};}
  return rows;
 }
 static void benchmark(int fork,String label,int n){
  String[] rows=workload(n,label,new Random(198+n));int repeat=Math.max(2,2048/n);
  for(int i=0;i<30;i++){sample(rows,i%2==0,repeat);sample(rows,i%2!=0,repeat);}
  for(int i=0;i<60;i++){boolean first=(fork+i)%2==0;Timing a,b;if(first){a=sample(rows,false,repeat);b=sample(rows,true,repeat);}else{b=sample(rows,true,repeat);a=sample(rows,false,repeat);}
   System.out.printf(Locale.ROOT,"%d,%s,%d,%d,%d,%s,%d,%d,%d,%d,%d,%d%n",fork,label,n,repeat,i,first?"old":"new",a.cpu(),a.bytes(),a.wall(),b.cpu(),b.bytes(),b.wall());
  }
 }
 public static void main(String[] args){int fork=Integer.parseInt(args[0]);bean.setThreadAllocatedMemoryEnabled(true);bean.setThreadCpuTimeEnabled(true);parity(fork);System.err.println("exact Java decoder parity "+tests+" cases");System.out.println("fork,label,n,repeat,pair,first,old_cpu,old_alloc,old_wall,new_cpu,new_alloc,new_wall");for(String l:new String[]{"normal","wide","mixed"})for(int n:new int[]{16,256,4096})benchmark(fork,l,n);}
}
