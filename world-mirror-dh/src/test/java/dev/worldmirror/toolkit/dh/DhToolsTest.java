package dev.worldmirror.toolkit.dh;

import static dev.worldmirror.toolkit.dh.DhFixture.*;
import static dev.worldmirror.toolkit.dh.DhReport.Assessment.*;
import static dev.worldmirror.toolkit.dh.DhReport.Difference.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.worldmirror.toolkit.dh.DhReport.Assessment;
import dev.worldmirror.toolkit.dh.DhReport.Difference;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

final class DhToolsTest {
    @TempDir Path temp;

    private static DhReport.Row inspect(Path world, String coords) throws IOException {
        var report = DhTools.inspect(world, OVERWORLD, DhPosition.parse(coords));
        return report.dimensions.getFirst().samples.getFirst();
    }

    @Test
    void countsReferencesAndAppliesOldStageDowngrade() throws Exception {
        Path root = world(temp.resolve("world"));
        try (var db = create(root)) {
            row(db, "0,0,0", 2, 4, 1, STONE, VOID);
            row(db, "1,0,0", 2, 4, 0, STONE, VOID);
            row(db, "0,1,0", 3, 4, 0, AIR, STONE);
        }
        var old = inspect(root, "0,0,0");
        assertEquals(List.of("AIR"), old.usedBlocks());
        assertEquals(4096, old.airColumns());
        assertEquals(Map.of(9, 4096L), old.rawSteps());
        assertEquals(Map.of(5, 4096L), old.effectiveSteps());
        assertFalse(old.meetsRequiredStage());
        assertTrue(old.regenerate());
        assertEquals(SUSPECT_STALE, old.assessment());
        var coarse = inspect(root, "1,0,0");
        assertEquals(List.of("minecraft:stone"), coarse.usedBlocks());
        assertTrue(coarse.meetsRequiredStage());
        assertFalse(coarse.mirrorBiomeUsed());
        assertEquals(VALID_TERRAIN, coarse.assessment());
        assertEquals(INSUFFICIENT_EVIDENCE, inspect(root, "0,1,0").assessment());
        Files.delete(root.resolve(MirrorFormat.METADATA_FILE));
        assertEquals(INSUFFICIENT_EVIDENCE, inspect(root, "0,0,0").assessment());
        assertFalse(Files.exists(root.resolve("session.lock")));
    }

    @Test
    void readsAllCodecsAndHandlesBadRecordsSeparately() throws Exception {
        Path root = world(temp.resolve("world"));
        try (var db = create(root)) {
            for (int i = 0; i < 5; i++) row(db, "0," + i + ",0", 3, i, 0, STONE);
            row(db, "0,5,0", 4, 4, 0, STONE);
            row(db, "0,6,0", 3, 0, 1, STONE);
            row(db, "0,7,0", 3, 7, 0, STONE);
            row(db, "0,8,0", 3, 4, 0, STONE);
            try (var stmt = db.createStatement()) {
                stmt.execute("UPDATE FullData SET Data=x'01' WHERE PosX=8");
            }
        }
        var report = DhTools.inspect(root, null, null);
        assertEquals(3, report.dimensions.size());
        var over = report.dimensions.getFirst();
        assertEquals(9, over.rows);
        assertTrue(over.schema.startsWith("14 "));
        assertEquals(5L, over.referencedBlockRows.get("minecraft:stone"));
        assertEquals("MISSING", report.dimensions.getLast().database);
        assertTrue(report.json().contains("UNPARSEABLE"));
        for (int i = 5; i <= 8; i++)
            assertEquals(Assessment.UNPARSEABLE, inspect(root, "0," + i + ",0").assessment());
    }

    @Test
    void negativeCoordinatesRespectActualRegionSlotsAndErrors() throws Exception {
        Path root = world(temp.resolve("world"));
        try (var db = create(root)) {
            row(db, "0,-1,-1", 2, 0, 0, VOID);
            row(db, "1,-1,-1", 3, 0, 0, STONE);
            row(db, "0,-2,-1", 2, 0, 0, VOID);
        }
        Path region = mca(root);
        var near = inspect(root, "0,-1,-1");
        assertEquals(1, near.savedChunks());
        assertEquals(16, near.totalChunks());
        assertEquals(INSUFFICIENT_EVIDENCE, near.assessment());
        assertEquals(SUSPECT_STALE, inspect(root, "0,-2,-1").assessment());
        var coarse = inspect(root, "1,-1,-1");
        assertEquals(1, coarse.savedChunks());
        assertEquals(64, coarse.totalChunks());
        Files.write(region, new byte[17]);
        var bad = inspect(root, "0,-1,-1");
        assertEquals(-1, bad.savedChunks());
        assertEquals(INSUFFICIENT_EVIDENCE, bad.assessment());
    }

    @Test
    void comparesMatchingPositionsByContentIgnoringPaletteOrderAndCompression() throws Exception {
        var source = world(temp.resolve("before"));
        var copy = world(temp.resolve("after"));
        try (var old = create(source); var fresh = create(copy)) {
            row(old, "0,0,0", 3, 4, 0, STONE, AIR);
            row(fresh, "0,0,0", 3, 0, 1, AIR, STONE);
            row(old, "0,1,0", 2, 4, 0, VOID);
            row(fresh, "0,1,0", 3, 4, 0, GRASS);
            row(old, "0,2,0", 3, 4, 0, STONE);
            row(fresh, "0,2,0", 3, 4, 0, AIR);
            row(old, "0,3,0", 3, 4, 0, STONE);
            row(fresh, "0,3,0", 3, 4, 0, GRASS);
            row(old, "0,4,0", 2, 4, 0, STONE);
            row(fresh, "0,4,0", 3, 4, 0, STONE);
            row(old, "0,5,0", 3, 4, 0, STONE);
            row(fresh, "1,5,0", 3, 4, 0, STONE);
            row(old, "0,6,0", 3, 4, 0, STONE);
            row(fresh, "0,6,0", 9, 4, 0, STONE);
        }
        var all = DhTools.compare(source, copy, OVERWORLD, null);
        for (var difference : Difference.values())
            assertEquals(1L, all.differences.get(difference), difference.name());
        var pos = DhPosition.parse("0,1,0");
        var spot = DhTools.compare(source, copy, OVERWORLD, pos);
        assertEquals(Map.of(AIR_TO_TERRAIN, 1L), spot.differences);
        assertEquals(pos, spot.examples.get(AIR_TO_TERRAIN).before().position());
    }

    @Test
    void preservesCommittedWalAndSelectedCacheOutsideTheTestWorld() throws Exception {
        Path root = world(temp.resolve("world"));
        Files.writeString(root.resolve("session.lock"), "lock");
        Path other = Path.of("dimensions/minecraft/the_nether/data", ClosedSave.DB);
        Files.createDirectories(root.resolve(other).getParent());
        Files.writeString(root.resolve(other), "unrelated");
        Path instance = temp.resolve("game");
        try (var db = create(root); var stmt = db.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
            stmt.execute("PRAGMA wal_autocheckpoint=0");
            row(db, "0,0,0", 3, 4, 0, STONE);
            var contents = new HashMap<Path, byte[]>();
            for (String suffix : List.of("", "-wal", "-shm")) {
                Path relative = Path.of(DATABASE + suffix);
                contents.put(relative, Files.readAllBytes(root.resolve(relative)));
                assertTrue(contents.get(relative).length > 0);
            }
            assertEquals(VALID_TERRAIN, inspect(root, "0,0,0").assessment());
            var test = DhTools.prepare(root, instance, OVERWORLD);
            assertEquals(instance.resolve("saves/dh-test"), test);
            assertFalse(Files.exists(test.resolve("session.lock")));
            assertEquals(-1, Files.mismatch(root.resolve(other), test.resolve(other)));
            for (var file : contents.entrySet()) {
                assertFalse(Files.exists(test.resolve(file.getKey())));
                assertArrayEquals(file.getValue(), Files.readAllBytes(root.resolve(file.getKey())));
                assertArrayEquals(file.getValue(),
                        Files.readAllBytes(instance.resolve("dh-baseline").resolve(file.getKey())));
            }
            assertNotNull(DhTools.compare(root, test, OVERWORLD, null).comparisonProblem);
        }
    }

    @Test
    void refusesAnOpenWorldAndUnsafeDestinations() throws Exception {
        Path root = world(temp.resolve("saves/source"));
        try (var db = create(root)) {
            row(db, "0,0,0", 3, 0, 0, STONE);
        }
        try (var channel = FileChannel.open(
                     root.resolve("session.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> DhTools.inspect(root, null, null));
            assertThrows(IOException.class, () -> DhTools.prepare(root, temp.resolve("game"), OVERWORLD));
        }
        for (var path : List.of(root, root.resolve("test"), root.resolveSibling("game"), temp)) {
            assertThrows(IOException.class, () -> DhTools.prepare(root, path, OVERWORLD));
        }
        assertThrows(IOException.class, () -> DhTools.inspect(root, "minecraft:../../other", null));
        assertThrows(
                IOException.class, () -> DhTools.prepare(root, temp.resolve("game"), "minecraft:the_end"));
        assertFalse(Files.exists(temp.resolve("game")));
    }

    @Test
    void resolvesConflictingCornerPointsInDhReadOrder() throws Exception {
        var before = world(temp.resolve("before"));
        var after = world(temp.resolve("after"));
        byte[] edge = segment(64, 0);
        edge[64] = 5; // First column uses stone (id 1) instead of air.
        try (var source = create(before); var test = create(after);
                var north = source.prepareStatement("UPDATE FullData SET NorthAdjData=?");
                var east = test.prepareStatement("UPDATE FullData SET EastAdjData=?")) {
            row(source, "0,0,0", 3, 0, 0, AIR, STONE);
            row(test, "0,0,0", 3, 0, 0, AIR, STONE);
            north.setBytes(1, edge);
            north.executeUpdate();
            east.setBytes(1, edge);
            east.executeUpdate();
        }
        var visible = inspect(after, "0,0,0");
        assertEquals(1, visible.terrainColumns());
        assertEquals(4095, visible.airColumns());
        assertEquals(List.of("AIR"), inspect(before, "0,0,0").usedBlocks());
        assertEquals(Map.of(AIR_TO_TERRAIN, 1L), DhTools.compare(before, after, OVERWORLD, null).differences);
    }

    @Test
    void countsOnlyNativeMcaNames() throws Exception {
        var root = world(temp.resolve("world"));
        try (var db = create(root)) {
            row(db, "0,-1,-1", 3, 4, 0, STONE);
        }
        Path nativeRegion = mca(root);
        Files.copy(nativeRegion, nativeRegion.resolveSibling("r.-01.-1.mca"));
        assertEquals(1, inspect(root, "0,-1,-1").savedChunks());
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void checksBothWorldsBeforeTheFirstTemporarySnapshot() throws Exception {
        var source = world(temp.resolve("source"));
        var copy = world(temp.resolve("copy"));
        String previous = System.setProperty("java.io.tmpdir", copy.toString());
        try {
            var error = assertThrows(IOException.class, () -> DhTools.compare(source, copy, OVERWORLD, null));
            assertTrue(error.getMessage().contains("temporary directory"));
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }

    @Test
    void invalidFileTypesAndColumnStorageClassesAreNotRecognizedAsTerrain() throws Exception {
        var root = world(temp.resolve("world"));
        try (var db = create(root); var stmt = db.createStatement()) {
            row(db, "0,0,0", 3, 0, 0, STONE);
            stmt.execute("UPDATE FullData SET ColumnGenerationStep=CAST(ColumnGenerationStep AS TEXT)");
        }
        assertEquals(Assessment.UNPARSEABLE, inspect(root, "0,0,0").assessment());
        Files.createDirectory(root.resolve(DATABASE + "-wal"));
        assertEquals("UNPARSEABLE", DhTools.inspect(root, OVERWORLD, null).dimensions.getFirst().database);
        Files.createDirectory(root.resolve("session.lock"));
        assertThrows(IOException.class, () -> DhTools.inspect(root, OVERWORLD, null));
    }

    @Test
    void corruptGeneratorNbtLeavesAirEvidenceInconclusive() throws Exception {
        var root = world(temp.resolve("world"));
        try (var db = create(root)) {
            row(db, "0,0,0", 2, 4, 0, VOID);
        }
        Path generator = root.resolve("data/minecraft/world_gen_settings.dat");
        Files.writeString(generator, "broken gzip");
        assertEquals(INSUFFICIENT_EVIDENCE, inspect(root, "0,0,0").assessment());
        Files.delete(generator);
    }

    @Test
    void inspectsButDoesNotPublishWorldsWithPendingMirrorRecovery() throws Exception {
        Path root = world(temp.resolve("world"));
        try (var db = create(root)) {
            row(db, "0,0,0", 3, 4, 0, STONE);
        }
        Path output = temp.resolve("game");
        for (String name : List.of(".worldmirror-relocation.json", ".worldmirror-recovery-required",
                     ".worldmirror-transaction-pending")) {
            var marker = Files.writeString(root.resolve(name), "pending");
            assertEquals(VALID_TERRAIN, inspect(root, "0,0,0").assessment());
            assertThrows(IOException.class, () -> DhTools.prepare(root, output, OVERWORLD));
            assertFalse(Files.exists(output));
            assertEquals("pending", Files.readString(marker));
            Files.delete(marker);
        }
    }

    @Test
    void preservesUnresolvedRollbackJournalWithoutApplyingIt() throws Exception {
        var root = world(temp.resolve("source"));
        try (var db = create(root)) {
            row(db, "0,0,0", 3, 0, 0, STONE);
        }
        Path journal = Path.of(DATABASE + "-journal");
        Files.writeString(root.resolve(journal), "pending");
        var report = DhTools.inspect(root, OVERWORLD, null);
        assertTrue(report.hasErrors());
        assertEquals("UNPARSEABLE", report.dimensions.getFirst().database);
        Path instance = temp.resolve("game");
        Path test = DhTools.prepare(root, instance, OVERWORLD);
        assertFalse(Files.exists(test.resolve(journal)));
        assertEquals("pending", Files.readString(instance.resolve("dh-baseline").resolve(journal)));
        assertEquals("pending", Files.readString(root.resolve(journal)));
    }

    @Test
    void refusesChangesToTheInputWhileReading() throws Exception {
        Path root = world(temp.resolve("world"));
        try (var snapshot = new ClosedSave(root)) {
            Files.writeString(root.resolve("session.lock"), "opened");
            assertThrows(IOException.class, snapshot::verify);
        }
        try (var snapshot = new ClosedSave(root)) {
            Files.writeString(root.resolve(MirrorFormat.METADATA_FILE), "changed");
            assertThrows(IOException.class, snapshot::verify);
        }
    }

    @Test
    void invalidConversionMetadataCannotTurnAirIntoEvidenceOfStaleness() throws Exception {
        var root = world(temp.resolve("world"));
        try (var db = create(root)) {
            row(db, "0,0,0", 2, 4, 0, VOID);
        }
        Path metadata = root.resolve(MirrorFormat.METADATA_FILE);
        Files.writeString(metadata, Files.readString(metadata).replace("238e3bd6", "invalid"));
        var dimension = DhTools.inspect(root, OVERWORLD, null).dimensions.getFirst();
        assertNotNull(dimension.generation.problem());
        assertEquals("minecraft:noise", dimension.generation.nativeGenerator());
        assertEquals(INSUFFICIENT_EVIDENCE, dimension.samples.getFirst().assessment());
    }

    @Test
    void malformedKeysStopComparisonWithoutInventingMissingRows() throws Exception {
        var root = world(temp.resolve("source"));
        var fresh = world(temp.resolve("test"));
        try (var db = create(root); var newer = create(fresh); var statement = db.createStatement()) {
            row(db, "0,0,0", 3, 0, 0, STONE);
            row(db, "0,1,0", 3, 0, 0, STONE);
            row(newer, "0,0,0", 3, 4, 0, STONE);
            statement.execute("UPDATE FullData SET DetailLevel=100 WHERE PosX=1");
        }
        var report = DhTools.compare(root, fresh, OVERWORLD, null);
        assertEquals("UNPARSEABLE", report.dimensions.getFirst().database);
        assertNotNull(report.comparisonProblem);
        assertTrue(report.differences.isEmpty());
        assertTrue(report.examples.isEmpty());
    }

    @Test
    void reportsUnsupportedDatabaseWithoutOpeningItInPlace() throws Exception {
        Path root = world(temp.resolve("world"));
        Files.writeString(root.resolve(DATABASE), "bad header");
        var bad = DhTools.inspect(root, OVERWORLD, null);
        assertEquals("UNPARSEABLE", bad.dimensions.getFirst().database);
        assertEquals("bad header", Files.readString(root.resolve(DATABASE)));
    }
}
