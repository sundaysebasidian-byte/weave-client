package io.weave.client.core.diagnostics;

import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BoundedLogLineScratchRegressionTest {
    @Test public void crossesChunksAndPromotesWithoutMutatingPreviouslyReturnedValues() throws IOException {
        Reader input = new FilterReader(new StringReader("short\r\n"+"x".repeat(128)+"\n"+"Y".repeat(8192)+"\n"+"shorter\n")) {
            @Override public int read(char[] b, int off, int len) throws IOException { return super.read(b, off, Math.min(len, 7)); }
        };
        BoundedLogLineReader reader = new BoundedLogLineReader(input,8192);
        String first=reader.readLine(), small=reader.readLine();
        assertEquals("short",first);assertEquals("x".repeat(128),small);
        assertEquals("Y".repeat(8192),reader.readLine());assertEquals("shorter",reader.readLine());assertNull(reader.readLine());
        assertEquals("short",first);assertEquals("x".repeat(128),small);
    }
    @Test public void respectsTinyAndZeroLimitsIncludingSpanningOverlength() throws IOException {
        for(int cap:new int[]{0,1,7,128,129}) {
            String exact="x".repeat(cap);
            BoundedLogLineReader r=new BoundedLogLineReader(new StringReader(exact+"\n"+exact+"y\n\n"),cap);
            assertEquals(exact,r.readLine());assertEquals("",r.readLine());assertEquals("",r.readLine());assertNull(r.readLine());
        }
        assertThrows(NegativeArraySizeException.class,()->new BoundedLogLineReader(new StringReader(""),-1));
    }
    @Test public void doesNotConsumeNextRecordAfterFragmentedOversizeOrFinalUnterminated() throws IOException {
        Reader input=new FilterReader(new StringReader("HTTP/1.1 200 OK\r\nX: y\r\n\r\n"+"a".repeat(8193)+"\r\nlast")) {
            @Override public int read(char[] b,int off,int len)throws IOException {return super.read(b,off,Math.min(len,113));}
        };
        BoundedLogLineReader r=new BoundedLogLineReader(input,8192);
        r.readHttpHeaders();assertEquals("",r.readLine());assertEquals("last",r.readLine());assertNull(r.readLine());
    }
}
