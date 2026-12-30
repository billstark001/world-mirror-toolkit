package io.github.billstark001.worldmirror.legacy;

import dev.worldmirror.toolkit.core.ParseException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** Toolkit through 0.1.3 wrote supplementary code points as four-byte UTF-8 in disk NBT. */
public final class LegacyNbtString {
    private LegacyNbtString() {}

    public static String readFourByteUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new ParseException("Invalid legacy UTF-8 in saved NBT", invalid);
        }
    }
}
