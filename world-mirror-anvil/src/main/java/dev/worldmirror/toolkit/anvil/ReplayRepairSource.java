package dev.worldmirror.toolkit.anvil;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.worldmirror.toolkit.anvil.NbtValue.CompoundValue;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.format.WorldLineage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import static dev.worldmirror.toolkit.anvil.ImportSavePaths.*;
import static dev.worldmirror.toolkit.anvil.ReplaySections.check;
import static io.github.billstark001.worldmirror.format.ChunkIndexStore.REPLAY_IMPORT;

/** Index namespaces select rows. Only the graph can bind a server endpoint to a logical origin. */
record ReplayRepairSource(String root, ReplaySourceRouting.Evidence route) {
    static ReplayRepairSource resolve(Path save, MirrorImportMetadata.Identity identity,
            AnalysisExportMetadata export) throws IOException {
        String parent = identity.parentNodeId();
        var kind = WorldLineage.kindOfId(parent);
        String direct = kind == WorldLineage.Kind.REMOTE || kind == WorldLineage.Kind.LOCAL ? parent : null;
        if (export != null)
            requireWorld(export);
        if (ReplaySourceRouting.graphSource(save, null).file() == null) {
            if (export != null && kind == WorldLineage.Kind.LOCAL)
                throw new IOException("Remote export contradicts local mirror parent");
            // Detached copies have no endpoint binding. Each coordinate must retain its original packet.
            return new ReplayRepairSource(direct, null);
        }
        // Without an export there is no endpoint to bind. Still trace intermediate mirrors and
        // check any recorded origin against the graph's root, instead of trusting the immediate parent.
        var route = ReplaySourceRouting.verify(save, identity.nodeId(), parent,
                export == null ? null : export.sourceKey(), ChunkImporter.Routing.AUTO, export == null);
        var upstream = route.lineage() == null ? null : route.lineage().root();
        return new ReplayRepairSource(upstream == null ? direct : upstream.id(), route);
    }

    private static void requireWorld(AnalysisExportMetadata export) throws IOException {
        String endpoint = export.sourceKey();
        if (endpoint == null || !endpoint.startsWith("server:") || endpoint.substring(7).isBlank()
                || endpoint.substring(7).strip().matches("(?i)unknown\\.?(?::.*)?"))
            throw new IOException("Export has no known replay endpoint");
        String seed = export.hashedSeed();
        if (seed == null || !seed.matches("[0-9a-f]{1,16}"))
            throw new IOException("Export is missing its hashed seed");
        String expected = AnalysisWorldExporter.worldId(endpoint, Long.parseUnsignedLong(seed, 16));
        if (!expected.equals(export.worldId()))
            throw new IOException("Export world ID contradicts its endpoint or hashed seed");
    }

    void requireOrigin(ChunkRecord row) {
        if (row.baseOrigin() == null)
            return;
        check((root == null || root.equals(row.baseOrigin())) && REPLAY_IMPORT.equals(row.baseSource())
                        && row.baseTime() == row.updateTime(),
                "capture baseline contradicts mirror origin or replay observation");
    }

    void requireExport(CompoundValue target, CompoundValue exported, ChunkRecord row) {
        if (target.values().containsKey("ReplayRecovered")) {
            ReplayPacketEvidence.requireSamePackets(target, exported, row.updateTime());
            return;
        }
        // Neither a common address nor an identical capture time distinguishes worlds on one server.
        check(route != null && row.baseDigest() != null
                        && row.baseDigest().equals(ChunkCaptureEvidence.inputDigest(exported)),
                "resaved target lacks a verified binding to this export");
    }

    static void requireSameClaim(ChunkRecord current, ChunkRecord backup) {
        check(backup != null && backup.updateTime() == current.updateTime()
                        && current.updateSource().equals(backup.updateSource()),
                "backup capture time or owner differs");
        check(Objects.equals(current.baseOrigin(), backup.baseOrigin())
                        && Objects.equals(current.baseSource(), backup.baseSource())
                        && Objects.equals(current.baseTime(), backup.baseTime())
                        && Objects.equals(current.baseDigest(), backup.baseDigest()),
                "backup input baseline differs");
    }

    /** A prior estimate is also a sealed replay_import with the same capture time. Its report might
     * have been removed when archiving the save. Require independent evidence for the actual samples. */
    static void requireBackupProof(ChunkRecord row, CompoundValue backup) {
        if (!backup.values().containsKey("ReplayRecovered"))
            check(row.baseDigest() != null
                            && row.baseDigest().equals(ChunkCaptureEvidence.inputDigest(backup)),
                    "backup lacks a packet or a verified input baseline for this terrain");
    }

    static void requireUnestimatedBackup(Path save) throws IOException {
        Path root = save.resolve("backups");
        requirePlainDirectory(root);
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS))
            return;
        try (var backups = Files.newDirectoryStream(root, "toolkit-replay-*")) {
            for (Path backup : backups) checkReport(backup);
        }
    }

    private static void checkReport(Path backup) throws IOException {
        requirePlainDirectory(backup);
        Path path = backup.resolve("repair-report.json");
        requirePlainFile(path);
        var reader = new ObjectMapper()
                             .reader()
                             .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                             .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            var report = reader.readTree(in);
            if (report == null || !report.path("chunks").isArray()
                    || !report.path("inferredSections").isIntegralNumber()
                    || report.path("inferredSections").longValue() != 0)
                throw new IOException("Backup contains inferred sections or an invalid recovery report");
            for (var entry : report.path("chunks")) {
                if ("INFERRED".equals(entry.path("source").textValue()))
                    throw new IOException("Backup contains inferred sections");
            }
        }
    }
}
