package dev.worldmirror.toolkit.dh;

import dev.worldmirror.toolkit.dh.DhReport.Assessment;
import dev.worldmirror.toolkit.dh.DhReport.Row;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.sqlite.SQLiteConfig;

/** Stream rows in DH key order to avoid storing terrain or all 4,096 steps per row. */
final class DhScan implements AutoCloseable {
    record Sample(Row row, DhPayload payload) {}
    private static final String QUERY = """
        SELECT DetailLevel, PosX, PosZ, MinY, DataFormatVersion, CompressionMode, Regenerate,
            CASE WHEN typeof(Data)='blob' AND length(Data)<=16777216 THEN Data END AS Data,
            CASE WHEN typeof(NorthAdjData)='blob' AND length(NorthAdjData)<=16777216 THEN NorthAdjData END AS NorthAdjData,
            CASE WHEN typeof(SouthAdjData)='blob' AND length(SouthAdjData)<=16777216 THEN SouthAdjData END AS SouthAdjData,
            CASE WHEN typeof(EastAdjData)='blob' AND length(EastAdjData)<=16777216 THEN EastAdjData END AS EastAdjData,
            CASE WHEN typeof(WestAdjData)='blob' AND length(WestAdjData)<=16777216 THEN WestAdjData END AS WestAdjData,
            CASE WHEN typeof(ColumnGenerationStep)='blob' AND length(ColumnGenerationStep)<=16777216 THEN ColumnGenerationStep END AS ColumnGenerationStep,
            CASE WHEN typeof(Mapping)='blob' AND length(Mapping)<=16777216 THEN Mapping END AS Mapping
        FROM FullData
        """;

    final DhReport.Dimension info;
    private final boolean compare;
    private final McaCoverage coverage;
    private final Path temporary;
    private Connection db;
    private ResultSet rows;
    private DhPosition previous;

    DhScan(ClosedSave save, String dimension, DhPosition at, boolean compare, Path temp) throws IOException {
        Path directory = save.directory(dimension);
        this.info = new DhReport.Dimension(dimension, save);
        this.compare = compare;
        coverage = new McaCoverage(directory.resolve("region"));
        info.mcaProblem = coverage.problem();
        Path input = directory.resolve("data").resolve(ClosedSave.DB);
        temporary = Files.createTempDirectory(temp, "toolkit-dh-");
        try {
            if (Files.notExists(input)) {
                info.database = "MISSING";
                if (ClosedSave.DB_FILES.stream().anyMatch(
                            member -> Files.exists(input.resolveSibling(member))))
                    unreadable("Orphaned SQLite transaction files");
                return;
            }
            for (var member : ClosedSave.DB_FILES) {
                Path file = input.resolveSibling(member);
                if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    unreadable("Expected a plain SQLite file for " + member);
                    return;
                }
            }
            Path copy = save.copyDatabase(input, temporary);
            Path journal = copy.resolveSibling(ClosedSave.DB + "-journal");
            if (Files.exists(journal) && Files.size(journal) > 0) {
                unreadable("Unresolved rollback journal");
                return;
            }
            query(copy, at);
        } catch (SQLException bad) {
            unreadable(bad.getMessage());
        } catch (IOException | RuntimeException bad) {
            close();
            throw bad;
        }
    }

    private void unreadable(String message) {
        info.database = "UNPARSEABLE";
        info.problem = message == null ? "Cannot read FullData" : message;
    }

    private void query(Path copy, DhPosition at) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        db = DriverManager.getConnection("jdbc:sqlite:" + copy, config.toProperties());
        try (var stmt = db.createStatement()) {
            stmt.execute("PRAGMA query_only=ON");
            stmt.execute("PRAGMA trusted_schema=OFF");
            boolean schema;
            try (var r = stmt.executeQuery(
                         "SELECT name FROM sqlite_schema WHERE type='table' AND name='Schema'")) {
                schema = r.next();
            }
            if (schema) {
                try (var r = stmt.executeQuery(
                             "SELECT SchemaVersionId, ScriptName FROM Schema ORDER BY SchemaVersionId DESC LIMIT 1")) {
                    if (r.next())
                        info.schema = r.getInt(1) + " " + r.getString(2);
                }
            }
            try (var r = stmt.executeQuery(
                         "SELECT name FROM sqlite_schema WHERE type='table' AND name='FullData'")) {
                if (!r.next())
                    throw new SQLException("Missing DH FullData table");
            }
        }
        var stmt =
                db.prepareStatement(QUERY + (at == null ? "" : " WHERE DetailLevel=? AND PosX=? AND PosZ=?")
                        + " ORDER BY DetailLevel, PosX, PosZ");
        if (at != null) {
            stmt.setInt(1, at.detail());
            stmt.setInt(2, at.x());
            stmt.setInt(3, at.z());
        }
        rows = stmt.executeQuery();
        info.database = "READABLE";
    }

    Sample next() {
        if (rows == null)
            return null;
        try {
            if (!rows.next())
                return null;
            DhPosition pos = new DhPosition(integer("DetailLevel"), integer("PosX"), integer("PosZ"));
            if (previous != null && previous.compareTo(pos) >= 0)
                throw new SQLException("Duplicate or unsorted FullData key");
            previous = pos;
            int format = integer("DataFormatVersion");
            int compression = integer("CompressionMode");
            Boolean regenerate =
                    rows.getObject("Regenerate") == null ? null : switch (integer("Regenerate")) {
                        case 0 -> false;
                        case 1 -> true;
                        default -> throw new SQLException("Invalid Regenerate flag");
                    };
            long saved = coverage.slots(pos), total = pos.chunksPerSide() * pos.chunksPerSide();
            Sample sample;
            try {
                var payload = new DhPayload(rows, format, compression, info.name, compare, integer("MinY"));
                var effective = histogram(payload.effective);
                boolean ready = effective.firstKey() >= (pos.detail() == 0 ? 8 : 5);
                var status = status(saved, ready, payload);
                var row = new Row(pos, format, compression, regenerate, saved, total, payload.terrain,
                        payload.air, payload.missing, payload.mirrorUsed, List.copyOf(payload.usedBlocks),
                        histogram(payload.raw), effective, ready, status, null);
                sample = new Sample(row, payload);
            } catch (IOException bad) {
                sample =
                        new Sample(new Row(pos, format, compression, regenerate, saved, total, 0, 0, 0, false,
                                           List.of(), Map.of(), Map.of(), false, Assessment.UNPARSEABLE,
                                           bad.getMessage() == null ? "Invalid payload" : bad.getMessage()),
                                null);
            }
            info.add(sample.row);
            return sample;
        } catch (SQLException | IllegalArgumentException invalid) {
            unreadable("Stopped after " + info.rows + " rows. " + invalid.getMessage());
            return null;
        }
    }

    private int integer(String field) throws SQLException {
        if (rows.getObject(field) instanceof Integer value)
            return value;
        throw new SQLException("Expected an integer for " + field);
    }

    private Assessment status(long saved, boolean ready, DhPayload payload) {
        if (saved == 0 && payload.mirrorAir == 4096 && info.generation.normalOverworld(info.name))
            return Assessment.SUSPECT_STALE;
        if (ready && payload.missing == 0 && payload.terrain > 0 && !payload.mirrorUsed)
            return Assessment.VALID_TERRAIN;
        return Assessment.INSUFFICIENT_EVIDENCE;
    }

    private static TreeMap<Integer, Long> histogram(byte[] steps) {
        long[] counts = new long[11];
        for (byte step : steps) counts[step + 1]++;
        var result = new TreeMap<Integer, Long>();
        for (int i = 0; i < counts.length; i++)
            if (counts[i] != 0)
                result.put(i - 1, counts[i]);
        return result;
    }

    @Override
    public void close() throws IOException {
        try {
            if (db != null)
                db.close();
        } catch (SQLException e) {
            throw new IOException(e);
        } finally {
            ClosedSave.discard(temporary);
        }
    }
}
