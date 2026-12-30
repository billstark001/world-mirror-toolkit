package dev.worldmirror.toolkit.dh;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Stable JSON and plain-text views used by both front ends. */
public final class DhReport {
    public enum Assessment { VALID_TERRAIN, SUSPECT_STALE, INSUFFICIENT_EVIDENCE, UNPARSEABLE }
    public enum Difference {
        SAME,
        GEOMETRY_CHANGED,
        AIR_TO_TERRAIN,
        TERRAIN_TO_AIR,
        STAGES_CHANGED,
        OLD_ONLY,
        NEW_ONLY,
        UNPARSEABLE
    }
    public record Row(DhPosition position, int format, int compression, Boolean regenerate, long savedChunks,
            long totalChunks, int terrainColumns, int airColumns, int missingColumns, boolean mirrorBiomeUsed,
            List<String> usedBlocks, Map<Integer, Long> rawSteps, Map<Integer, Long> effectiveSteps,
            boolean meetsRequiredStage, Assessment assessment, String problem) {}

    public static final class Group {
        public long rows, meetsRequiredStage, airOnly, withTerrain, terrainColumns, airColumns,
                missingColumns, absentMca, partialMca, fullMca, unknownMca, terrainWithoutMca,
                airAtRequiredStage;
        public long minBlockX, minBlockZ, maxBlockX, maxBlockZ;
        public final Map<Integer, Long> rawSteps = new TreeMap<>(), effectiveSteps = new TreeMap<>();
        public final Map<String, Long> regenerate = new TreeMap<>();
        public final Map<Assessment, Long> assessments = new TreeMap<>();
        public final Map<Assessment, DhPosition> examples = new TreeMap<>();

        private String summary() {
            return """
                     rows=%d blocks X[%d..%d] Z[%d..%d] stage-ready=%d
                      air-only=%d air-stage-ready=%d terrain=%d terrain-without-MCA=%d MCA[none/partial/full/unknown]=%d/%d/%d/%d
                      columns[air/terrain/missing]=%d/%d/%d raw=%s effective=%s regenerate=%s
                      %s
                    """.formatted(rows, minBlockX, maxBlockX, minBlockZ, maxBlockZ, meetsRequiredStage, airOnly,
                    airAtRequiredStage, withTerrain, terrainWithoutMca, absentMca, partialMca, fullMca,
                    unknownMca, airColumns, terrainColumns, missingColumns, rawSteps, effectiveSteps,
                    regenerate, assessments);
        }

        private void count(Row row) {
            var pos = row.position;
            long width = pos.chunksPerSide() * 16;
            long x = width * pos.x(), z = width * pos.z();
            minBlockX = rows == 0 ? x : Math.min(minBlockX, x);
            minBlockZ = rows == 0 ? z : Math.min(minBlockZ, z);
            maxBlockX = rows == 0 ? x + width - 1 : Math.max(maxBlockX, x + width - 1);
            maxBlockZ = rows == 0 ? z + width - 1 : Math.max(maxBlockZ, z + width - 1);
            rows++;
            if (row.airColumns == 4096)
                airOnly++;
            if (row.terrainColumns > 0)
                withTerrain++;
            if (row.meetsRequiredStage)
                meetsRequiredStage++;
            if (row.airColumns == 4096 && row.meetsRequiredStage)
                airAtRequiredStage++;
            terrainColumns += row.terrainColumns;
            airColumns += row.airColumns;
            missingColumns += row.missingColumns;
            if (row.savedChunks < 0)
                unknownMca++;
            else if (row.savedChunks == 0)
                absentMca++;
            else if (row.savedChunks == row.totalChunks)
                fullMca++;
            else
                partialMca++;
            if (row.savedChunks == 0 && row.terrainColumns > 0)
                terrainWithoutMca++;
            row.rawSteps.forEach((k, v) -> rawSteps.merge(k, v, Long::sum));
            row.effectiveSteps.forEach((k, v) -> effectiveSteps.merge(k, v, Long::sum));
            regenerate.merge(String.valueOf(row.regenerate), 1L, Long::sum);
            assessments.merge(row.assessment, 1L, Long::sum);
            examples.putIfAbsent(row.assessment, pos);
        }
    }

    public static final class Dimension {
        public final String name, minecraft;
        public final Generation generation;
        public String database, schema, mcaProblem, problem;
        public long rows;
        public final Map<String, Group> groups = new TreeMap<>();
        public final Map<String, Long> referencedBlockRows = new TreeMap<>();
        public final List<Row> samples = new ArrayList<>();

        Dimension(String name, ClosedSave save) {
            this.name = name;
            minecraft = save.version.minecraftVersion();
            generation = Generation.read(save, name);
        }

        void add(Row row) {
            rows++;
            String key = "d" + row.position.detail() + " v" + row.format + " codec" + row.compression;
            Group group = groups.computeIfAbsent(key, k -> new Group());
            if (!group.examples.containsKey(row.assessment) && samples.size() < 24)
                samples.add(row);
            group.count(row);
            for (String block : row.usedBlocks) referencedBlockRows.merge(block, 1L, Long::sum);
        }
    }

    public record Change(Difference kind, Row before, Row after) {}
    public final List<Dimension> dimensions = new ArrayList<>();
    public final Map<Difference, Long> differences = new TreeMap<>();
    public final Map<Difference, Change> examples = new TreeMap<>();
    public final String interpretation =
            "DH 3.5 SURFACE_THEN_CHUNKS / FEATURES. Stage eligibility alone cannot show scheduling or seed provenance.";
    public String comparisonProblem;

    DhReport() {}

    public boolean hasErrors() {
        return comparisonProblem != null
                || dimensions.stream().anyMatch(d
                        -> d.problem != null || d.mcaProblem != null
                                || d.groups.values().stream().anyMatch(
                                        g -> g.assessments.containsKey(Assessment.UNPARSEABLE)));
    }

    void add(Difference kind, Row before, Row after) {
        differences.merge(kind, 1L, Long::sum);
        examples.putIfAbsent(kind, new Change(kind, before, after));
    }

    public String json() throws IOException {
        return new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(this);
    }

    public String text() {
        var out = new StringBuilder(interpretation).append('\n');
        for (var item : dimensions) {
            out.append("\n")
                    .append(item.name)
                    .append(" MC ")
                    .append(item.minecraft)
                    .append("  ")
                    .append(item.database)
                    .append("  rows=")
                    .append(item.rows)
                    .append("  schema=")
                    .append(item.schema)
                    .append('\n')
                    .append(item.generation)
                    .append('\n');
            if (item.problem != null)
                out.append(item.problem).append('\n');
            if (item.mcaProblem != null)
                out.append(item.mcaProblem).append('\n');
            item.groups.forEach((key, group) -> out.append(key).append(group.summary()));
            if (item.rows == 1)
                out.append(item.samples.getFirst()).append('\n');
        }
        if (comparisonProblem != null)
            out.append(comparisonProblem).append('\n');
        if (!differences.isEmpty()) {
            out.append("\nComparison (source then copy) ").append(differences).append('\n');
            examples.forEach((kind, e)
                                     -> out.append(kind)
                                             .append(' ')
                                             .append(e.before == null ? e.after.position : e.before.position)
                                             .append('\n'));
        }
        return out.toString();
    }
}
