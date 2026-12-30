package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.anvil.NbtValue.CompoundValue;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Options;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Source;
import dev.worldmirror.toolkit.core.ChunkPos;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.CaptureReceipt.Input;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static io.github.billstark001.worldmirror.format.ChunkIndexStore.REPLAY_IMPORT;
import static dev.worldmirror.toolkit.anvil.ReplaySections.compound;
import static dev.worldmirror.toolkit.anvil.ReplaySections.list;
import static org.junit.jupiter.api.Assertions.*;

class ReplayRepairSourceTest extends ReplayRepairFixture {
    private Options withExport() {
        return new Options(save, fresh, null, null, true);
    }

    private void seal(Path world, String namespace, CompoundValue chunk, Input baseline) throws Exception {
        var scope = new CaptureReceipt.Scope("mirror:test", namespace, DIM, 0, 0);
        var receipt = new CaptureReceipt(scope, REPLAY_IMPORT, CAPTURE, null, baseline, null);
        var sealed = ChunkCaptureEvidence.seal(chunk, receipt);
        write(world, sealed);
        try (var db = openIndex(world)) {
            var index = new ChunkIndexStore(db, namespace);
            var prior = index.queryChunk(DIM, 0, 0);
            var row = receipt.indexRecord(ChunkCaptureEvidence.payloadDigest(sealed), CAPTURE + 5);
            assertTrue(index.publishVerified(
                                    DIM, prior == null ? Map.of() : Map.of(POS, prior), Map.of(POS, row))
                            .isEmpty());
        }
    }

    private Path backup() throws Exception {
        Path old = Files.createDirectory(temporary.resolve("backup"));
        Files.copy(save.resolve("level.dat"), old.resolve("level.dat"));
        writeGraphMetadata(old, "mirror:test", SOURCE);
        return old;
    }

    private static CompoundValue change(CompoundValue root, String field, NbtValue value) {
        var proof = new LinkedHashMap<>(ReplayPacketEvidence.replay(root).values());
        proof.put(field, value);
        var fields = new LinkedHashMap<>(root.values());
        fields.put("ReplayRecovered", NbtValue.compound(proof));
        return NbtValue.compound(fields);
    }

    private static CompoundValue withoutPacket(CompoundValue root) {
        var fields = new LinkedHashMap<>(root.values());
        fields.remove("ReplayRecovered");
        return NbtValue.compound(fields);
    }

    private static CompoundValue changeAirBiome(CompoundValue root) {
        var fields = new LinkedHashMap<>(root.values());
        var sections = new java.util.ArrayList<>(list(root, "sections"));
        var air = new LinkedHashMap<>(compound(sections.get(1)).values());
        air.put("biomes", NbtValue.fromPortable(Map.of("palette", List.of("minecraft:crimson_forest"))));
        sections.set(1, NbtValue.compound(air));
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, sections));
        return NbtValue.compound(fields);
    }

    private static CompoundValue replacePacketByte(CompoundValue root, int offset, int value) {
        var bytes = ReplayPacketEvidence.raw(root, "RawLevelChunkData").clone();
        bytes[offset] = (byte) value;
        return change(root, "RawLevelChunkData", NbtValue.byteArray(bytes));
    }

    @Test
    void anEmbeddedRepairAlsoTracesTheNativeGraphThroughIntermediateMirrors() throws Exception {
        var upstream = Files.createDirectory(save.resolveSibling("upstream"));
        writeGraphMetadata(save, "mirror:test", "mirror:upstream", SOURCE);
        writeGraphMetadata(upstream, "mirror:upstream", ORIGIN, SOURCE);
        var graph = temporary.resolve("game/config/worldmirror/world-graph.json");
        Files.writeString(graph, """
                {"schema":2,"nodes":{
                   "mirror:test":{"id":"mirror:test","kind":"MIRROR","parentId":"mirror:upstream",
                     "location":{"root":"SAVES","folder":"destination"}},
                   "mirror:upstream":{"id":"mirror:upstream","kind":"MIRROR","parentId":"remote:logical-source",
                     "location":{"root":"SAVES","folder":"upstream"}},
                   "remote:logical-source":{"id":"remote:logical-source","kind":"REMOTE"}},
                 "endpointRules":{},"stableBindings":[]}
                """);
        var input = ChunkCaptureEvidence.inputDigest(trim(original));
        seal(save, SOURCE, trim(original), new Input(ORIGIN, REPLAY_IMPORT, CAPTURE, input));
        assertEquals(1, service.plan(options).changedChunks());
        seal(save, SOURCE, trim(original), new Input("remote:other", REPLAY_IMPORT, CAPTURE, input));
        assertEquals(0, service.plan(options).changedChunks());
        Files.delete(graph);
        writeGraphMetadata(save, "mirror:test", "local:other", SOURCE);
        assertEquals(0, service.plan(options).changedChunks());
    }

    @Test
    void aMissingSolidSectionCannotContributeRegistryNamesToOtherColumns() throws Exception {
        var area = new Options(save, null, null, new ReplayRepair.Bounds(0, 0, 0, 0), false);
        var target = replacePacketByte(trim(original), 18 + 8, 24);
        var donor = trim(packet(1, 24, "minecraft:crimson_forest"));
        claim(save, 1, CAPTURE, REPLAY_IMPORT);
        writeRegion(save, Map.of(new ChunkPos(0, 0), target, new ChunkPos(1, 0), donor));
        assertEquals(1, service.plan(area).changedChunks());
        // The omitted Y=1 in the second column actually contained stone.
        var contradicted = replacePacketByte(donor, 18 + 5, 1);
        writeRegion(save, Map.of(new ChunkPos(0, 0), target, new ChunkPos(1, 0), contradicted));
        assertEquals(0, service.plan(area).changedChunks());
    }

    @Test
    void graphRootAndClaimOriginAreSeparateFromIndexNamespace() throws Exception {
        String namespace = "index:namespace";
        writeGraphMetadata(save, "mirror:test", namespace);
        var input = ChunkCaptureEvidence.inputDigest(trim(original));
        seal(save, namespace, trim(original), new Input(ORIGIN, REPLAY_IMPORT, CAPTURE, input));
        assertEquals(Source.EXPORT, service.plan(withExport()).chunks().getFirst().source());
        seal(save, namespace, trim(original), new Input("remote:other", REPLAY_IMPORT, CAPTURE, input));
        assertEquals(0, service.plan(withExport()).changedChunks());
        assertEquals(0, service.plan(options).changedChunks());
        manifest("server:unbound.test", 1, "1");
        assertThrows(IOException.class, () -> service.plan(withExport()));
    }

    @Test
    void noEndpointTimeOrSurvivingTerrainCanSubstituteForAWorldBinding() throws Exception {
        write(save, plains(original));
        manifest(SOURCE, 5, "5");
        assertEquals(0, service.plan(withExport()).changedChunks());
        assertEquals(14, service.plan(new Options(save, null, null, null, true)).inferredSections());
        manifest(SOURCE, 5, "6");
        assertThrows(IOException.class, () -> service.plan(withExport()));
        manifest(SOURCE, 1, "1");
        var digest = ChunkCaptureEvidence.inputDigest(original);
        seal(save, SOURCE, plains(original), new Input(ORIGIN, REPLAY_IMPORT, CAPTURE, digest));
        assertEquals(Source.EXPORT, service.plan(withExport()).chunks().getFirst().source());
        Files.delete(temporary.resolve("game/config/worldmirror/world-graph.json"));
        assertEquals(0, service.plan(withExport()).changedChunks());
        seal(save, SOURCE, trim(original), new Input(ORIGIN, REPLAY_IMPORT, CAPTURE, digest));
        assertEquals(Source.EXPORT, service.plan(withExport()).chunks().getFirst().source());
        write(fresh, change(original, "LatestReplayEvent", NbtValue.longValue(20)));
        assertEquals(0, service.plan(withExport()).changedChunks());
        manifest("server:unknown", 1, "1");
        assertThrows(IOException.class, () -> service.plan(withExport()));
        assertEquals(Source.EMBEDDED, service.plan(options).chunks().getFirst().source());
    }

    @Test
    void freshRegistryMustBeBijectiveAcrossAllColumnsEvenOutsideTheRequestedArea() throws Exception {
        var bounded = new Options(save, fresh, null, new ReplayRepair.Bounds(0, 0, 0, 0), false);
        for (var conflict : List.of(packet(1, 24, BASALT), packet(1, 2, "minecraft:soul_sand_valley"))) {
            writeRegion(fresh, Map.of(new ChunkPos(0, 0), original, new ChunkPos(1, 0), conflict));
            var result = service.plan(bounded);
            assertEquals(0, result.changedChunks());
            assertTrue(result.chunks().getFirst().reason().contains("registry"));
            assertEquals(1, service.plan(options).changedChunks());
        }
        writeRegion(fresh, Map.of(new ChunkPos(0, 0), original, new ChunkPos(1, 0), packet(1)));
        assertEquals(1, service.plan(bounded).changedChunks());
    }

    @Test
    void backupMustMatchTheEntireInputBaselineAndRawPacketWhenBothRemain() throws Exception {
        var old = backup();
        var request = new Options(save, null, old, null, true);
        var digest = ChunkCaptureEvidence.inputDigest(original);
        var approved = new Input(ORIGIN, REPLAY_IMPORT, CAPTURE, digest);
        seal(save, SOURCE, plains(original), approved);
        seal(old, SOURCE, original, approved);
        assertEquals(Source.BACKUP, service.plan(request).chunks().getFirst().source());
        for (var conflict : List.of(new Input("remote:other", REPLAY_IMPORT, CAPTURE, digest),
                     new Input(ORIGIN, "world_mirror", CAPTURE, digest),
                     new Input(ORIGIN, REPLAY_IMPORT, CAPTURE + 1, digest),
                     new Input(ORIGIN, REPLAY_IMPORT, CAPTURE,
                             ChunkCaptureEvidence.inputDigest(trim(original))))) {
            seal(old, SOURCE, original, conflict);
            assertEquals(0, service.plan(request).changedChunks());
        }
        seal(old, SOURCE, original, null);
        assertEquals(0, service.plan(request).changedChunks());
        seal(save, SOURCE, trim(original), approved);
        var light = ReplayPacketEvidence.raw(original, "RawLightData").clone();
        light[light.length - 1] ^= 1;
        seal(old, SOURCE, change(original, "RawLightData", NbtValue.byteArray(light)), approved);
        assertEquals(0, service.plan(request).changedChunks());
    }

    @Test
    void indexOrConflictWithoutBackupTerrainCannotFallThroughToEstimation() throws Exception {
        var old = backup();
        write(save, plains(original));
        var request = new Options(save, null, old, null, true);
        claim(old, 1, CAPTURE, REPLAY_IMPORT);
        assertEquals(14, service.plan(request).inferredSections());
        var pending = old.resolve("conflict_chunks/DIM-1/region/r.0.0.mca");
        Files.createDirectories(pending.getParent());
        Files.copy(region(save), pending);
        assertEquals(0, service.plan(request).changedChunks());
        Files.delete(pending);
        for (var owner : List.of(REPLAY_IMPORT, "world_mirror")) {
            claim(old, 0, CAPTURE, owner);
            assertEquals(0, service.plan(request).changedChunks());
        }
    }

    @Test
    void anEstimatedOutputIsNeverAnExactBackup() throws Exception {
        write(save, plains(original));
        var estimate = service.plan(new Options(save, null, null, null, true));
        service.execute(estimate, output);
        var request = new Options(save, null, output, null, true);
        var rejected = assertThrows(IOException.class, () -> service.plan(request));
        assertTrue(rejected.getMessage().contains("inferred"));
        try (var backups = Files.list(output.resolve("backups"))) {
            var report = backups.findFirst().orElseThrow().resolve("repair-report.json");
            Files.writeString(report,
                    Files.readString(report).replace("\"inferredSections\":14", "\"inferredSections\":0"));
            assertThrows(IOException.class, () -> service.plan(request));
        }
        // Users often archive terrain and the database separately from the backups folder.
        Files.move(output.resolve("backups"), temporary.resolve("archived-reports"));
        var stripped = service.plan(request);
        assertEquals(0, stripped.changedChunks());
        assertTrue(stripped.chunks().getFirst().reason().contains("backup lacks"));
    }

    @Test
    void aBackupPacketMustAgreeWithItsRetainedLabelsAndBlocks() throws Exception {
        var old = backup();
        claim(old, 0, CAPTURE, REPLAY_IMPORT);
        write(save, plains(original));
        var request = new Options(save, null, old, null, true);
        write(old, changeAirBiome(original));
        assertEquals(0, service.plan(request).changedChunks());
        write(old, replacePacketByte(original, 18 + 5, 1));
        assertEquals(0, service.plan(request).changedChunks());
        write(old, trim(original));
        var plan = service.plan(request);
        assertEquals(Source.BACKUP, plan.chunks().getFirst().source());
        assertEquals(14, plan.changedSections());
        service.execute(plan, output);
        var restored = new ReplaySections(files.chunk(files.read(region(output)).get(0)));
        var expected = new ReplaySections(original);
        for (int y = 0; y < 16; y++) assertTrue(expected.palette(y).sameSamples(restored.palette(y)));
    }

    @Test
    void contradictoryBackupRegistryOutsideTheRequestedAreaCannotSupplySamples() throws Exception {
        var old = backup();
        var request = new Options(save, null, old, new ReplayRepair.Bounds(0, 0, 0, 0), false);
        var other = packet(1, 24, BASALT);
        writeRegion(save, Map.of(new ChunkPos(0, 0), plains(original), new ChunkPos(1, 0), plains(other)));
        claim(save, 1, CAPTURE, REPLAY_IMPORT);
        writeRegion(old, Map.of(new ChunkPos(0, 0), original, new ChunkPos(1, 0), other));
        claim(old, 0, CAPTURE, REPLAY_IMPORT);
        claim(old, 1, CAPTURE, REPLAY_IMPORT);
        var entries = service.plan(request).chunks();
        assertEquals(1, entries.size());
        assertEquals(Source.SKIPPED, entries.getFirst().source());
        assertTrue(entries.getFirst().reason().contains("backup registry"));
    }

    @Test
    void aPacketlessBackupMustMatchItsOriginalInputDigestToSupplyMissingSamples() throws Exception {
        var old = backup();
        var request = new Options(save, null, old, null, true);
        var digest = ChunkCaptureEvidence.inputDigest(original);
        var input = new Input(ORIGIN, REPLAY_IMPORT, CAPTURE, digest);
        seal(save, SOURCE, plains(original), input);
        seal(old, SOURCE, withoutPacket(original), input);
        assertEquals(Source.BACKUP, service.plan(request).chunks().getFirst().source());
        seal(old, SOURCE, withoutPacket(changeAirBiome(original)), input);
        assertEquals(0, service.plan(request).changedChunks());
    }

    @Test
    void backupWithoutItsOwnProofMayCorroborateButNeverOverrideOtherEvidence() throws Exception {
        var old = backup();
        claim(old, 0, CAPTURE, REPLAY_IMPORT);
        var fromPacket = new Options(save, null, old, null, true);
        var fromExport = new Options(save, fresh, old, null, true);
        write(old, withoutPacket(original));
        assertEquals(Source.EMBEDDED, service.plan(fromPacket).chunks().getFirst().source());
        assertEquals(Source.EXPORT, service.plan(fromExport).chunks().getFirst().source());
        write(old, withoutPacket(changeAirBiome(original)));
        assertEquals(0, service.plan(fromPacket).changedChunks());
        assertEquals(0, service.plan(fromExport).changedChunks());
    }
}
