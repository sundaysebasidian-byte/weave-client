package io.weave.client.subscription;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import static org.junit.Assert.*;

public class BoundedSubscriptionReadsTest {
    @Test public void sharesOneExactByteBudgetEvenAcrossGrowthAndShortReads() throws Exception {
        for (int size : new int[] {0, 1, 17, 4095, 4096, 4097, 32767, 32768, 32769, 65536}) {
            byte[] source = new byte[size];
            Arrays.fill(source, (byte)'x');
            var slow = new ByteArrayInputStream(source) {
                boolean zero = true;
                @Override public int read(byte[] b, int off, int n) {
                    zero = !zero;
                    return zero && n > 0 ? 0 : super.read(b, off, Math.min(n, 173));
                }
            };
            assertEquals("x".repeat(size), LocalSubscriptionBuffer.readBounded(slow, size, () -> {}).decodeUtf8());
            var over = new ByteArrayInputStream(Arrays.copyOf(source, size + 2));
            assertNull(LocalSubscriptionBuffer.readBounded(over, size, () -> {}));
            assertEquals("consume no more than one excess byte", 1, over.available());
        }
    }
    @Test public void providerCancellationIsNotConvertedToSuccessfulPartialFiles() {
        var stream = new ByteArrayInputStream(new byte[5000]);
        assertThrows(CancellationException.class, () -> LocalSubscriptionBuffer.readBounded(stream, 5000,
            () -> { if (stream.available() < 5000) throw new CancellationException(); }));
        assertEquals(904, stream.available());
    }
}
