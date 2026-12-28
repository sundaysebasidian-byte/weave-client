package io.weave.client.subscription;

import org.junit.Test;
import java.math.BigInteger;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class StoredUsageDecoderOverflowTest {
    @Test public void fixedOverflowQuotientPreservesAllFourFieldBoundaries() {
        BigInteger maximum = BigInteger.valueOf(Long.MAX_VALUE);
        for (int position = 0; position < 4; position++) {
            for (int offset = -12; offset <= 12; offset++) {
                BigInteger value = maximum.add(BigInteger.valueOf(offset));
                for (String leading : new String[]{"", "0", "00000000000000000000"}) {
                    String[] fields = {"1", "2", "3", "0"};
                    fields[position] = leading + value;
                    SubscriptionUsage actual = StoredUsageDecoder.decodeAscii(String.join(",", fields));
                    if (offset > 0) {
                        assertNull(actual);
                    } else {
                        long[] expected = {1, 2, 3, 0};
                        expected[position] = value.longValueExact();
                        assertEquals(new SubscriptionUsage(expected[0], expected[1], expected[2],
                                expected[3] == 0 ? null : expected[3]), actual);
                    }
                }
            }
        }
        for (String invalid : new String[]{"0,0,0,", "0,,0,0", "0,0,0,0,0", "-1,0,0,0",
                "+1,0,0,0", "１,0,0,0", "١,0,0,0", "0,0,0,0\n"}) {
            assertNull(StoredUsageDecoder.decodeAscii(invalid));
        }
        assertEquals(new SubscriptionUsage(0, 0, 0, null), StoredUsageDecoder.decodeAscii("0,0,0,000"));
    }
}
