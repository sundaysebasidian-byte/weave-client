package io.weave.client.core.diagnostics;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class BoundedCoreResponseSmallBufferTest {
    @Test public void exactOriginalAndNewCapacityBoundariesPreserveAllBytesAndLimits() throws IOException {
        for(int n:new int[]{0,1,255,256,257,1023,1024,8191,8192,8193,16384}) {
            byte[] b=new byte[n];for(int i=0;i<n;i++)b[i]=(byte)(i*19);
            assertArrayEquals(b,BoundedCoreResponse.readBytes(new ByteArrayInputStream(b),n));
            assertArrayEquals(b,BoundedCoreResponse.readBytes(new ByteArrayInputStream(b),4*1024*1024));
            if(n>0)assertThrows(IllegalStateException.class,()->BoundedCoreResponse.readBytes(new ByteArrayInputStream(b),n-1));
        }
    }
    @Test public void fragmentedUTF8AndControllerHeaderAcrossPromotionRemainExact() throws IOException {
        String prefix="HTTP/1.0 200 OK\r\nX: "+"a".repeat(227)+"\r\n\r\n";
        String body="東京🚀".repeat(1200);
        byte[] bytes=(prefix+body).getBytes(StandardCharsets.UTF_8);
        InputStream fragmented=new ByteArrayInputStream(bytes){
            @Override public int read(byte[] b,int o,int n){return super.read(b,o,Math.min(n,3));}
        };
        assertEquals(body,BoundedCoreResponse.readControllerBody(fragmented,bytes.length,200,299));
    }
    @Test public void exactSmallHotspotAndCaptureResponsesRemainComplete() throws IOException {
        for(String json:new String[]{"{\"upload\":12345,\"download\":67890}","{\"running\":true,\"uid\":10215,\"startedAt\":100,\"endedAt\":0,\"packets\":14,\"bytes\":12345,\"dropped\":0,\"unknown\":0,\"limitBytes\":1048576,\"limitSeconds\":60,\"reason\":\"\"}"}) {
            byte[] bytes=("HTTP/1.0 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n"+json).getBytes(StandardCharsets.UTF_8);
            assertTrue(bytes.length<256);
            assertEquals(json,BoundedCoreResponse.readControllerBody(new ByteArrayInputStream(bytes),16384,200,299));
        }
    }
}
