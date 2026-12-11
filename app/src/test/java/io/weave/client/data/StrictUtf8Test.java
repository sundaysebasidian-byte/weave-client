package io.weave.client.data;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class StrictUtf8Test {
    @Test public void matchesReportingDecoderForBoundedSlicesAndLiteralReplacement() throws Exception {
        var random = new Random(1212);
        for (int i = 0; i < 4000; i++) {
            byte[] bytes = new byte[3 + random.nextInt(56)];
            random.nextBytes(bytes);
            int len = bytes.length - 3;
            String expected;
            try {
                expected = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 2, len)).toString();
            } catch (CharacterCodingException expectedFailure) {
                assertThrows(CharacterCodingException.class, () -> StrictUtf8.decode(bytes, 2, len)); continue;
            }
            assertEquals(expected, StrictUtf8.decode(bytes, 2, len));
        }
        String literal = ("文\uFFFD🙂").repeat(16000);
        byte[] bytes = literal.getBytes(StandardCharsets.UTF_8);
        assertEquals(literal, StrictUtf8.decode(bytes, 0, bytes.length));
        bytes[bytes.length-1] = (byte)0xff;
        assertThrows(CharacterCodingException.class, () -> StrictUtf8.decode(bytes, 0, bytes.length));
    }
}
