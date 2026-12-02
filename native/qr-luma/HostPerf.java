package io.weave.client.subscription;
import java.util.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

public class HostPerf {
 public static void main(String[] args) throws Exception {
  int w=1536,h=1024,n=w*h;
  boolean nativePath=args[0].equals("native");
  String text="fixture QR unicode 中文";
  BitMatrix qr=new QRCodeWriter().encode(text,BarcodeFormat.QR_CODE,w,h,Map.of(EncodeHintType.CHARACTER_SET,"UTF-8"));
  int[] bitmap=new int[n]; byte[] luminance=new byte[n]; int[] strip=new int[16*w];
  for(int i=0;i<n;i++)bitmap[i]=qr.get(i%w,i/w)?0:-1;
  for(boolean inverted:new boolean[]{false,true}) {
   if(inverted)for(int i=0;i<n;i++)bitmap[i]=~bitmap[i];
   long[][] readings=new long[4][101];
   for(int round=0;round<171;round++){
    long start=System.nanoTime(), copied=0, transformed=0;
    for(int y=0;y<h;y+=16){
      long a=System.nanoTime();
      System.arraycopy(bitmap,y*w,strip,0,strip.length);
      long b=System.nanoTime();
      QrLuma.INSTANCE.convert(strip,luminance,y*w,strip.length,nativePath?n:0);
      long c=System.nanoTime();
      copied+=b-a; transformed+=c-b;
    }
    long a=System.nanoTime();
    var found=QrImageTextDecoder.decode(new PlanarYUVLuminanceSource(luminance,w,h,0,0,w,h,false));
    long b=System.nanoTime();
    if(!found.equals(text))throw new AssertionError(found);
    if(round>=70){int i=round-70;readings[0][i]=copied;readings[1][i]=transformed;readings[2][i]=b-a;readings[3][i]=b-start;}
   }
   for(long[] samples:readings)Arrays.sort(samples);
   System.out.printf("native=%b inverted=%b extraction=%.3f convert=%.3f zxing=%.3f total=%.3f ms%n",nativePath,inverted,
       readings[0][50]/1e6,readings[1][50]/1e6,readings[2][50]/1e6,readings[3][50]/1e6);
  }
 }
}
