package dev.worldmirror.toolkit.anvil;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import dev.worldmirror.toolkit.core.ChunkPos;
import dev.worldmirror.toolkit.core.DimensionKey;
import dev.worldmirror.toolkit.core.ParseException;
import dev.worldmirror.toolkit.core.WorldLayout;
import dev.worldmirror.toolkit.protocol.DecodedChunkPacket;
import dev.worldmirror.toolkit.schema.PacketKind;
import dev.worldmirror.toolkit.schema.ProtocolSchema;
import dev.worldmirror.toolkit.schema.SchemaRepository;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReplaySectionTest extends ChunkImportFixture {
    private static final String DIMENSION = "minecraft:the_nether";
    private static final Map<Integer, String> BIOMES =
            Map.of(0, "minecraft:nether_wastes", 1, "minecraft:crimson_forest", 2, "minecraft:warped_forest",
                    3, "minecraft:basalt_deltas", 4, "minecraft:soul_sand_valley");
    private static final String REGION = "dimensions/minecraft/the_nether/region/r.0.0.mca";

    @ParameterizedTest
    @ValueSource(strings = {"26.1.2", "26.2", "26.3"})
    void importsAllBiomeSamplesLightAndBlocksInTheirSourceFormat(String version) throws Exception {
        var schema = SchemaRepository.loadBundled().require(version);
        var mappings = RegistryMappings.loadBundled(version);
        boolean modern = version.equals("26.3");
        String id = modern ? "id" : "Name";
        String props = modern ? "properties" : "Properties";
        assertEquals(Map.of(id, "minecraft:oak_log", props, Map.of("axis", "x")),
                mappings.blockStateNbt(modern ? 139 : 136).portableFields());

        var source = temporary.resolve("source");
        var summary = new AnalysisWorldExporter(schema, mappings)
                              .export(List.of(recording(schema)), source,
                                      new DimensionKey("minecraft:overworld"), WorldLayout.NAMESPACED, "all");
        assertEquals(2, summary.chunkPacketsRead());
        assertEquals(1, summary.chunksWritten());
        assertEquals(1, summary.emptyChunksSkipped());
        var destination = destination();
        writeMirrorMetadata(destination);
        var meta = destination.resolve("worldmirror_meta.json");
        Files.writeString(
                meta, Files.readString(meta).replace("4903", Integer.toString(schema.dataVersion())));
        openIndex(destination).close();
        var importer = new ChunkImporter();
        var plan = importer.plan(mirrorOptions(source, destination));
        assertEquals(1, plan.chunksToWrite());
        importer.execute(plan);
        var store = new RegionFileStore();
        var imported = store.chunk(store.read(destination.resolve(REGION)).get(0));
        var fields = imported.portableFields();
        assertEquals(schema.dataVersion(), fields.get("DataVersion"));
        assertFalse(ChunkFacts.from(imported, 0).noBlocks());
        var replay = (Map<?, ?>) fields.get("ReplayRecovered");
        assertArrayEquals(nether(false), (byte[]) replay.get("RawLevelChunkData"));
        assertArrayEquals(light(), (byte[]) replay.get("RawLightData"));
        assertEquals(CAPTURE + 3, replay.get("CaptureTimestampMillis"));
        assertFalse(replay.containsKey("Warnings"));
        verifyColumn((List<?>) fields.get("sections"), id);
    }

    /** An unpacked ReplayMod recording with a Nether respawn and two neighboring full packets. */
    private Path recording(ProtocolSchema schema) throws IOException {
        var path = Files.createDirectory(temporary.resolve("test.mcpr"));
        Files.writeString(path.resolve("metaData.json"),
                """
                {"mcversion":"%s","protocol":%d,"fileFormatVersion":14,
                 "date":%d,"duration":1000,"serverName":"example.test"}
                """.formatted(schema.minecraftVersion(), schema.networkProtocol(), CAPTURE));
        var bytes = new ByteArrayOutputStream();
        var body = new DataOutputStream(bytes);
        try (var out = new DataOutputStream(Files.newOutputStream(path.resolve("recording.tmcpr")))) {
            text(body, "minecraft:worldgen/biome");
            body.writeByte(BIOMES.size());
            for (int i = 0; i < BIOMES.size(); i++) {
                text(body, BIOMES.get(i));
                body.writeBoolean(false);
            }
            event(out, 0, schema, PacketKind.REGISTRY_DATA, bytes);
            event(out, 1, schema, PacketKind.FINISH_CONFIGURATION, bytes);
            body.writeByte(0);
            text(body, DIMENSION);
            body.writeLong(12345);
            body.write(new byte[] {0, -1, 0, 0, 0, 0, 32, 0});
            event(out, 2, schema, PacketKind.RESPAWN, bytes);
            for (int x = 0; x < 2; x++) {
                body.writeInt(x);
                body.writeInt(0);
                body.writeByte(0);
                byte[] raw = nether(x == 1);
                varInt(body, raw.length);
                body.write(raw);
                body.writeByte(0);
                body.write(light());
                event(out, 3 + x, schema, PacketKind.LEVEL_CHUNK_WITH_LIGHT, bytes);
            }
        }
        return path;
    }

    private static void text(DataOutputStream out, String value) throws IOException {
        varInt(out, value.length());
        out.writeBytes(value);
    }

    private static void varInt(DataOutputStream out, int value) throws IOException {
        while (value >= 128) {
            out.writeByte(value | 128);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static void event(DataOutputStream out, int time, ProtocolSchema schema, PacketKind kind,
            ByteArrayOutputStream bytes) throws IOException {
        int id = schema.findByKind(kind).getFirst().id();
        assertTrue(id < 128);
        out.writeInt(time);
        out.writeInt(bytes.size() + 1);
        out.writeByte(id);
        bytes.writeTo(out);
        bytes.reset();
    }

    private static void verifyColumn(List<?> sections, String id) {
        assertEquals(18, sections.size());
        var below = (Map<?, ?>) sections.getFirst();
        var above = (Map<?, ?>) sections.getLast();
        assertEquals(Set.of("Y", "SkyLight"), below.keySet());
        assertEquals(Set.of("Y", "BlockLight"), above.keySet());
        assertEquals((byte) -1, below.get("Y"));
        assertEquals((byte) 16, above.get("Y"));
        assertEquals(11, ((byte[]) below.get("SkyLight"))[0]);
        assertEquals(14, ((byte[]) above.get("BlockLight"))[0]);
        for (int y = 0; y < 16; y++) {
            var section = (Map<?, ?>) sections.get(y+1);
            assertEquals((byte) y, section.get("Y"));
            var states = (Map<?, ?>)section.get("block_states");
            assertEquals(List.of(Map.of(id, y == 1 || y >= 8 ? "minecraft:air" : "minecraft:stone")),
                    states.get("palette"));
            var biomes = (Map<?, ?>)section.get("biomes");
            var names = (List<?>) biomes.get("palette");
            int width = bits(y);
            if (width == 0)
                assertFalse(biomes.containsKey("data"));
            for (int i = 0; i < 64; i++) {
                int index = width == 0 ? 0 : unpack((long[]) biomes.get("data"), width, i);
                assertEquals(BIOMES.get(sample(y, i)), names.get(index));
            }
        }
        var air = (Map<?, ?>)sections.get(2);
        assertEquals(12, ((byte[]) air.get("SkyLight"))[0]);
        assertEquals(13, ((byte[]) air.get("BlockLight"))[0]);
    }

    private static int unpack(long[] data, int width, int cell) {
        int per = 64 / width;
        return (int) (data[cell / per] >>> ((cell % per) * width)) & ((1 << width) - 1);
    }

    @Test
    void validMixedBiomesAndLightAloneDoNotAuthorizeClearingAColumn() throws Exception {
        var schema = SchemaRepository.loadBundled().require("26.3");
        var mappings = RegistryMappings.loadBundled("26.3");
        var builder = new AnalysisChunkBuilder(schema, mappings);
        var allAir = nether(true);
        assertTrue(builder.build(packet(allAir, List.of()), 1, BIOMES, 0, CAPTURE, "test.mcpr").isEmpty());
        var decoded = new ChunkSectionDecoder().decode(allAir, mappings, 0, BIOMES);
        assertFalse(decoded.hasBlocks());
        assertEquals(16, decoded.sections().size());
        var entity = new DecodedChunkPacket.BlockEntity(0, 0, 0, new byte[] {10, 0});
        var withEntity = builder.build(packet(allAir, List.of(entity)), 1, BIOMES, 0, CAPTURE, "test.mcpr")
                                 .orElseThrow();
        assertFalse(ChunkFacts.from(withEntity, 0).noBlocks());
        var fields = withEntity.portableFields();
        assertEquals(18, ((List<?>) fields.get("sections")).size());
        assertEquals(1, ((List<?>) fields.get("block_entities")).size());
    }

    @Test
    void malformedLightMasksAndArraysCannotBecomeTrustedLighting() throws IOException {
        var decoder = new LightDataDecoder();
        byte[] wrongCount = light();
        wrongCount[20] = 1;
        byte[] wrongLength = light();
        wrongLength[22] = 15;
        byte[] huge = {(byte) 255, (byte) 255, (byte) 255, (byte) 255, 7};
        for (var invalid : List.of(wrongCount, wrongLength, huge))
            assertThrows(ParseException.class, () -> decoder.decode(invalid, -1, 16));
        assertThrows(ParseException.class, () -> decoder.decode(light(), -1, 15));
    }

    @Test
    void invalidBlockEntitiesNeverBecomeEmptyShellsInAnalysisTerrain() throws IOException {
        var builder = new AnalysisChunkBuilder(
                SchemaRepository.loadBundled().require("26.2"), RegistryMappings.loadBundled("26.2"));
        var raw = nether(false);
        for (byte[] invalid : List.of(new byte[] {10}, new byte[] {1, 7}, new byte[] {10, 0, 1})) {
            var entity = new DecodedChunkPacket.BlockEntity(0, 0, 0, invalid);
            assertThrows(ParseException.class,
                    () -> builder.build(packet(raw, List.of(entity)), 1, BIOMES, 0, CAPTURE, "test.mcpr"));
        }
    }

    @Test
    void validatesSampleIndicesAndIgnoresUnusedBlocksAndStalePopulationCounts() throws Exception {
        var mappings = RegistryMappings.loadBundled("26.2");
        var decoder = new ChunkSectionDecoder();
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeShort(4096);
        out.writeShort(0);
        out.write(new byte[] {4, 2, 0, 1});
        out.write(new byte[2048]);
        out.write(new byte[] {0, 0});
        var raw = bytes.toByteArray();
        var air = decoder.decode(raw, mappings, -4, BIOMES);
        assertFalse(air.hasBlocks());
        assertEquals(NbtValue.byteValue(-4), air.sections().getFirst().values().get("Y"));
        raw[0] = 0;
        raw[8] = 1;
        assertTrue(decoder.decode(raw, mappings, -4, BIOMES).hasBlocks());
        raw[8] = 2;
        assertThrows(ParseException.class, () -> decoder.decode(raw, mappings, -4, BIOMES));
        raw[8] = 0;
        raw[raw.length - 1] = 42;
        assertThrows(ParseException.class, () -> decoder.decode(raw, mappings, -4, BIOMES));
    }

    @Test
    void supportsDirectGlobalPalettesAndPropertyBearingBlocks() throws Exception {
        var mappings = RegistryMappings.loadBundled("26.3");
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeShort(1);
        out.writeShort(0);
        out.writeByte(16);
        out.writeLong(139L << 16);
        out.write(new byte[8192 - 8]);
        out.writeByte(7);
        out.writeLong(3L << 7);
        out.write(new byte[7 * 8]);
        var result = new ChunkSectionDecoder().decode(bytes.toByteArray(), mappings, 0, BIOMES);
        assertTrue(result.hasBlocks());
        var section = result.sections().getFirst().portableFields();
        var states = (Map<?, ?>)section.get("block_states");
        assertEquals(List.of(Map.of("id", "minecraft:air"),
                             Map.of("id", "minecraft:oak_log", "properties", Map.of("axis", "x"))),
                states.get("palette"));
        assertEquals(16L, ((long[]) states.get("data"))[0]);
        var biomes = (Map<?, ?>)section.get("biomes");
        assertEquals(List.of(BIOMES.get(0), BIOMES.get(3)), biomes.get("palette"));
        assertArrayEquals(new long[] {2L}, (long[]) biomes.get("data"));
    }

    private static DecodedChunkPacket packet(byte[] raw, List<DecodedChunkPacket.BlockEntity> entities)
            throws IOException {
        return new DecodedChunkPacket(
                1, CAPTURE, new DimensionKey(DIMENSION), new ChunkPos(0, 0), raw, light(), entities, "test");
    }

    private static int bits(int y) {
        return y == 1 ? 2 : y == 8 ? 3 : 0;
    }

    private static int sample(int y, int cell) {
        int x = cell % 4;
        int z = (cell / 4) % 4;
        int h = cell / 16;
        return switch (y) {
            case 1 -> (x + 2 * z + 3 * h) % 4;
            case 8 -> (2 * x + z + 4 * h) % 5;
            default -> y % 5;
        };
    }

    private static byte[] nether(boolean allAir) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        for (int y = 0; y < 16; y++) {
            boolean air = allAir || y == 1 || y >= 8;
            out.writeShort(air ? 0 : 4096);
            out.writeShort(0);
            out.writeByte(0);
            out.writeByte(air ? 0 : 1);
            int width = bits(y);
            out.writeByte(width);
            if (width == 0) {
                out.writeByte(sample(y, 0));
                continue;
            }
            int size = y == 1 ? 4 : 5;
            out.writeByte(size);
            for (int i = 0; i < size; i++) out.writeByte(i);
            int per = 64 / width;
            for (int start = 0; start < 64; start += per) {
                long word = 0;
                for (int i = 0; i < per && start + i < 64; i++)
                    word |= (long) sample(y, start + i) << (i * width);
                out.writeLong(word);
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] light() throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeByte(1);
        out.writeLong(1L | (1L << 2));
        out.writeByte(1);
        out.writeLong((1L << 2) | (1L << 17));
        out.writeShort(0);
        for (int start : List.of(11, 13)) {
            out.writeByte(2);
            for (int i = start; i < start + 2; i++) {
                varInt(out, 2048);
                out.writeByte(i);
                out.write(new byte[2047]);
            }
        }
        return bytes.toByteArray();
    }
}
