package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.core.ParseException;
import dev.worldmirror.toolkit.protocol.DecodedChunkPacket;
import dev.worldmirror.toolkit.schema.ProtocolSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Builds an audit-friendly Anvil chunk root from replay-derived data. */
public final class AnalysisChunkBuilder {
    static final String REPLAY_FORMAT = "world-mirror-toolkit.analysis.v2";
    private final ProtocolSchema schema;
    private final RegistryMappings mappings;
    private final ChunkSectionDecoder sectionDecoder = new ChunkSectionDecoder();
    private final LightDataDecoder lightDecoder = new LightDataDecoder();
    private final PortableNbtParser nbtParser = new PortableNbtParser();

    public AnalysisChunkBuilder(ProtocolSchema schema, RegistryMappings mappings) {
        if (schema.dataVersion() != mappings.dataVersion())
            throw new IllegalArgumentException("registry and replay schema DataVersion disagree");
        var format = AnvilVersion.chunk(schema.dataVersion());
        if (!format.release.equals(schema.minecraftVersion())
                || format.dataVersion > AnvilVersion.MC_26_3.dataVersion)
            throw new IllegalArgumentException(
                    "unsupported replay section format for " + schema.minecraftVersion());
        this.schema = schema;
        this.mappings = mappings;
    }

    public Optional<NbtValue.CompoundValue> build(DecodedChunkPacket packet, int packetCountForChunk,
            Map<Integer, String> biomes, int minSectionY, long captureTimeMillis, String replayFile) {
        ChunkSectionDecoder.DecodeResult sectionResult =
                sectionDecoder.decode(packet.rawChunkData(), mappings, minSectionY, biomes);
        // A full replay packet has no clear instruction. Even a valid biome grid can occur in
        // a server placeholder. Keep its samples available to recovery via ChunkSectionDecoder.
        if (!sectionResult.hasBlocks() && packet.blockEntities().isEmpty())
            return Optional.empty();
        LightDataDecoder.DecodeResult lightResult =
                lightDecoder.decode(packet.rawLightData(), minSectionY - 1, sectionResult.sections().size());
        List<NbtValue.CompoundValue> sections = new ArrayList<>();
        addBoundaryLight(sections, minSectionY - 1, lightResult);
        for (NbtValue.CompoundValue section : sectionResult.sections()) {
            Map<String, NbtValue> values = new LinkedHashMap<>(section.values());
            addLight(values, ((NbtValue.ByteValue) values.get("Y")).value(), lightResult);
            sections.add(NbtValue.compound(values));
        }
        addBoundaryLight(sections, minSectionY + sectionResult.sections().size(), lightResult);
        List<NbtValue> blockEntities = buildBlockEntities(packet);

        Map<String, NbtValue> replay = new LinkedHashMap<>();
        replay.put("Format", NbtValue.stringValue(REPLAY_FORMAT));
        replay.put("Parser", NbtValue.stringValue(packet.parser()));
        replay.put("MinecraftVersion", NbtValue.stringValue(schema.minecraftVersion()));
        replay.put("ProtocolVersion", NbtValue.stringValue(schema.protocolVersion()));
        replay.put("Dimension", NbtValue.stringValue(packet.dimension().value()));
        replay.put("LatestReplayEvent", NbtValue.longValue(packet.eventIndex()));
        replay.put("LatestTimestampMillis", NbtValue.longValue(packet.timestampMillis()));
        replay.put("CaptureTimestampMillis", NbtValue.longValue(captureTimeMillis));
        replay.put("SourceReplay", NbtValue.stringValue(replayFile));
        replay.put("ChunkPacketCount", NbtValue.intValue(packetCountForChunk));
        replay.put("BlockEntityCountInPacket", NbtValue.intValue(packet.blockEntities().size()));
        replay.put("RawLevelChunkData", NbtValue.byteArray(packet.rawChunkData()));
        replay.put("RawLightData", NbtValue.byteArray(packet.rawLightData()));
        Map<String, NbtValue> root = new LinkedHashMap<>();
        root.put("DataVersion", NbtValue.intValue(mappings.dataVersion()));
        root.put("xPos", NbtValue.intValue(packet.chunkPos().x()));
        root.put("yPos", NbtValue.intValue(minSectionY));
        root.put("zPos", NbtValue.intValue(packet.chunkPos().z()));
        root.put("Status", NbtValue.stringValue("minecraft:full"));
        root.put("LastUpdate", NbtValue.longValue(0));
        root.put("InhabitedTime", NbtValue.longValue(0));
        root.put("isLightOn",
                NbtValue.byteValue(sections.stream().anyMatch(section
                        -> section.values().containsKey("BlockLight")
                                || section.values().containsKey("SkyLight"))));
        root.put("sections", NbtValue.list(NbtTagId.COMPOUND, new ArrayList<>(sections)));
        root.put("block_entities", NbtValue.list(NbtTagId.COMPOUND, blockEntities));
        root.put("entities", NbtValue.list(NbtTagId.COMPOUND, List.of()));
        root.put("block_ticks", NbtValue.list(NbtTagId.COMPOUND, List.of()));
        root.put("fluid_ticks", NbtValue.list(NbtTagId.COMPOUND, List.of()));
        root.put("PostProcessing", NbtValue.list(NbtTagId.LIST, List.of()));
        root.put("Heightmaps", NbtValue.compound(new LinkedHashMap<>()));
        root.put("structures", emptyStructures());
        root.put("ReplayRecovered", NbtValue.compound(replay));
        return Optional.of(NbtValue.compound(root));
    }

    private static void addBoundaryLight(
            List<NbtValue.CompoundValue> sections, int y, LightDataDecoder.DecodeResult light) {
        if (y < Byte.MIN_VALUE || y > Byte.MAX_VALUE
                || (!light.sky().containsKey(y) && !light.block().containsKey(y)))
            return;
        var fields = new LinkedHashMap<String, NbtValue>();
        fields.put("Y", NbtValue.byteValue(y));
        addLight(fields, y, light);
        sections.add(NbtValue.compound(fields));
    }

    private static void addLight(Map<String, NbtValue> fields, int y, LightDataDecoder.DecodeResult light) {
        byte[] block = light.block().get(y);
        byte[] sky = light.sky().get(y);
        if (block != null)
            fields.put("BlockLight", NbtValue.byteArray(block));
        if (sky != null)
            fields.put("SkyLight", NbtValue.byteArray(sky));
    }

    private List<NbtValue> buildBlockEntities(DecodedChunkPacket packet) {
        List<NbtValue> out = new ArrayList<>();
        for (DecodedChunkPacket.BlockEntity blockEntity : packet.blockEntities()) {
            Map<String, NbtValue> values = new LinkedHashMap<>();
            NbtValue parsed = nbtParser.parseUnnamedRoot(blockEntity.rawNbt());
            if (!(parsed instanceof NbtValue.CompoundValue compound))
                throw new ParseException("block entity requires compound NBT");
            values.putAll(compound.values());
            values.put("x", NbtValue.intValue(blockEntity.blockX(packet.chunkPos())));
            values.put("y", NbtValue.intValue(blockEntity.y()));
            values.put("z", NbtValue.intValue(blockEntity.blockZ(packet.chunkPos())));
            var type = NbtValue.stringValue(mappings.blockEntityType(blockEntity.typeId()));
            if (!type.equals(values.getOrDefault("id", type)))
                throw new ParseException("block entity type differs from packet registry");
            values.put("id", type);
            out.add(NbtValue.compound(values));
        }
        return out;
    }

    private NbtValue.CompoundValue emptyStructures() {
        Map<String, NbtValue> structures = new LinkedHashMap<>();
        structures.put("starts", NbtValue.compound(new LinkedHashMap<>()));
        structures.put("References", NbtValue.compound(new LinkedHashMap<>()));
        return NbtValue.compound(structures);
    }
}
