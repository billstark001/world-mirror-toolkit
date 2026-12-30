package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.core.ChunkPos;
import dev.worldmirror.toolkit.core.WorldLayout;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.io.TempDir;

abstract class ChunkImportFixture {
    @TempDir Path temporary;
    static final String SOURCE = "server:example.test";
    static final String ORIGIN = "remote:logical-source";
    static final long CAPTURE = 2_000_000L;
    static final String EPOCH = "16ce57f5-32df-4590-8d9b-1f05e079f044";

    static ChunkImporter.Options mirrorOptions(Path source, Path destination) {
        return new ChunkImporter.Options(
                source, destination, ChunkImporter.Mode.MIRROR, ChunkImporter.Policy.TIMESTAMP, "auto", true);
    }

    static void writeMirrorMetadata(Path destination) throws IOException {
        writeGraphMetadata(destination, "mirror:test", SOURCE);
        Path graph = destination.getParent().getParent().resolve("config/worldmirror/world-graph.json");
        Files.createDirectories(graph.getParent());
        Files.writeString(graph, """
                {"schema":2,"nodes":{
                  "mirror:test":{"id":"mirror:test","kind":"MIRROR","parentId":"remote:logical-source",
                    "location":{"root":"SAVES","folder":"destination"}},
                  "remote:logical-source":{"id":"remote:logical-source","kind":"REMOTE"}},
                 "endpointRules":{"example.test:25565":{"addressGroupId":"endpoint:test",
                   "idPolicy":"PREFER_BOUND_ID","sourceIds":["remote:logical-source"],
                   "defaultSourceId":"remote:logical-source"}},"stableBindings":[]}
                """);
    }

    static void writeGraphMetadata(Path destination, String nodeId, String indexSource) throws IOException {
        writeGraphMetadata(destination, nodeId, "remote:logical-source", indexSource);
    }

    static void writeGraphMetadata(Path destination, String nodeId, String parentId, String indexSource)
            throws IOException {
        Files.writeString(
                destination.resolve("worldmirror_meta.json"), """
                {"format":"worldmirror","metadataSchema":3,"nodeId":"%s","parentNodeId":"%s",
                 "kind":"MIRROR","role":"SYNC","sourceId":"%s","lastSyncTime":0,
                 "generation":{"mode":"VOID","revision":1,"assetRevision":3,"dataVersion":4903,"cleanupRevision":1}}
                """.formatted(nodeId, parentId, indexSource));
    }

    static void setSeededGeneration(Path metadata, String epoch, boolean blend) throws IOException {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var document = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(metadata.toFile());
        document.putObject("generation")
                .put("mode", "SEEDED")
                .put("revision", 1)
                .put("assetRevision", 0)
                .put("dataVersion", 4903)
                .put("cleanupRevision", 3)
                .put("preset", "minecraft:normal")
                .put("settingsDigest", "0".repeat(64))
                .put("seedEpoch", epoch)
                .put("blendTerrain", blend);
        json.writeValue(metadata.toFile(), document);
    }

    static Connection openIndex(Path destination) throws IOException, SQLException {
        Path database = destination.resolve("data/world_mirror.sqlite");
        Files.createDirectories(database.getParent());
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
        ChunkIndexStore.initialize(connection);
        return connection;
    }

    Path source() throws IOException {
        return source(Map.of("minecraft:overworld", 3));
    }

    Path source(Map<String, Integer> countByDimension) throws IOException {
        Path source = temporary.resolve("source");
        AnalysisExportMetadata
                .create("26.2", 4903, WorldLayout.NAMESPACED, SOURCE, "world-test", "1", CAPTURE, CAPTURE,
                        1000, List.of("test.mcpr"), countByDimension)
                .write(source);
        return source;
    }

    Path destination() throws IOException {
        Path destination = temporary.resolve("game/saves/destination");
        Files.createDirectories(destination);
        Files.copy(temporary.resolve("source/level.dat"), destination.resolve("level.dat"));
        return destination;
    }

    void recordClaims(ChunkIndexStore index, String dimension,
            Map<ChunkIndexStore.ChunkCoordinate, Long> timestamps, String source) throws SQLException {
        Map<ChunkIndexStore.ChunkCoordinate, ChunkIndexStore.ChunkRecord> before = new HashMap<>();
        Map<ChunkIndexStore.ChunkCoordinate, ChunkIndexStore.ChunkRecord> after = new HashMap<>();
        for (var entry : timestamps.entrySet()) {
            var coordinate = entry.getKey();
            var previous = index.queryChunk(dimension, coordinate.x(), coordinate.z());
            if (previous != null)
                before.put(coordinate, previous);
            String baseline = ChunkCaptureEvidence.inputDigest(
                    chunk(coordinate.x(), "minecraft:dirt", entry.getValue()));
            after.put(coordinate,
                    new ChunkIndexStore.ChunkRecord(coordinate.x(), coordinate.z(), entry.getValue(), source,
                            null, null, null, ORIGIN, source, entry.getValue(), baseline));
        }
        org.junit.jupiter.api.Assertions.assertTrue(
                index.publishVerified(dimension, before, after).isEmpty());
    }

    void recordPlayerClaim(ChunkIndexStore index, String dimension,
            ChunkIndexStore.ChunkCoordinate coordinate, long time, Path destination)
            throws IOException, SQLException {
        var regions = new RegionFileStore();
        int slot = (coordinate.x() & 31) + (coordinate.z() & 31) * 32;
        var terrain = regions.chunk(regions.read(region(destination)).get(slot));
        var previous = index.queryChunk(dimension, coordinate.x(), coordinate.z());
        Map<ChunkIndexStore.ChunkCoordinate, ChunkIndexStore.ChunkRecord> expected =
                previous == null ? Map.of() : Map.of(coordinate, previous);
        var player = new ChunkIndexStore.ChunkRecord(coordinate.x(), coordinate.z(), time, "player",
                UUID.randomUUID().toString(), ChunkCaptureEvidence.payloadDigest(terrain), null, null, null,
                null, null);
        org.junit.jupiter.api.Assertions.assertTrue(
                index.publishVerified(dimension, expected, Map.of(coordinate, player)).isEmpty());
    }

    Path region(Path world) {
        return world.resolve("dimensions/minecraft/overworld/region/r.0.0.mca");
    }

    void writeRegion(Path world, Map<ChunkPos, NbtValue.CompoundValue> chunks) throws IOException {
        new RegionFileWriter().write(region(world), chunks);
    }

    NbtValue.CompoundValue chunk(int x, String block, long capture) {
        NbtValue.CompoundValue palette = NbtValue.compound(Map.of("Name", NbtValue.stringValue(block)));
        NbtValue.CompoundValue states =
                NbtValue.compound(Map.of("palette", NbtValue.list(NbtTagId.COMPOUND, List.of(palette))));
        NbtValue.CompoundValue biomes = NbtValue.compound(Map.of("palette",
                NbtValue.list(NbtTagId.STRING, List.of(NbtValue.stringValue("minecraft:plains")))));
        NbtValue.CompoundValue section = NbtValue.compound(
                Map.of("Y", NbtValue.byteValue(0), "block_states", states, "biomes", biomes));
        return NbtValue.compound(Map.of("DataVersion", NbtValue.intValue(4903), "xPos", NbtValue.intValue(x),
                "yPos", NbtValue.intValue(0), "zPos", NbtValue.intValue(0), "Status",
                NbtValue.stringValue("minecraft:full"), "sections",
                NbtValue.list(NbtTagId.COMPOUND, List.of(section)), "block_entities",
                NbtValue.list(NbtTagId.COMPOUND, List.of()), "ReplayRecovered",
                NbtValue.compound(Map.of("CaptureTimestampMillis", NbtValue.longValue(capture), "Format",
                        NbtValue.stringValue(AnalysisChunkBuilder.REPLAY_FORMAT), "RawLevelChunkData",
                        NbtValue.byteArray(new byte[] {
                                0, 0, 0, 0, 0, (byte) (block.equals("minecraft:air") ? 0 : 1), 0, 0}),
                        "RawLightData", NbtValue.byteArray(new byte[6])))));
    }

    String blockName(NbtValue.CompoundValue chunk) {
        var section = (NbtValue.CompoundValue) ((NbtValue.ListValue) chunk.values().get("sections"))
                              .values()
                              .getFirst();
        var states = (NbtValue.CompoundValue) section.values().get("block_states");
        var palette = (NbtValue.ListValue) states.values().get("palette");
        return ((NbtValue.StringValue) ((NbtValue.CompoundValue) palette.values().getFirst())
                        .values()
                        .get("Name"))
                .value();
    }
}
