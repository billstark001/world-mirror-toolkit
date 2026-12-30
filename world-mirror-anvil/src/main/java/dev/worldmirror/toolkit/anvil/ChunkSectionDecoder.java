package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.core.ByteCursor;
import dev.worldmirror.toolkit.core.ParseException;
import io.github.billstark001.worldmirror.format.BiomePalette;
import io.github.billstark001.worldmirror.format.PackedPalette;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/** Full LevelChunkWithLight section buffers through 26.3. Air still carries a biome grid. */
final class ChunkSectionDecoder {
    private static final int BLOCK_ENTRIES = 4096;
    private static final int BIOME_ENTRIES = 64;

    record DecodeResult(List<NbtValue.CompoundValue> sections, boolean hasBlocks) {}

    DecodeResult decode(byte[] raw, RegistryMappings mappings, int minSectionY, Map<Integer, String> biomes) {
        if (biomes.isEmpty())
            throw new ParseException("replay contains no biome registry");
        return decode(raw, mappings, minSectionY, biomes::get);
    }

    DecodeResult decode(
            byte[] raw, RegistryMappings mappings, int minSectionY, IntFunction<String> biomeName) {
        ByteCursor cursor = new ByteCursor(raw);
        List<NbtValue.CompoundValue> sections = new ArrayList<>();
        boolean hasBlocks = false;
        while (cursor.hasRemaining()) {
            int y = minSectionY + sections.size();
            try {
                if (y < Byte.MIN_VALUE || y > Byte.MAX_VALUE)
                    throw new IllegalArgumentException("section Y out of range: " + y);
                var source = readSection(cursor);
                var blocks = blockStates(source.blocks(), mappings);
                hasBlocks |= blocks.hasBlocks();
                var section = new LinkedHashMap<String, NbtValue>();
                section.put("Y", NbtValue.byteValue(y));
                section.put("block_states", blocks.states());
                section.put("biomes", biomeTag(source.biomes(), biomeName));
                sections.add(NbtValue.compound(section));
            } catch (RuntimeException ex) {
                throw new ParseException("section Y=" + y + " decode failed at byte " + cursor.offset(), ex);
            }
        }
        return new DecodeResult(List.copyOf(sections), hasBlocks);
    }

    /** Compare older analysis outputs with their own captured bytes without guessing dimension height. */
    static int sectionCount(byte[] raw) {
        var cursor = new ByteCursor(raw);
        int count = 0;
        while (cursor.hasRemaining()) {
            var section = readSection(cursor);
            section.blocks().validateIndices(BLOCK_ENTRIES);
            section.biomes().validateIndices(BIOME_ENTRIES);
            if (++count > 256)
                throw new ParseException("too many sections in a replay column");
        }
        return count;
    }

    private record Section(Palette blocks, Palette biomes) {}

    private static Section readSection(ByteCursor cursor) {
        // Both population counts are hints. Use actual block samples for the whole-column decision.
        cursor.readShort();
        cursor.readShort();
        return new Section(readPalette(cursor, BLOCK_ENTRIES, 9), readPalette(cursor, BIOME_ENTRIES, 4));
    }

    /** An empty local table denotes global IDs in the packed words. */
    private record Palette(int bits, int[] local, long[] words) {
        int index(int cell) {
            return PackedPalette.cell(words, bits, cell);
        }

        void validateIndices(int entries) {
            if (local.length > 0 && local.length < (1 << bits))
                for (int i = 0; i < entries; i++) globalId(i);
        }

        int globalId(int cell) {
            int value = index(cell);
            if (local.length == 0)
                return value;
            if (value >= local.length)
                throw new IllegalArgumentException("invalid local palette index " + value);
            return local[value];
        }
    }

    private static Palette readPalette(ByteCursor cursor, int entries, int globalThreshold) {
        int bits = cursor.readUnsignedByte();
        if (bits > 31)
            throw new IllegalArgumentException("invalid palette width " + bits);
        int[] local = new int[0];
        if (bits < globalThreshold) {
            int size = bits == 0 ? 1 : cursor.readVarInt();
            if (size < 1 || size > 1 << bits)
                throw new IllegalArgumentException(
                        "invalid local palette size " + size + " for " + bits + " bits");
            local = new int[size];
            for (int i = 0; i < size; i++) {
                local[i] = cursor.readVarInt();
                if (local[i] < 0)
                    throw new IllegalArgumentException("negative palette id");
            }
        }
        // These protocols use a fixed-length array with no length prefix.
        long[] words = new long[PackedPalette.wordCount(entries, bits)];
        for (int i = 0; i < words.length; i++) words[i] = cursor.readLong();
        return new Palette(bits, local, words);
    }

    private record Blocks(NbtValue.CompoundValue states, boolean hasBlocks) {}

    private static Blocks blockStates(Palette source, RegistryMappings mappings) {
        var palette = new ArrayList<NbtValue>();
        boolean hasBlocks = false;
        long[] data;
        if (source.local().length == 0) {
            var indices = new LinkedHashMap<Integer, Integer>();
            var values = new int[BLOCK_ENTRIES];
            for (int cell = 0; cell < BLOCK_ENTRIES; cell++)
                values[cell] = indices.computeIfAbsent(source.globalId(cell), ignored -> indices.size());
            for (int id : indices.keySet()) {
                palette.add(mappings.blockStateNbt(id));
                hasBlocks |= !BlockStateFormat.air(mappings.blockStateName(id));
            }
            data = PackedPalette.pack(palette.size(), 4, values);
        } else {
            boolean[] solid = new boolean[source.local().length];
            for (int id : source.local()) {
                solid[palette.size()] = !BlockStateFormat.air(mappings.blockStateName(id));
                palette.add(mappings.blockStateNbt(id));
            }
            int diskBits = solid.length == 1 ? 0 : Math.max(4, PackedPalette.bits(solid.length));
            int[] values = source.bits() == diskBits ? null : new int[BLOCK_ENTRIES];
            if (source.bits() == 0) {
                hasBlocks = solid[0];
            } else {
                hasBlocks = readLocalBlocks(source, solid, values);
            }
            data = values != null   ? PackedPalette.pack(solid.length, 4, values)
                    : diskBits == 0 ? null
                                    : source.words();
        }
        Map<String, NbtValue> fields = new LinkedHashMap<>();
        fields.put("palette", NbtValue.list(NbtTagId.COMPOUND, List.copyOf(palette)));
        if (data != null)
            fields.put("data", NbtValue.longArray(data));
        return new Blocks(NbtValue.compound(fields), hasBlocks);
    }

    private static boolean readLocalBlocks(Palette source, boolean[] solid, int[] values) {
        boolean found = false;
        for (int cell = 0; cell < BLOCK_ENTRIES; cell++) {
            int index = source.index(cell);
            if (index >= solid.length)
                throw new IllegalArgumentException("invalid local block index " + index);
            if (values != null)
                values[cell] = index;
            found |= solid[index];
        }
        return found;
    }

    private static NbtValue.CompoundValue biomeTag(Palette source, IntFunction<String> biomeName) {
        BiomePalette palette;
        if (source.bits() == 0) {
            palette = BiomePalette.read(
                    List.of(requireBiome(biomeName, source.globalId(0))), null, BIOME_ENTRIES);
        } else {
            var samples = new ArrayList<String>(BIOME_ENTRIES);
            for (int cell = 0; cell < BIOME_ENTRIES; cell++)
                samples.add(requireBiome(biomeName, source.globalId(cell)));
            palette = BiomePalette.pack(samples);
        }
        return AnvilBiomes.encode(palette);
    }

    private static String requireBiome(IntFunction<String> names, int id) {
        String name = names.apply(id);
        if (name == null)
            throw new IllegalArgumentException("unknown biome registry id " + id);
        return name;
    }
}
