package dev.worldmirror.toolkit.anvil;

import io.github.billstark001.worldmirror.format.PackedPalette;
import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Conservative facts needed for overwrite decisions. */
record ChunkFacts(int dataVersion, int x, int z, long captureTimeMillis, boolean noBlocks) {
    static ChunkFacts from(NbtValue.CompoundValue chunk, int headerTimeSeconds) {
        Map<String, NbtValue> root = chunk.values();
        long capture = Integer.toUnsignedLong(headerTimeSeconds) * 1000;
        if (root.get("ReplayRecovered") instanceof NbtValue.CompoundValue replay
                && replay.values().get("CaptureTimestampMillis") instanceof NbtValue.LongValue time) {
            capture = time.value();
        }
        int version = requiredInt(root, "DataVersion");
        return new ChunkFacts(version, requiredInt(root, "xPos"), requiredInt(root, "zPos"), capture,
                version > 0 && noBlocks(root, AnvilVersion.chunk(version).blocks));
    }

    private static int requiredInt(Map<String, NbtValue> fields, String name) {
        if (fields.get(name) instanceof NbtValue.IntValue number)
            return number.value();
        throw new IllegalArgumentException("missing or invalid chunk " + name);
    }

    private static boolean noBlocks(Map<String, NbtValue> root, BlockStateFormat format) {
        if (root.containsKey("block_entities")
                && (!(root.get("block_entities") instanceof NbtValue.ListValue entities)
                        || !entities.values().isEmpty()))
            return false;
        if (!(root.get("sections") instanceof NbtValue.ListValue sections))
            return false;
        var heights = new HashSet<Byte>();
        boolean terrain = false;
        for (NbtValue entry : sections.values()) {
            if (!(entry instanceof NbtValue.CompoundValue section)
                    || !(section.values().get("Y") instanceof NbtValue.ByteValue y)
                    || !heights.add(y.value()))
                return false;
            if (lightOnly(section))
                continue;
            var palette = blockPalette(section);
            if (palette == null)
                return false;
            for (NbtValue state : palette.values())
                if (!BlockStateFormat.air(format.name(state)))
                    return false;
            terrain = true;
        }
        return terrain;
    }

    private static boolean lightOnly(NbtValue.CompoundValue section) {
        var fields = section.values();
        return !fields.containsKey("block_states") && !fields.containsKey("biomes")
                && !fields.containsKey("noise_biomes")
                && (fields.containsKey("BlockLight") || fields.containsKey("SkyLight"));
    }

    private static NbtValue.ListValue blockPalette(NbtValue.CompoundValue section) {
        if (!(section.values().get("block_states") instanceof NbtValue.CompoundValue states)
                || !(states.values().get("palette") instanceof NbtValue.ListValue palette))
            return null;
        var data = states.values().get("data");
        if (data != null && !(data instanceof NbtValue.LongArrayValue))
            return null;
        try {
            PackedPalette.validate(palette.values().size(), 4, 4096,
                    data == null ? null : ((NbtValue.LongArrayValue) data).value());
            return palette;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    /** The old exporter dropped air sections and wrote pre-26.3 state names in 26.3 exports. */
    static void requireImportable(NbtValue.CompoundValue chunk) throws IOException {
        var root = chunk.values();
        int version = requiredInt(root, "DataVersion");
        if (version <= 0)
            throw new IOException("invalid replay DataVersion");
        if (!NbtValue.stringValue("minecraft:full").equals(AnvilBiomes.status(root)))
            throw new IOException("analysis export does not contain a full chunk");
        var format = AnvilVersion.chunk(version).blocks;
        if (!(root.get("sections") instanceof NbtValue.ListValue sections))
            throw new IOException("missing replay sections");
        var terrain = new HashSet<Integer>();
        var all = new HashSet<Integer>();
        for (NbtValue entry : sections.values()) {
            if (!(entry instanceof NbtValue.CompoundValue section)
                    || !(section.values().get("Y") instanceof NbtValue.ByteValue y)
                    || !all.add((int) y.value()))
                throw new IOException("invalid or duplicate replay section");
            for (String key : java.util.List.of("BlockLight", "SkyLight"))
                if (section.values().containsKey(key)
                        && (!(section.values().get(key) instanceof NbtValue.ByteArrayValue light)
                                || light.value().length != 2048))
                    throw new IOException("invalid " + key + " at Y=" + y.value());
            if (lightOnly(section))
                continue;
            var palette = blockPalette(section);
            if (palette == null || !(section.values().get("biomes") instanceof NbtValue.CompoundValue))
                throw new IOException("invalid terrain section Y=" + y.value());
            terrain.add((int) y.value());
            for (var state : palette.values()) {
                String name = format.name(state);
                if (name == null || name.isBlank())
                    throw new IOException("invalid block state for DataVersion " + version
                            + " at Y=" + y.value() + "; re-export the original replay");
            }
        }
        if (terrain.isEmpty())
            throw new IOException("no replay terrain sections");
        checkEntities(root, terrain);
        if (!(root.get("ReplayRecovered") instanceof NbtValue.CompoundValue replay)
                || !(replay.values().get("CaptureTimestampMillis") instanceof NbtValue.LongValue captured)
                || captured.value() <= 0)
            throw new IOException("source chunk has no capture timestamp");
        if (replay.values().containsKey("Warnings"))
            throw new IOException("analysis export contains decode warnings, re-export the recording");
        if (!NbtValue.stringValue(AnalysisChunkBuilder.REPLAY_FORMAT).equals(replay.values().get("Format"))
                || !(replay.values().get("RawLightData") instanceof NbtValue.ByteArrayValue light))
            throw new IOException("missing or unsupported replay evidence, re-export the recording");
        checkCoverage(
                root.get("yPos"), replay.values().get("RawLevelChunkData"), light.value(), terrain, all);
    }

    private static void checkEntities(Map<String, NbtValue> root, Set<Integer> terrain) throws IOException {
        int chunkX = requiredInt(root, "xPos");
        int chunkZ = requiredInt(root, "zPos");
        if (!(root.get("block_entities") instanceof NbtValue.ListValue entities))
            throw new IOException("missing replay block entity list");
        record Position(int x, int y, int z) {}
        var occupied = new HashSet<Position>();
        for (var entry : entities.values()) {
            if (!(entry instanceof NbtValue.CompoundValue entity)
                    || !(entity.values().get("id") instanceof NbtValue.StringValue id) || id.value().isBlank()
                    || entity.values().containsKey("ReplayRawViewerNbt")
                    || entity.values().containsKey("ReplayNbtParseError"))
                throw new IOException("invalid replay block entity, re-export the recording");
            var fields = entity.values();
            if (!(fields.get("x") instanceof NbtValue.IntValue x)
                    || !(fields.get("y") instanceof NbtValue.IntValue y)
                    || !(fields.get("z") instanceof NbtValue.IntValue z) || x.value() >> 4 != chunkX
                    || z.value() >> 4 != chunkZ || !terrain.contains(y.value() >> 4)
                    || !occupied.add(new Position(x.value(), y.value(), z.value())))
                throw new IOException("invalid or duplicate block entity position");
        }
    }

    private static void checkCoverage(NbtValue base, NbtValue raw, byte[] light, Set<Integer> terrain,
            Set<Integer> all) throws IOException {
        if (!(base instanceof NbtValue.IntValue min) || !(raw instanceof NbtValue.ByteArrayValue bytes))
            throw new IOException("invalid raw replay section metadata");
        int count;
        try {
            count = ChunkSectionDecoder.sectionCount(bytes.value());
            new LightDataDecoder().decode(light, min.value() - 1, count);
        } catch (RuntimeException malformed) {
            throw new IOException("invalid raw replay section data", malformed);
        }
        if (terrain.size() != count)
            throw new IOException("incomplete replay sections; re-export the original replay");
        for (int i = 0; i < count; i++)
            if (!terrain.contains(min.value() + i))
                throw new IOException(
                        "missing replay section Y=" + (min.value() + i) + "; re-export the original replay");
        for (int y : all)
            if (y < min.value() - 1 || y > min.value() + count)
                throw new IOException("invalid replay light boundary Y=" + y);
    }
}
