package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.anvil.NbtValue.CompoundValue;
import dev.worldmirror.toolkit.core.DimensionKey;
import io.github.billstark001.worldmirror.format.BiomePalette;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import static dev.worldmirror.toolkit.anvil.ReplaySections.*;

/** Learns only ID/name pairs actually observed together, scoped to one recording and start time. */
final class ReplayPacketEvidence {
    private static final IntFunction<String> IDS = id -> id < 0 ? null : "id:" + id;
    private final Map<Recording, Names> registries = new HashMap<>();
    private final Map<Recording, Names> exports = new HashMap<>();
    private final Map<Recording, Names> backups = new HashMap<>();
    private final Map<String, RegistryMappings> mappings = new HashMap<>();

    private record Recording(String filename, long start, String version) {}

    private static final class Names {
        final Map<Integer, String> values = new HashMap<>();
        final Map<String, Integer> reverse = new HashMap<>();
        boolean contradictory;

        void observe(BiomePalette ids, BiomePalette disk) {
            for (int i = 0; i < 64; i++) {
                int id = Integer.parseInt(ids.nameAt(i).substring(3));
                add(id, disk.nameAt(i));
            }
        }

        void add(int id, String name) {
            var prior = values.putIfAbsent(id, name);
            var key = reverse.putIfAbsent(name, id);
            contradictory |= prior != null && !prior.equals(name) || key != null && key != id;
        }

        void include(Names other) {
            if (other == null)
                return;
            contradictory |= other.contradictory;
            other.values.forEach(this::add);
        }
    }

    private static long time(CompoundValue chunk, String key) {
        if (chunk.values().get(key) instanceof NbtValue.LongValue t && t.value() >= 0)
            return t.value();
        throw new IllegalArgumentException("missing replay timestamp");
    }

    static CompoundValue replay(CompoundValue root) {
        return compound(root.values().get("ReplayRecovered"));
    }

    static Recording recording(CompoundValue root, long capture) {
        var meta = replay(root);
        check(AnalysisChunkBuilder.REPLAY_FORMAT.equals(text(meta, "Format"))
                        && DimensionKey.NETHER.value().equals(text(meta, "Dimension"))
                        && time(meta, "CaptureTimestampMillis") == capture
                        && !meta.values().containsKey("Warnings"),
                "replay proof disagrees with index or has warnings");
        time(meta, "LatestReplayEvent");
        String name = text(meta, "SourceReplay");
        long start = capture - time(meta, "LatestTimestampMillis");
        String version = text(meta, "MinecraftVersion");
        check(!"unknown".equals(name) && start > 0 && version.equals(text(meta, "ProtocolVersion")),
                "unknown recording");
        return new Recording(name, start, version);
    }

    static byte[] raw(CompoundValue root, String field) {
        if (replay(root).values().get(field) instanceof NbtValue.ByteArrayValue data)
            return data.value();
        throw new IllegalArgumentException("missing " + field);
    }

    void observe(CompoundValue root, long capture) throws IOException {
        observe(root, capture, registries);
    }

    void observeBackup(CompoundValue root, long capture) throws IOException {
        observe(root, capture, backups);
    }

    private void observe(CompoundValue root, long capture, Map<Recording, Names> labels) throws IOException {
        var key = recording(root, capture);
        var disk = new ReplaySections(root);
        var decoded = decode(root, key, IDS);
        disk.requireSameTerrain(decoded);
        var names = labels.computeIfAbsent(key, ignored -> new Names());
        for (int y = 0; y < HEIGHT; y++) {
            if (disk.get(y) != null && !disk.plainAir(y))
                names.observe(decoded.palette(y), disk.palette(y));
        }
    }

    /** Never learn a missing backup ID from the separate export or the possibly damaged target. */
    ReplaySections verifyBackup(CompoundValue root, long capture, boolean soleSource) throws IOException {
        var disk = new ReplaySections(root);
        if (!root.values().containsKey("ReplayRecovered"))
            return disk;
        var key = recording(root, capture);
        var names = backups.get(key);
        var combined = new Names();
        combined.include(names);
        combined.include(registries.get(key));
        combined.include(exports.get(key));
        check(names != null && !combined.contradictory, "conflicting or missing backup registry");
        if (!soleSource) {
            disk.requireSameTerrain(decode(root, key, IDS));
            return disk;
        }
        var verified = decode(root, key, names.values::get);
        disk.requireConsistent(verified);
        return verified;
    }

    ReplaySections reconstruct(CompoundValue root, long capture) throws IOException {
        var key = recording(root, capture);
        var names = registries.get(key);
        var fresh = exports.get(key);
        check(names != null && !names.contradictory && !names.values.isEmpty()
                        && (fresh == null || !fresh.contradictory),
                "ambiguous or unavailable recording registry");
        return decode(root, key, names.values::get);
    }

    private Recording manifest(CompoundValue root, long capture, AnalysisExportMetadata export) {
        var key = recording(root, capture);
        check(export.replayFiles().contains(key.filename()) && export.minecraftVersion().equals(key.version())
                        && export.dataVersion() == ChunkFacts.from(root, 0).dataVersion()
                        && capture >= export.firstCaptureMillis() && capture <= export.lastCaptureMillis(),
                "capture outside export manifest");
        return key;
    }

    /** Merge in both directions across the recording, including export columns outside the requested area.
     * An external label never supplies an unknown ID to an embedded-only repair. */
    void observeExport(CompoundValue root, long capture, AnalysisExportMetadata export) throws IOException {
        var key = manifest(root, capture, export);
        var names = exports.computeIfAbsent(key, ignored -> {
            var combined = new Names();
            combined.include(registries.get(key));
            return combined;
        });
        var included = new ReplaySections(root);
        var ids = decode(root, key, IDS);
        for (int y = 0; y < HEIGHT; y++)
            check(included.get(y) != null && sameBlocks(included.get(y), ids.get(y)),
                    "invalid replay export");
        for (int y = 0; y < HEIGHT; y++) names.observe(ids.palette(y), included.palette(y));
    }

    ReplaySections verifyExport(CompoundValue root, long capture, AnalysisExportMetadata export)
            throws IOException {
        var key = manifest(root, capture, export);
        var names = exports.get(key);
        check(names != null && !names.contradictory, "conflicting export or retained recording registry");
        var verified = decode(root, key, names.values::get);
        var included = new ReplaySections(root);
        for (int y = 0; y < HEIGHT; y++) {
            check(included.get(y) != null && sameBlocks(included.get(y), verified.get(y)),
                    "invalid replay export");
            checkSameSamples(included.palette(y), verified.palette(y));
        }
        return verified;
    }

    private ReplaySections decode(CompoundValue root, Recording key, IntFunction<String> names)
            throws IOException {
        check(List.of("26.1.2", "26.2", "26.3").contains(key.version()), "unsupported packet version");
        var blocks = mappings.get(key.version());
        if (blocks == null) {
            blocks = RegistryMappings.loadBundled(key.version());
            mappings.put(key.version(), blocks);
        }
        check(blocks.dataVersion() == ChunkFacts.from(root, 0).dataVersion(), "replay DataVersion mismatch");
        var terrain =
                new ChunkSectionDecoder().decode(raw(root, "RawLevelChunkData"), blocks, 0, names).sections();
        check(terrain.size() == HEIGHT, "incomplete packet");
        var light = new LightDataDecoder().decode(raw(root, "RawLightData"), -1, HEIGHT);
        List<NbtValue> result = new ArrayList<>();
        for (var sc : terrain) {
            int y = height(sc);
            var fields = new LinkedHashMap<>(sc.values());
            if (light.sky().containsKey(y))
                fields.put("SkyLight", NbtValue.byteArray(light.sky().get(y)));
            if (light.block().containsKey(y))
                fields.put("BlockLight", NbtValue.byteArray(light.block().get(y)));
            result.add(NbtValue.compound(fields));
        }
        var values = new LinkedHashMap<>(root.values());
        values.put("sections", NbtValue.list(NbtTagId.COMPOUND, result));
        return new ReplaySections(NbtValue.compound(values));
    }

    static void requireSamePackets(CompoundValue current, CompoundValue other, long time) {
        check(recording(current, time).equals(recording(other, time))
                        && time(replay(current), "LatestReplayEvent")
                                == time(replay(other), "LatestReplayEvent")
                        && Arrays.equals(raw(current, "RawLevelChunkData"), raw(other, "RawLevelChunkData"))
                        && Arrays.equals(raw(current, "RawLightData"), raw(other, "RawLightData")),
                "recording differs from retained packet");
    }
}
