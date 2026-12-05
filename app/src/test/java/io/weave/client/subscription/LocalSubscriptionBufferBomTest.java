package io.weave.client.subscription;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class LocalSubscriptionBufferBomTest {
    @Test public void localDropsExactlyOneBomWhileRemotePreservesInput() throws Exception {
        for (String raw : new String[]{"", "\ufeff", "\ufeff\ufeff", "猫\ufeff🚀", "\ufeff🚀汉", "\ufeff"+"配置".repeat(50000)}) {
            byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
            LocalSubscriptionBuffer data = new LocalSubscriptionBuffer(0);
            data.write(bytes);
            assertEquals(raw, data.decodeUtf8());
            assertEquals(raw.startsWith("\ufeff") ? raw.substring(1) : raw, data.decodeLocalUtf8());
        }
    }
    @Test public void malformedTruncatedBomOrMalformedSuffixIsRejected() throws Exception {
        for (byte[] bytes : new byte[][]{{(byte)239}, {(byte)239,(byte)187}, {(byte)239,(byte)187,(byte)191,(byte)255}}) {
            LocalSubscriptionBuffer data = new LocalSubscriptionBuffer(0);
            data.write(bytes);
            assertThrows(CharacterCodingException.class, data::decodeLocalUtf8);
        }
    }
}
