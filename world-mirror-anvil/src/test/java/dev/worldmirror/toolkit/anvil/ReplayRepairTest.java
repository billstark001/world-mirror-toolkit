package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.anvil.NbtValue.CompoundValue;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Options;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Source;
import dev.worldmirror.toolkit.core.ChunkPos;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.worldmirror.toolkit.anvil.ReplaySections.*;
import static io.github.billstark001.worldmirror.format.ChunkIndexStore.REPLAY_IMPORT;
import static org.junit.jupiter.api.Assertions.*;

class ReplayRepairTest extends ReplayRepairFixture {
    @Test
    void embeddedBytesRecoverMixedAirLightAndHeightWithoutChangingSource() throws Exception {
        var db = save.resolve("data/world_mirror.sqlite");
        byte[] beforeDb = Files.readAllBytes(db);
        byte[] beforeRegion = Files.readAllBytes(region(save));
        var plan = service.plan(options);
        assertEquals(1, plan.changedChunks());
        assertEquals(14, plan.changedSections());
        assertEquals(Source.EMBEDDED, plan.chunks().getFirst().source());
        assertArrayEquals(beforeDb, Files.readAllBytes(db));
        assertFalse(Files.exists(Path.of(db + "-wal")));
        assertEquals(output, service.execute(plan, output));
        assertArrayEquals(beforeDb, Files.readAllBytes(db));
        assertArrayEquals(beforeRegion, Files.readAllBytes(region(save)));
        try (var backups = Files.list(output.resolve("backups"))) {
            Path snapshot = backups.findFirst().orElseThrow();
            assertArrayEquals(beforeDb, Files.readAllBytes(snapshot.resolve("data/world_mirror.sqlite")));
            assertArrayEquals(beforeRegion, Files.readAllBytes(region(snapshot)));
        }
        var chunk = files.chunk(files.read(region(output)).get(0));
        var restored = new ReplaySections(chunk);
        var expected = new ReplaySections(original);
        for (int y = 0; y < 16; y++) assertTrue(expected.palette(y).sameSamples(restored.palette(y)));
        assertEquals(43, ((NbtValue.ByteArrayValue) restored.get(1).values().get("BlockLight")).value()[0]);
        var receipt = CaptureReceipt.read(
                chunk.portableFields(), new CaptureReceipt.Scope("mirror:test", SOURCE, DIM, 0, 0));
        assertNull(receipt.input());
        try (var conn = openIndex(output)) {
            var stored = new ChunkIndexStore(conn, SOURCE).queryChunk(DIM, 0, 0);
            assertEquals(CAPTURE, stored.updateTime());
            assertEquals(receipt.indexRecord(ChunkCaptureEvidence.payloadDigest(chunk), stored.completedAt()),
                    stored);
        }
        assertEquals(0, service.plan(new Options(output, null, null, null, true)).changedChunks());
    }

    @Test
    void preferNewExportAndRequireTimestampOwnerAndConsistentEvidence() throws Exception {
        var withExport = new Options(save, fresh, null, null, true);
        assertEquals(Source.EXPORT, service.plan(withExport).chunks().getFirst().source());
        claim(save, 0, CAPTURE + 1, REPLAY_IMPORT);
        assertEquals(0, service.plan(withExport).changedChunks());
        claim(save, 0, CAPTURE, "world_mirror");
        assertEquals(0, service.plan(withExport).changedChunks());
    }

    @Test
    void conflictingOrUnknownIdsCannotBeInferredFromNeighbors() throws Exception {
        var data = trim(original);
        var meta = new LinkedHashMap<>(ReplayPacketEvidence.replay(data).values());
        var bytes = ReplayPacketEvidence.raw(data, "RawLevelChunkData").clone();
        bytes[18 + 8] = 24;
        meta.put("RawLevelChunkData", NbtValue.byteArray(bytes));
        var fields = new LinkedHashMap<>(data.values());
        fields.put("ReplayRecovered", NbtValue.compound(meta));
        write(save, NbtValue.compound(fields));
        var infer = new Options(save, null, null, null, true);
        assertEquals(0, service.plan(infer).changedChunks());
        assertTrue(service.plan(infer).chunks().getFirst().reason().contains("unknown biome registry"));
    }

    @Test
    void explicitHeuristicPreservesTheLowerHorizontalFaceAndIsIdempotent() throws Exception {
        var old = plains(original);
        write(save, old);
        assertEquals(0, service.plan(options).changedChunks());
        var plan = service.plan(new Options(save, null, null, null, true));
        assertEquals(14, plan.inferredSections());
        assertEquals(Source.INFERRED, plan.chunks().getFirst().source());
        service.execute(plan, output);
        var restored = new ReplaySections(files.chunk(files.read(region(output)).get(0)));
        for (int i = 0; i < 64; i++) {
            assertEquals(restored.palette(0).nameAt(48 + (i & 15)), restored.palette(1).nameAt(i));
            assertEquals(restored.palette(2).nameAt(48 + (i & 15)), restored.palette(15).nameAt(i));
        }
        assertEquals(2, restored.palette(1).names().size());
        assertEquals(0, service.plan(new Options(output, null, null, null, true)).changedSections());
    }

    @Test
    void olderIndexedBackupCanRestoreMissingSourceWithoutGuessing() throws Exception {
        var old = temporary.resolve("archive");
        Files.createDirectories(old);
        Files.copy(save.resolve("level.dat"), old.resolve("level.dat"));
        writeGraphMetadata(old, "mirror:test", SOURCE);
        write(old, original);
        claim(old, 0, CAPTURE, REPLAY_IMPORT);
        write(save, plains(original));
        var backup = new Options(save, null, old, null, true);
        assertEquals(Source.BACKUP, service.plan(backup).chunks().getFirst().source());
        claim(old, 0, CAPTURE - 1, REPLAY_IMPORT);
        assertEquals(0, service.plan(backup).changedChunks());
    }

    @Test
    void busyStaleConflictedAndPendingMirrorsCannotPublish() throws Exception {
        var plan = service.plan(options);
        try (var channel = FileChannel.open(save.resolve("session.lock"), StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> service.execute(plan, output));
        }
        assertThrows(IOException.class, () -> service.execute(plan, save.resolve("nested")));
        assertThrows(IOException.class, () -> service.execute(plan, temporary));
        var pending = save.resolve("conflict_chunks/DIM-1/region/r.0.0.mca");
        Files.createDirectories(pending.getParent());
        Files.copy(region(save), pending);
        assertEquals(0, service.plan(options).changedChunks());
        assertThrows(IOException.class, () -> service.execute(plan, output));
        assertFalse(Files.exists(output));
        Files.createDirectory(save.resolve(".worldmirror-transaction-pending"));
        assertThrows(IOException.class, () -> service.plan(options));
    }

    @Test
    void rangeOnlyChangesApprovedSlotsAndPreservesUnrelatedPayloads() throws Exception {
        writeRegion(save, Map.of(new ChunkPos(0, 0), trim(original), new ChunkPos(1, 0), trim(packet(1))));
        claim(save, 1, CAPTURE, REPLAY_IMPORT);
        var plan = service.plan(new Options(save, null, null, new ReplayRepair.Bounds(0, 0, 0, 0), false));
        assertEquals(1, plan.chunks().size());
        service.execute(plan, output);
        assertTrue(ImportRegion.matches(files.read(region(save)).get(1), files.read(region(output)).get(1)));
        claim(save, 0, CAPTURE + 1, REPLAY_IMPORT);
        var next = temporary.resolve("stale");
        assertThrows(IOException.class, () -> service.execute(plan, next));
        assertFalse(Files.exists(next));
    }

    @Test
    void failureAfterTheFirstRegionCommitPublishesNothing() throws Exception {
        var second = region(save).resolveSibling("r.1.0.mca");
        new RegionFileWriter().write(second, Map.of(new ChunkPos(32, 0), trim(packet(32))));
        claim(save, 32, CAPTURE, REPLAY_IMPORT);
        try (var db = openIndex(save); var statement = db.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER fail_second_region BEFORE UPDATE ON chunks WHEN NEW.x = 32
                    BEGIN SELECT RAISE(ABORT, 'simulated second region failure'); END
                    """);
        }
        var db = save.resolve("data/world_mirror.sqlite");
        var beforeDb = Files.readAllBytes(db);
        var firstBytes = Files.readAllBytes(region(save));
        var secondBytes = Files.readAllBytes(second);
        var plan = service.plan(options);
        assertEquals(2, plan.changedChunks());
        var failed = assertThrows(IOException.class, () -> service.execute(plan, output));
        assertTrue(failed.getMessage().contains("Cannot publish verified replay rows"));
        assertArrayEquals(beforeDb, Files.readAllBytes(db));
        assertArrayEquals(firstBytes, Files.readAllBytes(region(save)));
        assertArrayEquals(secondBytes, Files.readAllBytes(second));
        assertFalse(Files.exists(output));
        try (var children = Files.list(temporary)) {
            assertTrue(
                    children.noneMatch(file -> file.getFileName().toString().startsWith(".replay-repair-")));
        }
    }

    @Test
    void validReceiptsAreResealedButBaselineIsNeverSynthesizedOrAdvanced() throws Exception {
        var legacy = trim(original);
        var baseline = new CaptureReceipt.Input(
                ORIGIN, REPLAY_IMPORT, CAPTURE, ChunkCaptureEvidence.inputDigest(legacy));
        var scope = new CaptureReceipt.Scope("mirror:test", SOURCE, DIM, 0, 0);
        var receipt = new CaptureReceipt(scope, REPLAY_IMPORT, CAPTURE, null, baseline, null);
        var sealed = CaptureReceipt.write(legacy.portableFields(), receipt);
        var fields = new LinkedHashMap<>(legacy.values());
        fields.put(MirrorFormat.ATTACHMENTS, NbtValue.fromPortable(sealed.get(MirrorFormat.ATTACHMENTS)));
        var installed = NbtValue.compound(fields);
        write(save, installed);
        try (var db = openIndex(save)) {
            var index = new ChunkIndexStore(db, SOURCE);
            var row = receipt.indexRecord(ChunkCaptureEvidence.payloadDigest(installed), CAPTURE + 5);
            assertTrue(index.publishVerified(DIM, Map.of(POS, index.queryChunk(DIM, 0, 0)), Map.of(POS, row))
                            .isEmpty());
        }
        var approved = service.plan(options);
        service.execute(approved, output);
        var modified = files.chunk(files.read(region(output)).get(0));
        assertEquals(receipt, CaptureReceipt.read(modified.portableFields(), scope));
        assertNotEquals(
                ChunkCaptureEvidence.payloadDigest(installed), ChunkCaptureEvidence.payloadDigest(modified));
        fields.put("InhabitedTime", NbtValue.longValue(2345));
        write(save, NbtValue.compound(fields));
        assertEquals(0, service.plan(options).changedChunks());
    }

    @Test
    void editsOutsideRepairScopeAreRejectedAndLowerEstimatesDoNotCrossGaps() throws Exception {
        var old = trim(original);
        var fields = new LinkedHashMap<>(old.values());
        var sections = new ArrayList<>(list(old, "sections"));
        var first = new LinkedHashMap<>(compound(sections.getFirst()).values());
        first.put("block_states",
                compound(list(chunk(0, "minecraft:dirt", CAPTURE), "sections").getFirst())
                        .values()
                        .get("block_states"));
        sections.set(0, NbtValue.compound(first));
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, sections));
        write(save, NbtValue.compound(fields));
        assertEquals(0, service.plan(new Options(save, fresh, null, null, true)).changedChunks());

        fields = new LinkedHashMap<>(plains(original).values());
        sections = new ArrayList<>(((NbtValue.ListValue) fields.get("sections")).values());
        sections.remove(2);
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, sections));
        write(save, NbtValue.compound(fields));
        var proposal = service.plan(new Options(save, null, null, null, true));
        assertEquals(List.of(1), proposal.chunks().getFirst().sections());
        fields.put("Status", NbtValue.stringValue("minecraft:structure_starts"));
        write(save, NbtValue.compound(fields));
        assertEquals(0, service.plan(new Options(save, null, null, null, true)).changedChunks());
    }

    private CompoundValue blockBiomes(int version) {
        var fields = new LinkedHashMap<>(plains(original).values());
        fields.put("DataVersion", NbtValue.intValue(version));
        fields.put("status", fields.remove("Status"));
        List<NbtValue> sections = new ArrayList<>();
        for (var item : ((NbtValue.ListValue) fields.get("sections")).values()) {
            var section = compound(item);
            var sc = new LinkedHashMap<>(section.values());
            String block = pureAir(section) ? "minecraft:air" : "minecraft:stone";
            sc.put("block_states",
                    NbtValue.compound(Map.of("palette",
                            NbtValue.list(NbtTagId.STRING, List.of(NbtValue.stringValue(block))))));
            if (!pureAir(section)) {
                long[] words = new long[64];
                words[60] = 0x4321L;
                words[63] = 0xabcdefL;
                sc.put("noise_biomes", section.values().get("biomes"));
                sc.put("biomes",
                        NbtValue.compound(Map.of("palette",
                                NbtValue.list(NbtTagId.STRING,
                                        List.of(NbtValue.stringValue(BASALT), NbtValue.stringValue(WARPED))),
                                "data", NbtValue.longArray(words))));
            }
            sections.add(NbtValue.compound(sc));
        }
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, sections));
        return NbtValue.compound(fields);
    }

    @Test
    void nativeBlockBiomeEstimateUses16By16TopFaceAndKeepsLights() throws Exception {
        var infer = new Options(save, null, null, null, true);
        for (int version : List.of(5136, 5141)) {
            var input = blockBiomes(version);
            write(save, input);
            assertEquals(0, service.plan(infer).changedChunks(), "column is newer than level.dat");
            AnalysisExportMetadata
                    .create(AnvilVersion.chunk(version).release, version,
                            dev.worldmirror.toolkit.core.WorldLayout.NAMESPACED, SOURCE, "world-test", "1",
                            CAPTURE, CAPTURE, 1000, List.of("test.mcpr"), Map.of(DIM, 1))
                    .write(save);
            var plan = service.plan(infer);
            assertEquals(14, plan.inferredSections());
            assertEquals(0, service.plan(new Options(save, fresh, null, null, true)).changedChunks());
            var destination = service.execute(plan, temporary.resolve("repaired-" + version));
            var restored = new ReplaySections(files.chunk(files.read(region(destination)).get(0)));
            assertEquals(
                    43, ((NbtValue.ByteArrayValue) restored.get(1).values().get("BlockLight")).value()[0]);
            assertEquals(2, restored.palette(1).names().size());
            assertTrue(restored.get(0).values().containsKey("noise_biomes"));
            for (int cell = 0; cell < 4096; cell++)
                assertEquals(restored.palette(0).nameAt(3840 + cell % 256), restored.palette(1).nameAt(cell));
        }
        for (int version : List.of(5150, 5137, 4111)) {
            write(save, blockBiomes(version));
            assertEquals(0, service.plan(infer).changedChunks());
        }
        var incomplete = blockBiomes(5141);
        var fields = new LinkedHashMap<>(incomplete.values());
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, list(incomplete, "sections").subList(0, 15)));
        write(save, NbtValue.compound(fields));
        assertEquals(0, service.plan(infer).changedChunks());
    }
}
