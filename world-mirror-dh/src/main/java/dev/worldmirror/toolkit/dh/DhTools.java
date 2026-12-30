package dev.worldmirror.toolkit.dh;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.worldmirror.toolkit.anvil.SaveInspection;
import dev.worldmirror.toolkit.core.IsolatedOutput;
import dev.worldmirror.toolkit.dh.DhReport.Difference;
import dev.worldmirror.toolkit.dh.DhScan.Sample;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Optional, offline DH inspection. Only prepare writes persistent files, all under a new game directory. */
public final class DhTools {
    private DhTools() {}

    /** Omit the dimension to include native dimensions and any discovered custom DH databases. */
    public static DhReport inspect(Path world, String dimension, DhPosition at) throws IOException {
        DhReport result = new DhReport();
        Path temp = IsolatedOutput.temporaryDirectory(world);
        try (var save = new ClosedSave(world)) {
            for (var key : dimension == null ? save.dimensions() : List.of(dimension)) {
                try (var scan = new DhScan(save, key, at, false, temp)) {
                    result.dimensions.add(scan.info);
                    while (scan.next() != null) checkInterrupted();
                }
            }
            save.verify();
        }
        return result;
    }

    /** Compare matching rows by decoded biome/block columns and generation stages, not palette index. */
    public static DhReport compare(Path world, Path copy, String dimension, DhPosition at)
            throws IOException {
        Objects.requireNonNull(dimension);
        if (Files.isSameFile(world, copy))
            throw new IOException("Select two different saves");
        Path temp = IsolatedOutput.temporaryDirectory(world, copy);
        DhReport result = new DhReport();
        try (var original = new ClosedSave(world); var fresh = new ClosedSave(copy);
                var before = new DhScan(original, dimension, at, true, temp);
                var after = new DhScan(fresh, dimension, at, true, temp)) {
            result.dimensions.add(before.info);
            result.dimensions.add(after.info);
            if (before.info.database.equals("READABLE") && after.info.database.equals("READABLE"))
                merge(result, before, after);
            if (!before.info.database.equals("READABLE") || !after.info.database.equals("READABLE")) {
                result.differences.clear();
                result.examples.clear();
                result.comparisonProblem =
                        "Both selected dimensions need readable DH databases. Run DH in the test instance and close it before comparing.";
            }
            original.verify();
            fresh.verify();
        }
        return result;
    }

    private static void merge(DhReport result, DhScan before, DhScan after) throws IOException {
        Sample left = before.next(), right = after.next();
        while ((left != null || right != null) && before.info.problem == null && after.info.problem == null) {
            checkInterrupted();
            int order = left == null ? 1
                    : right == null  ? -1
                                     : left.row().position().compareTo(right.row().position());
            if (order < 0)
                result.add(Difference.OLD_ONLY, left.row(), null);
            else if (order > 0)
                result.add(Difference.NEW_ONLY, null, right.row());
            else
                result.add(difference(left, right), left.row(), right.row());
            if (order <= 0)
                left = before.next();
            if (order >= 0)
                right = after.next();
        }
    }

    private static Difference difference(Sample left, Sample right) {
        var a = left.payload();
        var b = right.payload();
        if (a == null || b == null)
            return Difference.UNPARSEABLE;
        if (a.air == 4096 && b.terrain > 0)
            return Difference.AIR_TO_TERRAIN;
        if (a.terrain > 0 && b.air == 4096)
            return Difference.TERRAIN_TO_AIR;
        if (!a.geometry.equals(b.geometry))
            return Difference.GEOMETRY_CHANGED;
        if (!Arrays.equals(a.raw, b.raw) || !Arrays.equals(a.effective, b.effective)
                || !Objects.equals(left.row().regenerate(), right.row().regenerate()))
            return Difference.STAGES_CHANGED;
        return Difference.SAME;
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Inspection interrupted");
    }

    /** Stage an independent instance without the selected cache. Preserve all original SQLite files. */
    public static Path prepare(Path world, Path instance, String dimension) throws IOException {
        Path output = IsolatedOutput.requireNew(instance, world);
        try (var save = new ClosedSave(world)) {
            SaveInspection.requireRecoveredSave(save.root);
            Path db = save.directory(dimension).resolve("data").resolve(ClosedSave.DB);
            Path stage = Files.createTempDirectory(output.getParent(), ".dh-prepare-");
            try {
                Path baseline = stage.resolve("dh-baseline");
                save.copyDatabase(db, baseline.resolve(save.root.relativize(db.getParent())));
                var excluded = new HashSet<Path>();
                for (String member : ClosedSave.DB_FILES) excluded.add(db.resolveSibling(member));
                save.copyWorld(stage.resolve("saves/dh-test"), excluded);
                var manifest = new Baseline(
                        dimension, save.version.minecraftVersion(), Generation.read(save, dimension));
                new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                        baseline.resolve("baseline.json").toFile(), manifest);
                save.verify();
                Files.move(stage, output);
                return output.resolve("saves/dh-test");
            } catch (IOException | RuntimeException failure) {
                try {
                    ClosedSave.discard(stage);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    private record Baseline(String dimension, String minecraft, Generation generation) {}
}
