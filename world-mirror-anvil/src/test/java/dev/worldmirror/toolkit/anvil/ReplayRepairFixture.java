package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.anvil.NbtValue.CompoundValue;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Options;
import dev.worldmirror.toolkit.core.ChunkPos;
import dev.worldmirror.toolkit.core.DimensionKey;
import dev.worldmirror.toolkit.core.WorldLayout;
import dev.worldmirror.toolkit.protocol.DecodedChunkPacket;
import dev.worldmirror.toolkit.schema.SchemaRepository;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import static dev.worldmirror.toolkit.anvil.ReplaySections.*;
import static io.github.billstark001.worldmirror.format.ChunkIndexStore.REPLAY_IMPORT;
import static org.junit.jupiter.api.Assertions.*;

abstract class ReplayRepairFixture extends ChunkImportFixture {
    static final String DIM = "minecraft:the_nether";
    static final String WARPED = "minecraft:warped_forest";
    static final String BASALT = "minecraft:basalt_deltas";
    static final ChunkCoordinate POS = new ChunkCoordinate(0, 0);
    final ReplayRepair service = new ReplayRepair();
    final RegionFileStore files = new RegionFileStore();
    Path fresh;
    Path save;
    Path output;
    CompoundValue original;
    Options options;

    @Override
    Path region(Path world) {
        return world.resolve("dimensions/minecraft/the_nether/region/r.0.0.mca");
    }

    @BeforeEach
    void init() throws Exception {
        fresh = source(Map.of(DIM, 1));
        manifest(SOURCE, 1L, "1");
        save = destination();
        output = temporary.resolve("isolated");
        writeMirrorMetadata(save);
        Files.writeString(save.resolve("session.lock"), "lock");
        options = new Options(save, null, null, null, false);
        original = packet(0);
        writeRegion(fresh, Map.of(new ChunkPos(0, 0), original));
        write(save, trim(original));
        claim(save, 0, CAPTURE, REPLAY_IMPORT);
    }

    void manifest(String source, long seed, String hash) throws IOException {
        AnalysisExportMetadata
                .create("26.2", 4903, WorldLayout.NAMESPACED, source,
                        AnalysisWorldExporter.worldId(source, seed), hash, CAPTURE, CAPTURE, 1000,
                        List.of("test.mcpr"), Map.of(DIM, 1))
                .write(fresh);
    }

    CompoundValue packet(int x) throws IOException {
        return packet(x, 2, BASALT);
    }

    CompoundValue packet(int x, int biomeId, String name) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        for (int y = 0; y < 16; y++) {
            boolean solid = y == 0 || y == 2;
            out.writeShort(solid ? 4096 : 0);
            out.writeShort(0);
            out.writeByte(0);
            out.writeByte(solid ? 1 : 0);
            out.write(new byte[] {1, 2, (byte) biomeId, 7});
            out.writeLong(y == 1 ? 0xaaaaaaaaaaaaaaaaL : 0x55550000cccc3333L);
        }
        var light = new ByteArrayOutputStream();
        var writer = new DataOutputStream(light);
        writer.write(new byte[] {0, 1});
        writer.writeLong(4L);
        writer.write(new byte[] {0, 0, 0, 1, (byte) 128, 16});
        writer.writeByte(43);
        writer.write(new byte[2047]);
        var packet = new DecodedChunkPacket(19, 1234, DimensionKey.NETHER, new ChunkPos(x, 0),
                bytes.toByteArray(), light.toByteArray(), List.of(), "level-chunk-with-light/v1");
        return new AnalysisChunkBuilder(
                SchemaRepository.loadBundled().require("26.2"), RegistryMappings.loadBundled("26.2"))
                .build(packet, 1, Map.of(biomeId, name, 7, WARPED), 0, CAPTURE, "test.mcpr")
                .orElseThrow();
    }

    static CompoundValue trim(CompoundValue root) {
        var fields = new LinkedHashMap<>(root.values());
        fields.put("sections",
                NbtValue.list(NbtTagId.COMPOUND,
                        list(root, "sections").stream().filter(s -> !pureAir(compound(s))).toList()));
        return NbtValue.compound(fields);
    }

    static CompoundValue plains(CompoundValue root) {
        var fields = new LinkedHashMap<>(root.values());
        fields.remove("ReplayRecovered");
        List<NbtValue> sections = new ArrayList<>();
        for (var s : list(root, "sections")) {
            var section = compound(s);
            var sc = new LinkedHashMap<>(section.values());
            if (pureAir(section)) {
                sc.put("biomes",
                        NbtValue.compound(Map.of("palette",
                                NbtValue.list(NbtTagId.STRING,
                                        List.of(NbtValue.stringValue("minecraft:plains"))))));
            }
            sections.add(NbtValue.compound(sc));
        }
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, sections));
        return NbtValue.compound(fields);
    }

    void write(Path world, CompoundValue root) throws IOException {
        writeRegion(world, Map.of(new ChunkPos(0, 0), root));
    }

    void claim(Path world, int x, long time, String source) throws SQLException, IOException {
        try (var db = openIndex(world)) {
            var index = new ChunkIndexStore(db, SOURCE);
            var key = new ChunkCoordinate(x, 0);
            var old = index.queryChunk(DIM, x, 0);
            var row = new ChunkRecord(x, 0, time, source, null, null, null, null, null, null, null);
            assertTrue(index.publishVerified(DIM, old == null ? Map.of() : Map.of(key, old), Map.of(key, row))
                            .isEmpty());
        }
    }
}
