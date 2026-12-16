package dev.worldmirror.toolkit.anvil;

import io.github.billstark001.worldmirror.format.MirrorFormat;

import static org.junit.jupiter.api.Assertions.*;
import dev.worldmirror.toolkit.core.ChunkPos;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.legacy.LegacyCaptureReceipt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ChunkImportFormatTest extends ChunkImportFixture {
    @Test
    void legacyWalIndexRequiresModMigrationWithoutChangingItsCommittedData() throws Exception {
        Path source = source();
        Path destination = destination();
        writeMirrorMetadata(destination);
        writeRegion(source, Map.of(new ChunkPos(0, 0), chunk(0, "minecraft:stone", CAPTURE)));
        Path database = destination.resolve("data/world_mirror.sqlite");
        Files.createDirectories(database.getParent());
        Path wal = database.resolveSibling(database.getFileName() + "-wal");
        Path shm = database.resolveSibling(database.getFileName() + "-shm");
        byte[] metadata = Files.readAllBytes(destination.resolve("worldmirror_meta.json"));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE chunks(source TEXT, dimension TEXT, x INTEGER, y INTEGER, "
                    + "update_time INTEGER, update_source TEXT, PRIMARY KEY(source,dimension,x,y))");
            sql.execute("CREATE TABLE update_sources(update_source TEXT PRIMARY KEY, priority INTEGER, "
                    + "apply_to_source TEXT, apply_to_dimension TEXT)");
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("PRAGMA wal_autocheckpoint=0");
            sql.execute(
                    "INSERT INTO chunks VALUES ('server:example.test','minecraft:overworld',0,0,123,'player')");
            byte[] original = Files.readAllBytes(database);
            byte[] committed = Files.readAllBytes(wal);
            byte[] shared = Files.readAllBytes(shm);
            assertTrue(committed.length > 0);

            var failure = assertThrows(
                    IOException.class, () -> new ChunkImporter().plan(mirrorOptions(source, destination)));

            assertTrue(failure.getMessage().contains("upgrade the chunk index in World Mirror"));
            assertArrayEquals(original, Files.readAllBytes(database));
            assertArrayEquals(committed, Files.readAllBytes(wal));
            assertArrayEquals(shared, Files.readAllBytes(shm));
            assertArrayEquals(metadata, Files.readAllBytes(destination.resolve("worldmirror_meta.json")));
            assertFalse(Files.exists(destination.resolve("session.lock")));
            assertFalse(Files.exists(region(destination)));
        }
    }

    @Test
    void completedImportCanBeReadFromTheMainDatabaseWithoutJournalSidecars() throws Exception {
        Path source = source();
        Path destination = destination();
        writeMirrorMetadata(destination);
        writeRegion(source, Map.of(new ChunkPos(0, 0), chunk(0, "minecraft:stone", CAPTURE)));
        var importer = new ChunkImporter();
        importer.execute(importer.plan(mirrorOptions(source, destination)), false);
        Path database = destination.resolve("data/world_mirror.sqlite");
        assertFalse(Files.exists(database.resolveSibling(database.getFileName() + "-wal")));
        assertFalse(Files.exists(database.resolveSibling(database.getFileName() + "-journal")));
        Path copy = temporary.resolve("main-file-only.sqlite");
        Files.copy(database, copy);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + copy);
                var sql = connection.createStatement()) {
            try (var mode = sql.executeQuery("PRAGMA journal_mode")) {
                assertTrue(mode.next());
                assertEquals("delete", mode.getString(1));
            }
            var saved = new ChunkIndexStore(connection, SOURCE).queryChunk("minecraft:overworld", 0, 0);
            assertEquals(CAPTURE, saved.updateTime());
            assertEquals(ORIGIN, saved.baseOrigin());
            assertEquals("replay_import", saved.baseSource());
            assertNotNull(saved.payloadDigest());
            assertNotNull(saved.completedAt());
        }
    }

    @Test
    void receiptKeepsTheRawInputDigestBeforeBiomeMaterialization() throws Exception {
        Path source = source();
        Path destination = destination();
        writeMirrorMetadata(destination);
        Path metadata = destination.resolve("worldmirror_meta.json");
        Files.writeString(metadata, Files.readString(metadata).replace("\"VOID\"", "\"SEEDED\""));
        var raw = mirrorBiome(chunk(0, "minecraft:stone", CAPTURE));
        String input = ChunkCaptureEvidence.inputDigest(raw);
        writeRegion(source, Map.of(new ChunkPos(0, 0), raw));
        var importer = new ChunkImporter();
        importer.execute(importer.plan(mirrorOptions(source, destination)), false);
        var regions = new RegionFileStore();
        var saved = regions.chunk(regions.read(region(destination)).get(0));
        var receipt = CaptureReceipt.read(saved.portableFields(),
                new CaptureReceipt.Scope("mirror:test", SOURCE, "minecraft:overworld", 0, 0));
        assertEquals(input, receipt.input().digest());
        assertNotEquals(input, ChunkCaptureEvidence.inputDigest(saved));
        try (var connection = openIndex(destination)) {
            var row = new ChunkIndexStore(connection, SOURCE).queryChunk("minecraft:overworld", 0, 0);
            assertEquals(input, row.baseDigest());
            assertEquals(ChunkCaptureEvidence.payloadDigest(saved), row.payloadDigest());
        }
    }

    @Test
    void unknownReceiptSchemaCannotFallBackToLegacyDecoding() throws Exception {
        Path source = source();
        Path destination = destination();
        writeMirrorMetadata(destination);
        writeRegion(source, Map.of(new ChunkPos(0, 0), chunk(0, "minecraft:stone", CAPTURE)));
        var fields = new LinkedHashMap<>(chunk(0, "minecraft:dirt", 0).values());
        fields.put(MirrorFormat.ATTACHMENTS,
                NbtValue.compound(Map.of(CaptureReceipt.ATTACHMENT,
                        NbtValue.compound(Map.of("schema", NbtValue.intValue(99))))));
        writeRegion(destination, Map.of(new ChunkPos(0, 0), NbtValue.compound(fields)));
        byte[] before = Files.readAllBytes(region(destination));

        var failure = assertThrows(
                IOException.class, () -> new ChunkImporter().plan(mirrorOptions(source, destination), true));

        assertTrue(failure.getMessage().contains("invalid destination capture receipt"));
        assertArrayEquals(before, Files.readAllBytes(region(destination)));
        assertFalse(Files.exists(destination.resolve("data/world_mirror.sqlite")));
    }

    @Test
    void legacyReceiptRecoveryDoesNotInventScopeOrBaselineEvidence() throws Exception {
        Path source = source();
        Path destination = destination();
        writeMirrorMetadata(destination);
        var raw = chunk(0, "minecraft:stone", CAPTURE);
        writeRegion(source, Map.of(new ChunkPos(0, 0), raw));
        var fields = new LinkedHashMap<>(raw.values());
        fields.put(MirrorFormat.ATTACHMENTS,
                NbtValue.compound(Map.of(CaptureReceipt.ATTACHMENT,
                        NbtValue.compound(Map.of("node", NbtValue.stringValue("mirror:test"), "source",
                                NbtValue.stringValue("replay_import"), "time", NbtValue.longValue(CAPTURE),
                                "digest",
                                NbtValue.stringValue(
                                        LegacyCaptureReceipt.payloadDigest(raw.portableFields())))))));
        writeRegion(destination, Map.of(new ChunkPos(0, 0), NbtValue.compound(fields)));
        byte[] before = Files.readAllBytes(region(destination));
        var importer = new ChunkImporter();
        var plan = importer.plan(mirrorOptions(source, destination));
        assertEquals(1, plan.chunksToVerifyOnly());

        importer.execute(plan, false);

        assertArrayEquals(before, Files.readAllBytes(region(destination)));
        try (var connection = openIndex(destination)) {
            var row = new ChunkIndexStore(connection, SOURCE).queryChunk("minecraft:overworld", 0, 0);
            assertEquals("replay_import", row.updateSource());
            assertNull(row.editRevision());
            assertNull(row.completedAt());
            assertNull(row.baseOrigin());
            assertNull(row.baseSource());
            assertNull(row.baseTime());
            assertNull(row.baseDigest());
        }
    }

    @Test
    void changedDestinationInvalidatesTheReviewedPlanBeforeBackupsOrIndexPublication() throws Exception {
        Path source = source();
        Path destination = destination();
        writeMirrorMetadata(destination);
        writeRegion(source, Map.of(new ChunkPos(0, 0), chunk(0, "minecraft:stone", CAPTURE)));
        writeRegion(destination, Map.of(new ChunkPos(0, 0), chunk(0, "minecraft:dirt", 0)));
        var importer = new ChunkImporter();
        var plan = importer.plan(mirrorOptions(source, destination), true);
        writeRegion(destination, Map.of(new ChunkPos(0, 0), chunk(0, "minecraft:gold_block", 0)));
        byte[] changed = Files.readAllBytes(region(destination));

        assertThrows(IOException.class, () -> importer.execute(plan));

        assertArrayEquals(changed, Files.readAllBytes(region(destination)));
        assertFalse(Files.exists(destination.resolve("backups")));
        assertFalse(Files.exists(plan.database()));
    }

    @Test
    void unchangedInputStillUsesChangedDestinationBiomeRules() throws Exception {
        Path source = source();
        Path destination = destination();
        writeMirrorMetadata(destination);
        var first = mirrorBiome(chunk(0, "minecraft:stone", CAPTURE));
        writeRegion(source, Map.of(new ChunkPos(0, 0), first));
        var importer = new ChunkImporter();
        var options = mirrorOptions(source, destination);
        importer.execute(importer.plan(options), false);
        Path metadata = destination.resolve("worldmirror_meta.json");
        Files.writeString(metadata, Files.readString(metadata).replace("\"VOID\"", "\"SEEDED\""));
        var latest = mirrorBiome(chunk(0, "minecraft:stone", CAPTURE + 1));
        assertEquals(ChunkCaptureEvidence.inputDigest(first), ChunkCaptureEvidence.inputDigest(latest));
        writeRegion(source, Map.of(new ChunkPos(0, 0), latest));

        var reviewed = importer.plan(options);
        assertEquals(1, reviewed.chunksToWrite());
        importer.execute(reviewed, false);

        var regions = new RegionFileStore();
        var saved = regions.chunk(regions.read(region(destination)).get(0));
        assertNotEquals(ChunkCaptureEvidence.inputDigest(latest), ChunkCaptureEvidence.inputDigest(saved));
        var receipt = CaptureReceipt.read(saved.portableFields(),
                new CaptureReceipt.Scope("mirror:test", SOURCE, "minecraft:overworld", 0, 0));
        assertEquals(ChunkCaptureEvidence.inputDigest(latest), receipt.input().digest());
        assertEquals(CAPTURE + 1, receipt.time());
    }

    private static NbtValue.CompoundValue mirrorBiome(NbtValue.CompoundValue raw) {
        var section = (NbtValue.CompoundValue) ((NbtValue.ListValue) raw.values().get("sections"))
                              .values()
                              .getFirst();
        var sectionFields = new LinkedHashMap<>(section.values());
        sectionFields.put("biomes",
                NbtValue.compound(Map.of("palette",
                        NbtValue.list(NbtTagId.STRING,
                                List.of(NbtValue.stringValue("worldmirror:mirror_overworld"))))));
        var fields = new LinkedHashMap<>(raw.values());
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, List.of(NbtValue.compound(sectionFields))));
        return NbtValue.compound(fields);
    }
}
