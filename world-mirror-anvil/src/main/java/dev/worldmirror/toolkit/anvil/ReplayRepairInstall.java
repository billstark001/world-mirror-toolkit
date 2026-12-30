package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.anvil.RegionFileStore.Slot;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Plan;
import dev.worldmirror.toolkit.anvil.ReplayRepairScan.Replacement;
import dev.worldmirror.toolkit.core.MirrorSavePaths;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import java.io.IOException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import dev.worldmirror.toolkit.core.IsolatedOutput;
import static dev.worldmirror.toolkit.anvil.ImportSavePaths.*;
import static dev.worldmirror.toolkit.anvil.ReplayRepairScan.DIMENSION;

/** A failed publication can only affect a private staging directory. The source is never installed over. */
final class ReplayRepairInstall {
    private ReplayRepairInstall() {}

    static Path publish(Plan preview, Path out) throws IOException {
        if (preview.changedChunks() == 0)
            throw new IOException("No recoverable sections in the requested area");
        Path save = preview.options().save();
        Path target =
                IsolatedOutput.requireNew(out, save, preview.options().export(), preview.options().backup());
        Path session = save.resolve("session.lock");
        requirePlainFile(session);
        if (!Files.isRegularFile(session, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("A closed mirror with an existing session.lock is required");
        var lease = ReplaySourceRouting.acquireNativeLease(save);
        try (lease;
                var channel = FileChannel.open(session, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                var lock = channel.tryLock()) {
            if (lock == null)
                throw new IOException("Mirror is in use");
            requireRecoveredSave(save);
            return stage(preview, target);
        } catch (OverlappingFileLockException busy) {
            throw new IOException("Mirror is in use", busy);
        }
    }

    record Stage(Path root, Path backup) {
        static Stage create(Path root) throws IOException {
            var backups = root.resolve("backups");
            requirePlainDirectory(backups);
            Files.createDirectories(backups);
            var stage = new Stage(root, Files.createTempDirectory(backups, "toolkit-replay-"));
            var paths = MirrorSavePaths.at(root);
            stage.keep(paths.metadata());
            stage.keep(root.resolve("level.dat"));
            Path db = paths.chunkIndex();
            for (String suffix : List.of("", "-wal", "-journal")) {
                var path = db.resolveSibling(db.getFileName() + suffix);
                if (Files.exists(path))
                    stage.keep(path);
            }
            return stage;
        }

        void keep(Path file) throws IOException {
            var copy = backup.resolve(root.relativize(file));
            Files.createDirectories(copy.getParent());
            Files.copy(file, copy);
            if (Files.mismatch(file, copy) != -1)
                throw new IOException("Backup verification failed");
        }
    }

    private static Path stage(Plan preview, Path target) throws IOException {
        Path source = preview.options().save();
        Path stage = Files.createTempDirectory(target.getParent(), ".replay-repair-");
        try {
            copy(source, stage);
            Stage staged = Stage.create(stage);
            Plan checked = new ReplayRepairScan(preview.options()).run(staged);
            if (!checked.equals(preview))
                throw new IOException("Replay repair plan changed. Review a fresh preview.");
            new ObjectMapper().writeValue(
                    staged.backup().resolve("repair-report.json").toFile(), checked.summary());
            requireRecoveredSave(source);
            if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Output already exists");
            // Same parent, no REPLACE_EXISTING. An incomplete directory must never appear at the output name.
            Files.move(stage, target);
            return target;
        } catch (IOException | RuntimeException failure) {
            try (var walk = Files.walk(stage)) {
                for (var file : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void copy(Path source, Path stage) throws IOException {
        try (var walk = Files.walk(source)) {
            for (var path : walk.toList()) {
                if (path.equals(source) || path.equals(source.resolve("session.lock")))
                    continue;
                var output = stage.resolve(source.relativize(path));
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    requirePlainDirectory(path);
                    Files.createDirectory(output);
                } else {
                    requirePlainFile(path);
                    Files.copy(path, output, LinkOption.NOFOLLOW_LINKS);
                    requirePlainFile(output);
                    if (Files.mismatch(path, output) != -1)
                        throw new IOException("Mirror changed during snapshot");
                }
            }
        }
        Files.writeString(stage.resolve("session.lock"), "\u2603", StandardOpenOption.CREATE_NEW);
    }

    static void install(Stage stage, Path relative, String sourceId, RegionFileStore files,
            Map<Integer, Slot> pristine, List<Replacement> replacements) throws IOException {
        var region = stage.root().resolve(relative);
        stage.keep(region);
        var slots = files.read(region);
        requireSlots(pristine, slots);
        for (var change : replacements)
            slots.put(
                    change.slot(), files.encode(slots.get(change.slot()).timestampSeconds(), change.saved()));
        files.write(region, slots);
        var verified = files.read(region);
        requireSlots(slots, verified);
        Map<ChunkCoordinate, ChunkRecord> before = new HashMap<>();
        Map<ChunkCoordinate, ChunkRecord> after = new HashMap<>();
        long completed = Instant.now().toEpochMilli();
        for (var change : replacements) {
            var row = change.row();
            var coordinate = new ChunkCoordinate(row.x(), row.z());
            before.put(coordinate, row);
            after.put(coordinate, verify(change, files.chunk(verified.get(change.slot())), completed));
        }
        var db = MirrorSavePaths.at(stage.root()).chunkIndex();
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + db)) {
            MirrorImportIndex.requireCurrent(connection, db);
            var index = new ChunkIndexStore(connection, sourceId);
            if (!index.publishVerified(DIMENSION, before, after).isEmpty())
                throw new IOException("Replay index changed");
        } catch (SQLException failure) {
            throw new IOException("Cannot publish verified replay rows", failure);
        }
        try (var connection = MirrorImportIndex.openReadOnly(db)) {
            var index = new ChunkIndexStore(connection, sourceId);
            for (var row : after.values())
                if (!row.equals(index.queryChunk(DIMENSION, row.x(), row.z())))
                    throw new IOException("Index verification failed");
        } catch (SQLException failure) {
            throw new IOException("Cannot re-read committed replay rows", failure);
        }
    }

    private static void requireSlots(Map<Integer, Slot> expected, Map<Integer, Slot> actual)
            throws IOException {
        if (!expected.keySet().equals(actual.keySet()))
            throw new IOException("Region occupancy changed");
        for (var entry : expected.entrySet()) {
            if (!ImportRegion.matches(actual.get(entry.getKey()), entry.getValue()))
                throw new IOException("Region payload changed at slot " + entry.getKey());
        }
    }

    private static ChunkRecord verify(Replacement change, NbtValue.CompoundValue actual, long completed)
            throws IOException {
        var receipt = CaptureReceipt.read(actual.portableFields(), change.receipt().scope());
        var digest = ChunkCaptureEvidence.payloadDigest(actual);
        if (!change.receipt().equals(receipt)
                || !digest.equals(ChunkCaptureEvidence.payloadDigest(change.saved())))
            throw new IOException("Staged receipt or payload mismatch");
        var expected = new ReplaySections(change.saved());
        var observed = new ReplaySections(actual);
        for (int y : change.changed())
            ReplaySections.checkSameSamples(expected.palette(y), observed.palette(y));
        return receipt.indexRecord(digest, completed);
    }
}
