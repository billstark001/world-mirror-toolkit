package dev.worldmirror.toolkit.anvil;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import dev.worldmirror.toolkit.core.ChunkPos;
import dev.worldmirror.toolkit.core.WorldLayout;
import dev.worldmirror.toolkit.schema.SchemaRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReplayImportGuardTest extends ChunkImportFixture {
    private static final ChunkPos POSITION = new ChunkPos(0, 0);
    private static final String AIR = "minecraft:air";

    @Test
    void detectsNativeStringWrappedAndCompoundAirWithLightOnlyBoundaries() throws IOException {
        for (Object state : List.of(AIR, Map.of("id", AIR), Map.of("", "minecraft:cave_air"))) {
            var column = column(5023, state);
            assertTrue(ChunkFacts.from(column, 0).noBlocks());
            ChunkFacts.requireImportable(column);
        }
        var stone = column(5023, Map.of("id", "minecraft:stone"));
        ChunkFacts.requireImportable(stone);
        assertFalse(ChunkFacts.from(stone, 0).noBlocks());
        assertTrue(ChunkFacts.from(column(4903, Map.of("Name", AIR)), 0).noBlocks());
        assertFalse(ChunkFacts.from(column(4903, Map.of("id", AIR)), 0).noBlocks());
        for (Object state : List.of(Map.of("Name", AIR), Map.of("id", AIR, "Properties", Map.of()),
                     Map.of("id", AIR, "properties", 42), Map.of("unknown", AIR))) {
            var malformed = column(5023, state);
            assertFalse(ChunkFacts.from(malformed, 0).noBlocks());
            assertThrows(IOException.class, () -> ChunkFacts.requireImportable(malformed));
        }
    }

    @Test
    void refusesLegacy263StateNamesBeforeModifyingAMirror() throws Exception {
        var source = source263();
        var destination = destination();
        writeMirrorMetadata(destination);
        var metadata = destination.resolve("worldmirror_meta.json");
        Files.writeString(metadata, Files.readString(metadata).replace("4903", "5023"));
        openIndex(destination).close();
        writeRegion(source, Map.of(POSITION, column(5023, Map.of("Name", "minecraft:stone"))));
        writeRegion(destination, Map.of(POSITION, column(5023, AIR)));
        var before = Files.readAllBytes(region(destination));
        var failure = assertThrows(
                IOException.class, () -> new ChunkImporter().plan(mirrorOptions(source, destination)));
        assertTrue(failure.getMessage().contains("invalid block state for DataVersion 5023"));
        assertTrue(failure.getMessage().contains("re-export"));
        assertArrayEquals(before, Files.readAllBytes(region(destination)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void refusesAColumnMissingTerrainEvenWithExtraLightSections(int minY) throws Exception {
        var source = source(Map.of("minecraft:overworld", 1));
        var target = destination();
        var fields = new LinkedHashMap<>(column(4903, Map.of("Name", "minecraft:stone")).values());
        fields.put("yPos", NbtValue.intValue(minY));
        byte[] oneStoneOneAir = {16, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        var replay = new LinkedHashMap<>(((NbtValue.CompoundValue) fields.get("ReplayRecovered")).values());
        replay.put("RawLevelChunkData", NbtValue.byteArray(oneStoneOneAir));
        fields.put("ReplayRecovered", NbtValue.compound(replay));
        writeRegion(source, Map.of(POSITION, NbtValue.compound(fields)));
        var failure =
                assertThrows(IOException.class, () -> new ChunkImporter().plan(options(source, target)));
        assertTrue(failure.getMessage().contains("incomplete replay sections"));
        assertFalse(Files.exists(region(target)));
    }

    @Test
    void olderValidChunksRetainTheirVersionForTheGameToUpgrade() throws Exception {
        var source = source(Map.of("minecraft:overworld", 1));
        writeRegion(source, Map.of(POSITION, chunk(0, "minecraft:stone", CAPTURE)));
        Path target = temporary.resolve("newer");
        metadata263().write(target);
        var importer = new ChunkImporter();
        var plan = importer.plan(options(source, target));
        importer.execute(plan, false);
        var store = new RegionFileStore();
        var written = store.chunk(store.read(region(target)).get(0));
        assertEquals(NbtValue.intValue(4903), written.values().get("DataVersion"));
        assertEquals("minecraft:stone", blockName(written));
    }

    @Test
    void refusesFutureAndMislabeledDestinationsBeforeCreatingARegion() throws Exception {
        var source = source(Map.of("minecraft:overworld", 1));
        writeRegion(source, Map.of(POSITION, chunk(0, "minecraft:stone", CAPTURE)));
        var target = destination();
        for (int version : List.of(9999, 5023)) {
            AnalysisExportMetadata
                    .create("26.2", version, WorldLayout.NAMESPACED, SOURCE, "world-test", "1", CAPTURE,
                            CAPTURE, 1000, List.of("test.mcpr"), Map.of("minecraft:overworld", 1))
                    .write(target);
            var failure =
                    assertThrows(IOException.class, () -> new ChunkImporter().plan(options(source, target)));
            assertTrue(failure.getMessage().contains("Unsupported terrain version"));
            assertFalse(Files.exists(region(target)));
        }
    }

    @Test
    void rejectsDowngradesAndRegistryVersionMismatch() throws Exception {
        var source = source(Map.of("minecraft:overworld", 1));
        var target = destination();
        metadata263().write(source);
        writeRegion(source, Map.of(POSITION, column(5023, Map.of("id", "minecraft:stone"))));
        var failure =
                assertThrows(IOException.class, () -> new ChunkImporter().plan(options(source, target)));
        assertTrue(failure.getMessage().contains("cannot downgrade"));
        assertFalse(Files.exists(region(target)));
        var schema = SchemaRepository.loadBundled().require("26.3");
        var mappings = RegistryMappings.loadBundled("26.2");
        assertThrows(IllegalArgumentException.class, () -> new AnalysisChunkBuilder(schema, mappings));
    }

    @Test
    void malformedFinalBlockIndexCannotPassAnImportOrAuthorizeEmptyReplacement() throws Exception {
        var fields = new LinkedHashMap<>(chunk(0, AIR, CAPTURE).values());
        var words = new long[256];
        words[255] = 2L << 60;
        var section = Map.of("Y", (byte) 0, "block_states",
                Map.of("palette", List.of(Map.of("Name", AIR), Map.of("Name", "minecraft:cave_air")), "data",
                        words),
                "biomes", Map.of("palette", List.of("minecraft:plains")));
        fields.put("sections", NbtValue.fromPortable(List.of(section)));
        var invalid = NbtValue.compound(fields);
        assertFalse(ChunkFacts.from(invalid, 0).noBlocks());
        var source = source(Map.of("minecraft:overworld", 1));
        var target = destination();
        writeRegion(source, Map.of(POSITION, invalid));
        assertThrows(IOException.class, () -> new ChunkImporter().plan(options(source, target)));
        assertFalse(Files.exists(region(target)));
    }

    @Test
    void missingCoordinatesAreNotMinusOneAndDestinationSlotsMustMatch() throws Exception {
        var fields = new LinkedHashMap<>(chunk(-1, AIR, CAPTURE).values());
        fields.remove("xPos");
        assertThrows(IllegalArgumentException.class, () -> ChunkFacts.from(NbtValue.compound(fields), 0));
        var source = source(Map.of("minecraft:overworld", 1));
        var target = destination();
        writeRegion(source, Map.of(POSITION, chunk(0, "minecraft:stone", CAPTURE)));
        for (var copy : List.of(chunk(-1, AIR, CAPTURE), column(5023, AIR))) {
            writeRegion(target, Map.of(POSITION, copy));
            var before = Files.readAllBytes(region(target));
            assertThrows(IOException.class, () -> new ChunkImporter().plan(options(source, target)));
            assertArrayEquals(before, Files.readAllBytes(region(target)));
        }
    }

    @Test
    void aRegionTimestampAndAPartialBlockEntityCannotStandInForRecordedData() throws IOException {
        var raw = new LinkedHashMap<>(chunk(0, "minecraft:chest", CAPTURE).values());
        var chest = Map.of("x", 0, "y", 0, "z", 0, "id", "minecraft:chest");
        raw.put("block_entities", NbtValue.fromPortable(List.of(chest)));
        ChunkFacts.requireImportable(NbtValue.compound(raw));
        for (var field : List.of("ReplayNbtParseError", "ReplayRawViewerNbt", "x", "y")) {
            var damaged = new LinkedHashMap<String, Object>(chest);
            damaged.put(field, 16);
            raw.put("block_entities", NbtValue.fromPortable(List.of(damaged)));
            assertThrows(IOException.class, () -> ChunkFacts.requireImportable(NbtValue.compound(raw)));
        }
        raw.put("block_entities", NbtValue.fromPortable(List.of(chest, chest)));
        assertThrows(IOException.class, () -> ChunkFacts.requireImportable(NbtValue.compound(raw)));
        raw.put("block_entities", NbtValue.fromPortable(List.of(chest)));
        var proof = ((NbtValue.CompoundValue) raw.get("ReplayRecovered")).values();
        for (var key : List.of("RawLevelChunkData", "RawLightData", "Format", "CaptureTimestampMillis")) {
            var incomplete = new LinkedHashMap<>(proof);
            incomplete.remove(key);
            raw.put("ReplayRecovered", NbtValue.compound(incomplete));
            assertThrows(IOException.class, () -> ChunkFacts.requireImportable(NbtValue.compound(raw)));
        }
        raw.remove("ReplayRecovered");
        assertThrows(IOException.class, () -> ChunkFacts.requireImportable(NbtValue.compound(raw)));
    }

    @Test
    void invalidAnalysisRegionCannotTruncateAnExistingFile() throws IOException {
        var file = temporary.resolve("r.0.0.mca");
        var writer = new RegionFileWriter();
        var valid = chunk(0, "minecraft:stone", CAPTURE);
        writer.write(file, Map.of(POSITION, valid));
        var before = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> writer.write(file, Map.of(new ChunkPos(32, 0), valid)));
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    void unsupportedGenerationCannotAuthorizeImportOrHistoricalRepair() throws Exception {
        var source = source(Map.of("minecraft:overworld", 1));
        var target = destination();
        writeMirrorMetadata(target);
        openIndex(target).close();
        var file = target.resolve("worldmirror_meta.json");
        var original = Files.readString(file);
        for (var invalid : List.of(original.replace("\"VOID\"", "\"CUSTOM\""),
                     original.replace("\"revision\":1", "\"revision\":2"),
                     original.replace("\"dataVersion\":4903", "\"dataVersion\":9999"),
                     original.replace("\"VOID\"", "\"SEEDED\""),
                     original.replace("\"VOID\"", "\"VOID\",\"blendTerrain\":true"))) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> new ChunkImporter().plan(mirrorOptions(source, target)));
            assertThrows(IOException.class,
                    () -> new ReplayRepair().plan(new ReplayRepair.Options(target, null, null, null, false)));
            assertEquals(invalid, Files.readString(file));
        }
    }

    @Test
    void indexSnapshotsCannotUseTheEvidenceDirectoryAsTemporarySpace() throws Exception {
        var source = source(Map.of("minecraft:overworld", 1));
        var target = destination();
        writeMirrorMetadata(target);
        openIndex(target).close();
        String previous = System.setProperty("java.io.tmpdir", source.toString());
        try {
            assertTrue(assertThrows(
                    IOException.class, () -> new ChunkImporter().plan(mirrorOptions(source, target)))
                            .getMessage()
                            .contains("temporary directory"));
            assertTrue(assertThrows(IOException.class,
                    ()
                            -> new ReplayRepair().plan(
                                    new ReplayRepair.Options(target, null, source, null, false)))
                            .getMessage()
                            .contains("temporary directory"));
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }

    private NbtValue.CompoundValue column(int version, Object state) {
        var raw = new LinkedHashMap<>(chunk(0, AIR, CAPTURE).values());
        raw.put("DataVersion", NbtValue.intValue(version));
        var section = Map.of("Y", (byte) 0, "block_states", Map.of("palette", List.of(state)), "biomes",
                Map.of("palette", List.of("minecraft:plains")));
        var light = Map.of("Y", (byte) -1, "BlockLight", new byte[2048]);
        raw.put("sections", NbtValue.fromPortable(List.of(light, section)));
        return NbtValue.compound(raw);
    }

    private static ChunkImporter.Options options(Path source, Path target) {
        return new ChunkImporter.Options(
                source, target, ChunkImporter.Mode.DEFAULT, ChunkImporter.Policy.EMPTY_ONLY, "auto", false);
    }

    private static AnalysisExportMetadata metadata263() {
        return AnalysisExportMetadata.create("26.3", 5023, WorldLayout.NAMESPACED, SOURCE, "world-test", "1",
                CAPTURE, CAPTURE, 1000, List.of("test.mcpr"), Map.of("minecraft:overworld", 1));
    }

    private Path source263() throws IOException {
        var source = temporary.resolve("source");
        metadata263().write(source);
        return source;
    }
}
