package io.weave.client.subscription;

import static org.junit.Assert.assertEquals;
import org.junit.Test;
import java.net.InetAddress;
import java.net.Inet6Address;
import java.util.*;

public class PublicAddressBytesEquivalenceTest {
    private static boolean prior(InetAddress address) {
        List<Integer> b = new ArrayList<>();
        for (byte x : address.getAddress()) b.add(x & 255);
        if(b.size()==4)return ipv4(b);
        if(b.size()!=16 || address instanceof Inet6Address && ((Inet6Address)address).getScopeId()!=0)return false;
        boolean mapped=b.subList(0,10).stream().allMatch(x->x==0)&&b.get(10)==255&&b.get(11)==255;
        boolean nat64=b.subList(0,12).equals(Arrays.asList(0,100,255,155,0,0,0,0,0,0,0,0));
        if(mapped||nat64)return ipv4(b.subList(12,16));
        int x=b.get(0),y=b.get(1),z=b.get(2),w=b.get(3);
        if((x&0xe0)!=0x20)return false;
        if(x==0x20&&y==2)return false;
        if(x==0x20&&y==1&&(z<2||z==0x0d&&w==0xb8))return false;
        return !(x==0x3f&&y==0xff&&(z&0xf0)==0);
    }
    private static boolean ipv4(List<Integer> b){int a=b.get(0),c=b.get(1),d=b.get(2);return !(a==0||a==10||a==127||a>=224||(a==100&&c>=64&&c<=127)||(a==169&&c==254)||(a==172&&c>=16&&c<=31)||(a==192&&(c==168||(c==0&&(d==0||d==2))||(c==88&&d==99)))||(a==198&&(c==18||c==19||(c==51&&d==100)))||(a==203&&c==0&&d==113));}
    @Test public void binaryAddressObjectsPreserveOriginalDecisionWithoutDns() throws Exception {
        Random r=new Random(198);for(int i=0;i<8192;i++){byte[] a=new byte[(i%3==0)?4:16];r.nextBytes(a);if(a.length==16&&i%5==0){Arrays.fill(a,0,12,(byte)0);a[10]=(byte)255;a[11]=(byte)255;}if(a.length==16&&i%7==0){Arrays.fill(a,0,12,(byte)0);a[1]=100;a[2]=(byte)255;a[3]=(byte)155;}
            InetAddress address=a.length==4?InetAddress.getByAddress(a):Inet6Address.getByAddress(null,a,i%17==0?3:0);
            assertEquals(prior(address),PublicAddressBytes.isPublic(address));
        }
    }
}
