package io.weave.client.data;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;

/** Decode a bounded byte slice without a second full character buffer, including for CJK files. */
public final class StrictUtf8 {
    private StrictUtf8() {}

    public static String decode(byte[] bytes, int start, int length) throws CharacterCodingException {
        String text = new String(bytes, start, length, StandardCharsets.UTF_8);
        // String replaces malformed UTF-8 with U+FFFD. Only an actual replacement or a
        // legitimate literal U+FFFD needs the reporting decoder to distinguish those cases.
        if (text.indexOf('\uFFFD') >= 0) {
            var decoder = StandardCharsets.UTF_8.newDecoder();
            var input = ByteBuffer.wrap(bytes, start, length);
            var scratch = CharBuffer.allocate(Math.min(1024, length));
            CoderResult result;
            do {
                scratch.clear();
                result = decoder.decode(input, scratch, true);
                if (result.isError()) result.throwException();
            } while (result.isOverflow());
        }
        return text;
    }
}
