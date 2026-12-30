package dev.worldmirror.toolkit.dh;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdException;
import com.github.luben.zstd.ZstdInputStream;
import io.github.billstark001.worldmirror.format.MirrorBiome;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import net.jpountz.lz4.LZ4Exception;
import net.jpountz.lz4.LZ4FrameInputStream;
import org.tukaani.xz.XZInputStream;

/** DH FullData v2/3. Count referenced IDs, not dictionary membership or blob size. */
final class DhPayload {
    private static final String[] DATA = {
            "Data", "NorthAdjData", "SouthAdjData", "EastAdjData", "WestAdjData"};
    private static final int MAX_BLOB = 16 * 1024 * 1024;
    private static final String SEPARATOR = "_DH-BSW_";
    private static final Pattern BLOCK = Pattern.compile("AIR|[a-z0-9_.-]+:[a-z0-9_./-]+");
    private final int compression;
    private final Entry[] mapping;
    private final boolean[] used;
    private final boolean compare;
    private final MessageDigest digest;
    private final Map<String, Integer> canonical = new HashMap<>();
    final TreeSet<String> usedBlocks = new TreeSet<>();
    final byte[] raw;
    final byte[] effective;
    int air, terrain, mirrorAir, missing;
    boolean mirrorUsed;
    String geometry;

    private record Entry(String text, String block, boolean mirror, boolean air) {}

    DhPayload(ResultSet row, int format, int compression, String dimension, boolean compare, int minY)
            throws SQLException, IOException {
        if (format != 2 && format != 3)
            throw new IOException("Unsupported DataFormatVersion " + format);
        if (compression < 0 || compression > 4)
            throw new IOException("Unsupported CompressionMode " + compression);
        this.compression = compression;
        this.compare = compare;
        this.digest = compare ? sha256() : null;
        raw = unpack(row, "ColumnGenerationStep", 4096);
        require(raw.length == 4096, "Invalid generation step count");
        effective = raw.clone();
        for (int i = 0; i < raw.length; i++) {
            require(raw[i] >= -1 && raw[i] <= 9, "Unknown generation step");
            if (format < 3 && raw[i] >= 8)
                effective[i] = 5;
        }
        mapping = mapping(unpack(row, "Mapping", MAX_BLOB), MirrorBiome.forDimension(dimension));
        used = new boolean[mapping.length];
        if (compare) {
            digest.update(ByteBuffer.allocate(4).putInt(minY).array());
        }
        for (int edge = 0; edge < DATA.length; edge++) readSegment(unpack(row, DATA[edge], MAX_BLOB), edge);
        require(air + terrain + missing == 4096, "Column count mismatch");
        if (compare)
            geometry = HexFormat.of().formatHex(digest.digest());
    }

    private static Entry[] mapping(byte[] bytes, MirrorBiome mirror) throws IOException {
        var stream = new DataInputStream(new ByteArrayInputStream(bytes));
        int count = stream.readInt();
        require(count >= 0 && count <= Math.min(262144, bytes.length / 2), "Invalid mapping size");
        var map = new Entry[count];
        for (int i = 0; i < count; i++) {
            String text = stream.readUTF();
            int cut = text.indexOf(SEPARATOR);
            require(cut > 0 && cut + SEPARATOR.length() < text.length(), "Invalid mapping entry");
            String state = text.substring(cut + SEPARATOR.length());
            int end = state.indexOf("_STATE_");
            String block = end < 0 ? state : state.substring(0, end);
            require(BLOCK.matcher(block).matches(), "Invalid block identifier");
            boolean air = block.equals("AIR") || block.equals("minecraft:air")
                    || block.equals("minecraft:cave_air") || block.equals("minecraft:void_air");
            boolean owned = mirror != null && mirror.id().equals(text.substring(0, cut));
            map[i] = new Entry(text, block, owned, air);
        }
        require(stream.available() == 0, "Trailing mapping bytes");
        return map;
    }

    private byte[] unpack(ResultSet row, String field, int limit) throws SQLException, IOException {
        byte[] rawBytes = row.getBytes(field);
        require(rawBytes != null && rawBytes.length > 0 && rawBytes.length <= MAX_BLOB,
                "Missing or oversized blob");
        if (compression == 0)
            return rawBytes;
        try {
            if (compression == 4) {
                long size = Zstd.getFrameContentSize(rawBytes);
                require(size > 0 && size <= limit, "Invalid Zstd frame content size");
                return Zstd.decompress(rawBytes, (int) size);
            }
            try (var in = decoder(new ByteArrayInputStream(rawBytes))) {
                byte[] data = in.readNBytes(limit + 1);
                require(data.length <= limit, "Oversized compressed stream");
                return data;
            }
        } catch (ZstdException | LZ4Exception | IllegalArgumentException | IndexOutOfBoundsException bad) {
            throw new IOException("Invalid compressed data", bad);
        }
    }

    private InputStream decoder(InputStream source) throws IOException {
        return switch (compression) {
            case 1 -> new LZ4FrameInputStream(source);
            case 2 -> new ZstdInputStream(source).setLongMax(24);
            case 3 -> new XZInputStream(source, 65536);
            default -> throw new IOException("Unknown stream codec");
        };
    }

    private void readSegment(byte[] data, int edge) throws IOException {
        Cursor input = new Cursor(data);
        int[] lengths = new int[edge == 0 ? 62 * 62 : 64];
        int points = 0;
        for (int i = 0; i < lengths.length; i++) {
            int length = input.varint();
            require(length <= 4096, "Too many points per column");
            lengths[i] = length;
            points += length;
        }
        require(points <= Math.min(2_000_000, input.remaining() / 2), "Invalid point count");
        int[] metadata = new int[points];
        ByteBuffer normalized = compare ? ByteBuffer.allocate(4 * lengths.length + points * 12) : null;
        int lights = 0;
        int start = 0;
        // DH writes North/South first, then East/West overwrite the shared four corners.
        boolean omitCorners = edge == 1 || edge == 2;
        for (int i = 0; i < lengths.length; i++) {
            boolean count = !omitCorners || (i != 0 && i != 63);
            lights += column(input, metadata, start, lengths[i], count, normalized);
            start += lengths[i];
        }
        int first = omitCorners ? lengths[0] : 0;
        int last = omitCorners ? points - lengths[63] : points;
        for (int i = 0; i < points; i++) {
            int height = input.varint();
            require(height > 0 && height < 4096, "Invalid point height");
            metadata[i] |= height << 2;
            if (compare && i >= first && i < last)
                normalized.putInt(height);
        }
        int bottom = 0;
        for (int i = 0; i < points; i++) {
            int item = metadata[i];
            int delta = (item & 1) == 0 ? 0 : input.varint();
            bottom += ((delta >>> 1) ^ -(delta & 1)) - (item >>> 2);
            require(bottom >= 0 && bottom + (item >>> 2) <= 4096, "Invalid point extent");
            if (compare && i >= first && i < last)
                normalized.putInt(bottom);
        }
        require(input.remaining() == lights, "Invalid light byte count");
        if (compare)
            digest.update(normalized.flip());
    }

    private int column(Cursor input, int[] metadata, int start, int size, boolean count,
            ByteBuffer normalized) throws IOException {
        int lights = 0;
        boolean nonAir = false;
        boolean allMirror = true;
        if (compare && count)
            normalized.putInt(size);
        for (int j = 0; j < size; j++) {
            int value = input.varint();
            int id = value >>> 2;
            require(id < mapping.length, "Invalid block mapping reference");
            var entry = mapping[id];
            metadata[start + j] = value & 3;
            lights += (value >>> 1) & 1;
            nonAir |= !entry.air;
            allMirror &= entry.mirror;
            if (count)
                mirrorUsed |= entry.mirror;
            if (compare && count)
                normalized.putInt(canonicalId(entry.text));
            if (count && !used[id]) {
                used[id] = true;
                usedBlocks.add(entry.block);
            }
        }
        if (count) {
            if (size == 0)
                missing++;
            else if (nonAir)
                terrain++;
            else {
                air++;
                if (allMirror)
                    mirrorAir++;
            }
        }
        return lights;
    }

    private int canonicalId(String text) {
        return canonical.computeIfAbsent(text, key -> {
            byte[] bytes = key.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
            digest.update(bytes);
            return canonical.size();
        });
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
    private static void require(boolean condition, String message) throws IOException {
        if (!condition)
            throw new IOException(message);
    }

    private static final class Cursor {
        private final byte[] data;
        private int p;
        Cursor(byte[] bytes) {
            data = bytes;
        }
        int remaining() {
            return data.length - p;
        }
        int varint() throws IOException {
            int result = 0;
            for (int shift = 0; shift <= 28 && p < data.length; shift += 7) {
                int value = data[p++] & 255;
                require(shift < 28 || value < 8, "Invalid VarInt");
                result |= (value & 127) << shift;
                if (value < 128)
                    return result;
            }
            throw new IOException("Truncated VarInt");
        }
    }
}
