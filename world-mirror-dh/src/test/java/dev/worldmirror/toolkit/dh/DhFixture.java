package dev.worldmirror.toolkit.dh;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdOutputStream;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;
import net.jpountz.lz4.LZ4FrameOutputStream;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.XZOutputStream;

final class DhFixture {
    static final String OVERWORLD = "minecraft:overworld";
    static final String VOID = "worldmirror:mirror_overworld_DH-BSW_AIR";
    static final String AIR = "minecraft:plains_DH-BSW_AIR";
    static final String STONE = "minecraft:plains_DH-BSW_minecraft:stone_STATE_{}";
    static final String GRASS = "minecraft:plains_DH-BSW_minecraft:grass_block_STATE_{snowy:false}";
    static final Path DATABASE = Path.of("dimensions/minecraft/overworld/data/DistantHorizons.sqlite");

    private DhFixture() {}

    static Path world(Path root) throws IOException {
        Files.createDirectories(root.resolve("data/minecraft"));
        Files.createDirectories(root.resolve(DATABASE).getParent());
        try (var out = nbt(root.resolve("level.dat"))) {
            compound(out, "Data");
            out.writeByte(3);
            out.writeUTF("DataVersion");
            out.writeInt(5023);
            compound(out, "Version");
            text(out, "Name", "26.3");
            out.write(new byte[3]);
        }
        try (var out = nbt(root.resolve("data/minecraft/world_gen_settings.dat"))) {
            compound(out, "data");
            compound(out, "dimensions");
            compound(out, OVERWORLD);
            compound(out, "generator");
            text(out, "type", "minecraft:noise");
            text(out, "settings", OVERWORLD);
            compound(out, "biome_source");
            text(out, "type", "minecraft:multi_noise");
            text(out, "preset", OVERWORLD);
            out.write(new byte[6]);
        }
        Files.writeString(root.resolve(MirrorFormat.METADATA_FILE), """
              {"format":"worldmirror","metadataSchema":3,
               "generation":{"mode":"SEEDED","revision":2,"preset":"minecraft:normal","dataVersion":5023,
                   "settingsDigest":"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                   "seedEpoch":"238e3bd6-0c1d-4359-acfe-6c16368f582f"}}
              """);
        return root;
    }

    private static DataOutputStream nbt(Path path) throws IOException {
        var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(path)));
        compound(out, "");
        return out;
    }

    private static void text(DataOutputStream out, String key, String data) throws IOException {
        out.writeByte(8);
        out.writeUTF(key);
        out.writeUTF(data);
    }

    private static void compound(DataOutputStream out, String key) throws IOException {
        out.writeByte(10);
        out.writeUTF(key);
    }

    static Path mca(Path root) throws IOException {
        Path file = root.resolve("dimensions/minecraft/overworld/region/r.-1.-1.mca");
        Files.createDirectories(file.getParent());
        var contents = ByteBuffer.allocate(4096 * 3);
        contents.putInt(4 * 1023, 0x201);
        return Files.write(file, contents.array());
    }

    static Connection create(Path root) throws SQLException {
        var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve(DATABASE));
        try (var sql = db.createStatement()) {
            sql.execute("CREATE TABLE Schema (SchemaVersionId INT, ScriptName TEXT)");
            sql.execute("INSERT INTO Schema VALUES (14, '0130-regenerate.sql')");
            sql.execute("""
                CREATE TABLE FullData (
                DetailLevel INT, PosX INT, PosZ INT, MinY INT, DataFormatVersion INT,
                CompressionMode INT, Regenerate INT, Data BLOB, NorthAdjData BLOB, SouthAdjData BLOB,
                EastAdjData BLOB, WestAdjData BLOB, ColumnGenerationStep BLOB, Mapping BLOB,
                PRIMARY KEY (DetailLevel,PosX,PosZ))
                """);
            return db;
        } catch (SQLException bad) {
            db.close();
            throw bad;
        }
    }

    static void row(Connection db, String coords, int format, int codec, int id, String... mappings)
            throws SQLException, IOException {
        var pos = DhPosition.parse(coords);
        var data = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(data)) {
            out.writeInt(mappings.length);
            for (String value : mappings) out.writeUTF(value);
        }
        byte[] steps = new byte[4096];
        Arrays.fill(steps, (byte) 9);
        try (var stmt = db.prepareStatement("INSERT INTO FullData VALUES (?,?,?,-64,?,?,?,?,?,?,?,?,?,?)")) {
            stmt.setInt(1, pos.detail());
            stmt.setInt(2, pos.x());
            stmt.setInt(3, pos.z());
            stmt.setInt(4, format);
            stmt.setInt(5, codec);
            stmt.setInt(6, format == 2 ? 1 : 0);
            stmt.setBytes(7, encode(codec, segment(62 * 62, id)));
            byte[] edge = encode(codec, segment(64, id));
            for (int i = 8; i <= 11; i++) stmt.setBytes(i, edge);
            stmt.setBytes(12, encode(codec, steps));
            stmt.setBytes(13, encode(codec, data.toByteArray()));
            stmt.executeUpdate();
        }
    }

    static byte[] segment(int columns, int id) {
        byte[] data = new byte[4 * columns];
        Arrays.fill(data, 0, columns, (byte) 1);
        Arrays.fill(data, columns, 2 * columns, (byte) (id * 4 + 1));
        Arrays.fill(data, 2 * columns, 3 * columns, (byte) 1);
        Arrays.fill(data, 3 * columns, 4 * columns, (byte) 2);
        return data;
    }

    private static byte[] encode(int codec, byte[] bytes) throws IOException {
        if (codec == 0 || codec > 4)
            return bytes;
        if (codec == 4)
            return Zstd.compress(bytes);
        var out = new ByteArrayOutputStream();
        try (var zip = switch (codec) {
            case 1 -> new LZ4FrameOutputStream(out);
            case 2 -> new ZstdOutputStream(out);
            case 3 -> new XZOutputStream(out, new LZMA2Options(0));
            default -> throw new IllegalArgumentException();
        }) {
            zip.write(bytes);
        }
        return out.toByteArray();
    }
}
