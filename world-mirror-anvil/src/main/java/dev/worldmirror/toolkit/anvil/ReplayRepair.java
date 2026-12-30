package dev.worldmirror.toolkit.anvil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;

/** A separate, offline recovery workflow. The original mirror remains the authoritative backup. */
public final class ReplayRepair {
    public enum Source { EXPORT, EMBEDDED, BACKUP, INFERRED, SKIPPED }

    /** Inclusive chunk coordinates in the Nether. */
    public record Bounds(int minX, int minZ, int maxX, int maxZ) {
        public Bounds {
            if (minX > maxX || minZ > maxZ)
                throw new IllegalArgumentException("invalid repair bounds");
        }
        boolean includes(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    public record Options(Path save, Path export, Path backup, Bounds bounds, boolean inferFromBelow) {
        public Options {
            Objects.requireNonNull(save);
        }
    }

    public record Entry(int x, int z, Source source, List<Integer> sections, String reason) {
        public Entry {
            sections = List.copyOf(sections);
        }
    }

    public record Plan(Options options, List<Entry> chunks, String fingerprint) {
        public Plan {
            chunks = List.copyOf(chunks);
        }
        public Map<String, Object> summary() {
            var summary = new LinkedHashMap<String, Object>();
            summary.put("fingerprint", fingerprint);
            summary.put("changedChunks", changedChunks());
            summary.put("changedSections", changedSections());
            summary.put("inferredSections", inferredSections());
            summary.put("chunks", chunks);
            return summary;
        }
        public int changedChunks() {
            return (int) chunks.stream().filter(c -> c.source() != Source.SKIPPED).count();
        }
        public int changedSections() {
            return chunks.stream().mapToInt(c -> c.sections().size()).sum();
        }
        public int inferredSections() {
            return chunks.stream()
                    .filter(c -> c.source() == Source.INFERRED)
                    .mapToInt(c -> c.sections().size())
                    .sum();
        }
    }

    /** No lock file, world changes, or SQLite sidecars are created in the input. */
    public Plan plan(Options options) throws IOException {
        var canonical = new Options(options.save().toRealPath(), real(options.export()),
                real(options.backup()), options.bounds(), options.inferFromBelow());
        return new ReplayRepairScan(canonical).run(null);
    }

    private static Path real(Path file) throws IOException {
        return file == null ? null : file.toRealPath();
    }

    /** Publish only a verified separate directory. This never imports into a live mirror. */
    public Path execute(Plan preview, Path output) throws IOException {
        return ReplayRepairInstall.publish(preview, output);
    }
}
