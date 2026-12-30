package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.core.ChunkPos;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;

/** Prepare one analysis region without truncating the destination on an encoding failure. */
final class RegionFileWriter {
    private final RegionFileStore regions = new RegionFileStore();

    void write(Path regionPath, Map<ChunkPos, NbtValue.CompoundValue> chunks) throws IOException {
        if (chunks.isEmpty())
            return;
        var slots = new TreeMap<Integer, RegionFileStore.Slot>();
        int now = (int) Instant.now().getEpochSecond();
        for (var entry : chunks.entrySet()) {
            var pos = entry.getKey();
            if (!pos.region().fileName().equals(regionPath.getFileName().toString()))
                throw new IOException("chunk " + pos + " outside region " + regionPath);
            var chunk = entry.getValue();
            slots.put(pos.localIndex(), regions.encode(captureSeconds(chunk, now), chunk));
        }
        regions.write(regionPath, slots);
    }

    private int captureSeconds(NbtValue.CompoundValue chunk, int fallback) {
        NbtValue replay = chunk.values().get("ReplayRecovered");
        if (replay instanceof NbtValue.CompoundValue data
                && data.values().get("CaptureTimestampMillis") instanceof NbtValue.LongValue time
                && time.value() > 0) {
            return (int) (time.value() / 1000);
        }
        return fallback;
    }
}
