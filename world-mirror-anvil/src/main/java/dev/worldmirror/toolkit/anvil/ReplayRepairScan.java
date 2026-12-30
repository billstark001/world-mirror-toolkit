package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.anvil.NbtValue.CompoundValue;
import dev.worldmirror.toolkit.anvil.RegionFileStore.Slot;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Entry;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Options;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Plan;
import dev.worldmirror.toolkit.anvil.ReplayRepair.Source;
import dev.worldmirror.toolkit.core.ChunkPos;
import dev.worldmirror.toolkit.core.DimensionKey;
import dev.worldmirror.toolkit.core.MirrorSavePaths;
import dev.worldmirror.toolkit.core.ToolkitException;
import dev.worldmirror.toolkit.core.WorldLayout;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.format.ChunkRecordCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import static dev.worldmirror.toolkit.anvil.ImportSavePaths.*;
import static dev.worldmirror.toolkit.anvil.ReplaySections.check;
import static io.github.billstark001.worldmirror.format.ChunkIndexStore.REPLAY_IMPORT;

/** A second scan under the native lease builds a private candidate, never touching live MCA or SQLite. */
final class ReplayRepairScan {
    static final String DIMENSION = DimensionKey.NETHER.value();
    private final Options options;
    private final RegionFileStore files = new RegionFileStore();
    private final ReplayPacketEvidence packets = new ReplayPacketEvidence();
    private final MessageDigest proof = ImportRegion.sha256();
    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, Map<Integer, ChunkRecord>> rows = new TreeMap<>();
    private final Path terrain;
    private final WorldSaveVersion worldVersion;
    private final WorldSaveVersion backupVersion;
    private final MirrorImportMetadata metadata;
    private final ReplayRepairSource provenance;
    private final Path exportDir;
    private final AnalysisExportMetadata export;
    private final Path backupDir;
    private final Map<ChunkCoordinate, ChunkRecord> previous;
    private final Path conflicts;
    private final Path backupConflicts;

    ReplayRepairScan(Options options) throws IOException {
        this.options = options;
        var save = options.save();
        metadata = readMirror(save);
        worldVersion = AnvilVersion.readSave(save);
        terrain = regionDirectory(
                save, WorldLayout.forVersion(worldVersion.minecraftVersion()), DimensionKey.NETHER);
        conflicts = conflictDir(save);
        proof(options.toString());
        proof(worldVersion.toString());
        proof(metadata.document().toString());
        var indexed = readClaims(save, metadata);
        for (var row : indexed.values()) {
            if (REPLAY_IMPORT.equals(row.updateSource()))
                rows.computeIfAbsent(regionName(row), ignored -> new TreeMap<>()).put(slot(row), row);
        }
        if (options.export() != null) {
            requireSeparate(options.export());
            requirePlainFile(options.export().resolve(AnalysisExportMetadata.FILE_NAME));
            export = AnalysisExportMetadata.read(options.export());
            var version = AnvilVersion.readSave(options.export());
            proof(version.toString());
            if (version.dataVersion() != export.dataVersion()
                    || !version.minecraftVersion().equals(export.minecraftVersion())
                    || !export.chunksByDimension().containsKey(DIMENSION))
                throw new IOException("Export identity, dimension or version mismatch");
            exportDir = regionDirectory(options.export(),
                    WorldLayout.parse(export.layout(), export.minecraftVersion()), DimensionKey.NETHER);
            proof(export.sourceKey() == null ? "" : export.sourceKey());
            proof(String.valueOf(export.worldId()));
            proof(String.valueOf(export.hashedSeed()));
        } else {
            export = null;
            exportDir = null;
        }
        provenance = ReplayRepairSource.resolve(save, metadata.identity(), export);
        proof(provenance.toString());
        if (options.backup() != null) {
            requireSeparate(options.backup());
            var earlier = readMirror(options.backup());
            if (!metadata.identity().equals(earlier.identity())
                    || earlier.lastSyncTime() > metadata.lastSyncTime())
                throw new IOException("Backup is not an earlier snapshot of this mirror");
            ReplayRepairSource.requireUnestimatedBackup(options.backup());
            backupVersion = AnvilVersion.readSave(options.backup());
            proof(backupVersion.toString());
            backupDir = regionDirectory(options.backup(),
                    WorldLayout.forVersion(backupVersion.minecraftVersion()), DimensionKey.NETHER);
            backupConflicts = conflictDir(options.backup());
            previous = readClaims(options.backup(), earlier);
            proof(earlier.document().toString());
        } else {
            backupVersion = null;
            backupDir = null;
            backupConflicts = null;
            previous = Map.of();
        }
    }

    private void requireSeparate(Path other) throws IOException {
        if (options.save().startsWith(other) || other.startsWith(options.save()))
            throw new IOException("Evidence and mirror must be separate trees");
    }

    private static MirrorImportMetadata readMirror(Path root) throws IOException {
        requirePlainDirectory(root);
        requireRecoveredSave(root);
        return MirrorImportMetadata.read(MirrorSavePaths.at(root).metadata());
    }

    private static Path conflictDir(Path save) throws IOException {
        var root = save.resolve("conflict_chunks");
        requirePlainDirectory(root);
        return regionDirectory(root, WorldLayout.LEGACY, DimensionKey.NETHER);
    }

    private static String regionName(ChunkRecord row) {
        return "r." + (row.x() >> 5) + "." + (row.z() >> 5) + ".mca";
    }

    private static int slot(ChunkRecord r) {
        return (r.x() & 31) + 32 * (r.z() & 31);
    }

    private void proof(String s) {
        proof.update(s.getBytes(StandardCharsets.UTF_8));
        proof.update((byte) 0);
    }

    private Map<ChunkCoordinate, ChunkRecord> readClaims(Path save, MirrorImportMetadata meta)
            throws IOException {
        Path db = MirrorSavePaths.at(save).chunkIndex();
        try (var snapshot = MirrorImportIndex.Snapshot.open(
                     db, false, options.save(), options.export(), options.backup())) {
            if (snapshot.connection == null)
                throw new IOException("Missing World Mirror chunk index");
            MirrorImportIndex.requireCurrent(snapshot.connection, db);
            var index = new ChunkIndexStore(snapshot.connection, meta.identity().sourceId());
            Map<ChunkCoordinate, ChunkRecord> result = new HashMap<>();
            for (var row : index.queryAll(DIMENSION)) result.put(new ChunkCoordinate(row.x(), row.z()), row);
            return result;
        } catch (SQLException error) {
            throw new IOException("Cannot read replay claims", error);
        }
    }

    private Map<Integer, Slot> read(Path directory, String name) throws IOException {
        if (directory == null)
            return Map.of();
        Path region = directory.resolve(name);
        requirePlainFile(region);
        return files.read(region);
    }

    private BitSet pending(Path directory, String name) throws IOException {
        if (directory == null)
            return new BitSet();
        Path file = directory.resolve(name);
        requirePlainFile(file);
        return files.occupiedSlots(file);
    }

    private void observe(Path folder, String name, Map<Integer, ChunkRecord> claims) throws IOException {
        var slots = read(folder, name);
        var pending = pending(conflicts, name);
        var earlier = read(backupDir, name);
        var unresolved = pending(backupConflicts, name);
        for (var row : claims.values()) {
            int i = slot(row);
            if (pending.get(i) || slots.get(i) == null)
                continue;
            try {
                var raw = files.chunk(slots.get(i));
                boolean embedded = raw.values().containsKey("ReplayRecovered");
                if (!embedded && !earlier.containsKey(i))
                    continue;
                validate(raw, row, worldVersion);
                if (embedded) {
                    packets.observe(raw, row.updateTime());
                    hash(slots.get(i));
                }
                if (!earlier.containsKey(i) || unresolved.get(i))
                    continue;
                var old = validateBackup(raw, row, earlier.get(i));
                if (old.values().containsKey("ReplayRecovered")) {
                    new ReplaySections(raw).requireConsistent(new ReplaySections(old));
                    packets.observeBackup(old, row.updateTime());
                    hash(earlier.get(i));
                }
            } catch (IllegalArgumentException | ToolkitException | IOException invalid) {
                // Unusable captures cannot contribute any ID/name pairs. Decisions report errors below.
            }
        }
    }

    private void observeExport() throws IOException {
        try (var regions = Files.list(exportDir)) {
            for (var path :
                    regions.filter(p -> p.getFileName().toString().matches("r\\.-?[0-9]+\\.-?[0-9]+\\.mca"))
                            .sorted()
                            .toList()) {
                String name = path.getFileName().toString();
                for (var slot : read(exportDir, name).entrySet())
                    observeExportSlot(name, slot.getKey(), slot.getValue());
            }
        }
    }

    private void requireExportChunk(CompoundValue chunk) throws IOException {
        check(NbtValue.intValue(export.dataVersion()).equals(chunk.values().get("DataVersion")),
                "export chunk DataVersion mismatch");
        ChunkFacts.requireImportable(chunk);
    }

    private void observeExportSlot(String name, int index, Slot slot) throws IOException {
        var chunk = files.chunk(slot);
        var fields = chunk.values();
        if (!(fields.get("xPos") instanceof NbtValue.IntValue x)
                || !(fields.get("zPos") instanceof NbtValue.IntValue z))
            return;
        var pos = new ChunkPos(x.value(), z.value());
        if (pos.localIndex() != index || !pos.region().fileName().equals(name))
            return;
        try {
            requireExportChunk(chunk);
            packets.observeExport(chunk, ChunkFacts.from(chunk, 0).captureTimeMillis(), export);
            hash(slot);
        } catch (IllegalArgumentException | ToolkitException | IOException invalid) {
            // Not a source of registry names. The matching coordinate must also pass verifyExport.
        }
    }

    Plan run(ReplayRepairInstall.Stage stage) throws IOException {
        // Evidence may be outside the requested write bounds, but never outside the same recording.
        for (var group : rows.entrySet()) observe(terrain, group.getKey(), group.getValue());
        if (exportDir != null)
            observeExport();
        for (var group : rows.entrySet()) process(stage, group.getKey(), group.getValue());
        return new Plan(options, entries, HexFormat.of().formatHex(proof.digest()));
    }

    record Replacement(
            int slot, ChunkRecord row, CompoundValue saved, CaptureReceipt receipt, List<Integer> changed) {}

    private void process(ReplayRepairInstall.Stage stage, String name, Map<Integer, ChunkRecord> claims)
            throws IOException {
        if (options.bounds() != null
                && claims.values().stream().noneMatch(r -> options.bounds().includes(r.x(), r.z())))
            return;
        var slots = read(terrain, name);
        var fromExport = read(exportDir, name);
        var fromBackup = read(backupDir, name);
        var pending = pending(conflicts, name);
        var backupPending = pending(backupConflicts, name);
        var planned = new ArrayList<Replacement>();
        for (var row : claims.values()) {
            if (options.bounds() != null && !options.bounds().includes(row.x(), row.z()))
                continue;
            int i = slot(row);
            proof.update(ChunkRecordCodec.encode(row));
            hash(slots.get(i));
            hash(fromExport.get(i));
            hash(fromBackup.get(i));
            if (backupDir != null)
                proof.update(ChunkRecordCodec.encode(previous.get(new ChunkCoordinate(row.x(), row.z()))));
            try {
                check(!pending.get(i), "pending manual conflict");
                check(!backupPending.get(i), "backup has a pending manual conflict");
                check(slots.get(i) != null, "indexed terrain is missing");
                var update = assess(row, files.chunk(slots.get(i)), fromExport.get(i), fromBackup.get(i));
                planned.add(update);
                proof(ChunkCaptureEvidence.payloadDigest(update.saved()));
            } catch (IllegalArgumentException | ToolkitException | IOException malformed) {
                entries.add(new Entry(row.x(), row.z(), Source.SKIPPED, List.of(),
                        malformed.getCause() == null ? malformed.getMessage()
                                                     : malformed.getCause().getMessage()));
            }
            proof(entries.getLast().toString());
        }
        if (stage != null && !planned.isEmpty()) {
            var relative = options.save().relativize(terrain.resolve(name));
            ReplayRepairInstall.install(
                    stage, relative, metadata.identity().sourceId(), files, slots, planned);
        }
    }

    private void hash(Slot slot) {
        proof(slot == null ? "absent" : ImportRegion.fingerprint(ImportRegion.sha256(), slot));
    }

    private CaptureReceipt validate(CompoundValue chunk, ChunkRecord row, WorldSaveVersion saveVersion) {
        provenance.requireOrigin(row);
        var fields = chunk.values();
        check(NbtValue.intValue(row.x()).equals(fields.get("xPos"))
                        && NbtValue.intValue(row.z()).equals(fields.get("zPos"))
                        && fields.get("DataVersion") instanceof NbtValue.IntValue version
                        && version.value() > 0 && version.value() <= saveVersion.dataVersion(),
                "invalid terrain coordinates or DataVersion");
        check(row.updateTime() > 0 && row.editRevision() == null && !SeedTerrainEvidence.hasReceipt(chunk),
                "seed terrain or edited capture");
        var scope = new CaptureReceipt.Scope(
                metadata.identity().nodeId(), metadata.identity().sourceId(), DIMENSION, row.x(), row.z());
        var receipt = CaptureReceipt.read(chunk.portableFields(), scope);
        if (row.payloadDigest() != null)
            check(row.payloadDigest().equals(ChunkCaptureEvidence.payloadDigest(chunk)),
                    "local payload changed");
        if (receipt != null) {
            check(receipt.indexRecord(ChunkCaptureEvidence.payloadDigest(chunk), row.completedAt())
                            .equals(row),
                    "capture receipt no longer matches complete index row");
            return receipt;
        }
        check(row.baseDigest() == null, "baseline without sealed receipt");
        return new CaptureReceipt(scope, row.updateSource(), row.updateTime(), null, null, null);
    }

    private Replacement assess(ChunkRecord row, CompoundValue current, Slot fresh, Slot prior)
            throws IOException {
        var receipt = validate(current, row, worldVersion);
        var target = new ReplaySections(current);
        check(target.needsRepair(), "no candidate air sections");
        Source source;
        String reason;
        long time = row.updateTime();
        var backup = validateBackup(current, row, prior);
        boolean backupOnly = fresh == null && !current.values().containsKey("ReplayRecovered");
        if (backupOnly && backup != null)
            ReplayRepairSource.requireBackupProof(row, backup);
        var supporting = backup == null ? null : packets.verifyBackup(backup, time, backupOnly);
        if (supporting != null)
            target.requireConsistent(supporting);
        if (fresh != null) {
            var original = files.chunk(fresh);
            requireExportChunk(original);
            validateReference(current, original, row);
            provenance.requireExport(current, original, row);
            if (backup != null && backup.values().containsKey("ReplayRecovered"))
                ReplayPacketEvidence.requireSamePackets(backup, original, time);
            var verified = packets.verifyExport(original, time, export);
            if (supporting != null)
                supporting.requireConsistent(verified);
            target.recover(verified);
            source = Source.EXPORT;
            reason = "fresh replay export, matched event and retained samples";
        } else if (current.values().containsKey("ReplayRecovered")) {
            var verified = packets.reconstruct(current, time);
            if (supporting != null)
                supporting.requireConsistent(verified);
            target.recover(verified);
            source = Source.EMBEDDED;
            reason = "embedded packet, registry inferred from retained samples of this recording";
        } else if (supporting != null) {
            target.recover(supporting);
            source = Source.BACKUP;
            reason = "earlier mirror, matched observation and verified packet or input baseline";
        } else {
            check(options.inferFromBelow(), "no verified source");
            reason = target.infer();
            source = Source.INFERRED;
        }
        check(!target.changes().isEmpty(), "no recoverable air sections");
        target.checkOccupants();
        var prepared = target.materialize();
        var sealed = ChunkCaptureEvidence.seal(prepared, receipt);
        var result = new Replacement(slot(row), row, sealed, receipt, target.changes());
        entries.add(new Entry(row.x(), row.z(), source, target.changes(), reason));
        return result;
    }

    private CompoundValue validateBackup(CompoundValue current, ChunkRecord row, Slot prior)
            throws IOException {
        var claim = previous.get(new ChunkCoordinate(row.x(), row.z()));
        if (prior == null) {
            check(claim == null, "indexed backup terrain is missing");
            return null;
        }
        ReplayRepairSource.requireSameClaim(row, claim);
        var old = files.chunk(prior);
        validate(old, claim, backupVersion);
        validateReference(current, old, row);
        if (current.values().containsKey("ReplayRecovered") && old.values().containsKey("ReplayRecovered"))
            ReplayPacketEvidence.requireSamePackets(current, old, row.updateTime());
        return old;
    }

    private static void validateReference(CompoundValue current, CompoundValue ref, ChunkRecord row) {
        check(NbtValue.intValue(row.x()).equals(ref.values().get("xPos"))
                        && NbtValue.intValue(row.z()).equals(ref.values().get("zPos")),
                "reference coordinates differ");
        if (ref.values().containsKey("ReplayRecovered"))
            ReplayPacketEvidence.recording(ref, row.updateTime());
        check(current.values().get("DataVersion").equals(ref.values().get("DataVersion")),
                "recovery requires matching chunk DataVersions");
    }
}
