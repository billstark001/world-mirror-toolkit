package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.core.ByteCursor;
import java.util.BitSet;
import java.util.LinkedHashMap;
import dev.worldmirror.toolkit.core.ParseException;
import java.util.Map;

final class LightDataDecoder {
    // One entry per signed-byte terrain Y, plus the two light boundaries.
    private static final int MAX_SECTIONS = 258;
    private static final int LIGHT_BYTES = 2048;

    DecodeResult decode(byte[] raw, int minLightSectionY, int terrainSections) {
        ByteCursor cursor = new ByteCursor(raw);
        try {
            if (terrainSections <= 0 || terrainSections > MAX_SECTIONS - 2)
                throw new IllegalArgumentException("invalid terrain height");
            int count = terrainSections + 2;
            BitSet skyMask = mask(cursor, count);
            BitSet blockMask = mask(cursor, count);
            // Known-empty layers have no arrays in either the packet or the saved terrain.
            if (skyMask.intersects(mask(cursor, count)) || blockMask.intersects(mask(cursor, count)))
                throw new IllegalArgumentException("conflicting light masks");
            var sky = updates(cursor, minLightSectionY, skyMask);
            var block = updates(cursor, minLightSectionY, blockMask);
            if (cursor.hasRemaining())
                throw new IllegalArgumentException("trailing light bytes");
            return new DecodeResult(sky, block);
        } catch (RuntimeException ex) {
            throw new ParseException(
                    "light decode failed at byte " + cursor.offset() + ": " + ex.getMessage(), ex);
        }
    }

    private static BitSet mask(ByteCursor cursor, int count) {
        int size = cursor.readVarInt();
        if (size < 0 || size > Math.ceilDiv(count, Long.SIZE))
            throw new IllegalArgumentException("invalid light mask size " + size);
        long[] words = new long[size];
        for (int i = 0; i < size; i++) words[i] = cursor.readLong();
        BitSet mask = BitSet.valueOf(words);
        if (mask.length() > count)
            throw new IllegalArgumentException("light mask out of range");
        return mask;
    }

    private static Map<Integer, byte[]> updates(ByteCursor cursor, int base, BitSet mask) {
        if (cursor.readVarInt() != mask.cardinality())
            throw new IllegalArgumentException("light array count differs from mask");
        var updates = new LinkedHashMap<Integer, byte[]>();
        for (int bit = mask.nextSetBit(0); bit >= 0; bit = mask.nextSetBit(bit + 1)) {
            if (cursor.readVarInt() != LIGHT_BYTES)
                throw new IllegalArgumentException("invalid light array size");
            updates.put(base + bit, cursor.readBytes(LIGHT_BYTES));
        }
        return updates;
    }

    record DecodeResult(Map<Integer, byte[]> sky, Map<Integer, byte[]> block) {}
}
