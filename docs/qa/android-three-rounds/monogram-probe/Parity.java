import java.net.*; import java.io.*; import java.util.*; import java.lang.reflect.*;
public class Parity{
 static Object[] load(String dir,String std) throws Exception{
 URLClassLoader cl=new URLClassLoader(new URL[]{new File(dir).toURI().toURL(),new File(std).toURI().toURL()},ClassLoader.getPlatformClassLoader());
 Class<?> c=cl.loadClass("io.weave.client.domain.ExitMonogram");return new Object[]{c.getField("INSTANCE").get(null),c.getMethod("of",String.class)};
 }
 public static void main(String[]z)throws Exception{Object[] a=load(z[0],z[2]),b=load(z[1],z[2]);String[] atoms={"Taiwan","hong kong","HongKong","台灣","日本","e","A","🇯","🇦","Paris","台灣","USA","los angeles","𐀀","\ud800","\udfff","\u0301","1","İ"," ","!","🪷","\n","", "japan", "India","Macau","🇭🇰","한국","99","seattle","h","Germany","sydney","france","Netherlands","amsterdam","京都","美國","香港","台湾","新加坡"};Random r=new Random(646613);for(int i=0;i<40000;i++){StringBuilder s=new StringBuilder();for(int j=r.nextInt(12);j>=0;j--)s.append(atoms[r.nextInt(atoms.length)]);String k=s.toString();Object x=((Method)a[1]).invoke(a[0],k),y=((Method)b[1]).invoke(b[0],k);if(!Objects.equals(x,y))throw new AssertionError(i+" "+k+" "+x+" "+y);}System.out.println("40000 fixed-seed rows agree with original production implementation");}
}
