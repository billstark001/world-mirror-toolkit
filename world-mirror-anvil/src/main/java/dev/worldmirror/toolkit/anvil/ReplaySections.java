package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.anvil.NbtValue.CompoundValue;
import dev.worldmirror.toolkit.anvil.NbtValue.ListValue;
import io.github.billstark001.worldmirror.format.BiomePalette;
import io.github.billstark001.worldmirror.format.PackedPalette;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** A complete Nether column has 16 terrain sections. Light-only boundary slots are independent. */
final class ReplaySections {
    private static final Set<String> NETHER = Set.of("minecraft:nether_wastes", "minecraft:basalt_deltas",
            "minecraft:crimson_forest", "minecraft:warped_forest", "minecraft:soul_sand_valley");
    private static final String PLAINS = "minecraft:plains";
    private final int cells;
    private final int version;
    static final int HEIGHT = 16;

    private final CompoundValue root;
    private final Map<Integer, CompoundValue> sections = new TreeMap<>();
    private final Map<Integer, BiomePalette> palettes = new HashMap<>();
    private final List<Integer> changes = new ArrayList<>();

    ReplaySections(CompoundValue root) {
        this.root = root;
        check(NbtValue.stringValue("minecraft:full").equals(AnvilBiomes.status(root.values()))
                        && NbtValue.intValue(0).equals(root.values().get("yPos")),
                "not full Nether terrain");
        if (!(root.values().get("DataVersion") instanceof NbtValue.IntValue version))
            throw new IllegalArgumentException("missing DataVersion");
        this.version = version.value();
        cells = AnvilVersion.chunk(this.version).biomeCells;
        var format = AnvilVersion.chunk(this.version).blocks;
        boolean terrain = false;
        for (NbtValue value : list(root, "sections")) {
            var section = compound(value);
            int y = height(section);
            check(y >= -1 && y <= HEIGHT && sections.put(y, section) == null, "invalid section Y");
            requireLights(section);
            if (y == -1 || y == HEIGHT) {
                check(!section.values().containsKey("block_states") && !section.values().containsKey("biomes")
                                && !section.values().containsKey("noise_biomes"),
                        "unexpected boundary terrain");
                continue;
            }
            palettes.put(y, AnvilBiomes.read(section, "biomes", this.version));
            if (section.values().containsKey("noise_biomes")) {
                check(cells == 4096, "unexpected noise biome grid");
                AnvilBiomes.read(section, "noise_biomes", this.version);
            }
            terrain |= hasTerrain(section, format);
        }
        check(terrain, "no terrain anchor");
    }

    static void check(boolean valid, String message) {
        if (!valid)
            throw new IllegalArgumentException(message);
    }

    static CompoundValue compound(NbtValue tag) {
        if (tag instanceof CompoundValue value)
            return value;
        throw new IllegalArgumentException("missing compound");
    }

    static int height(CompoundValue section) {
        if (section.values().get("Y") instanceof NbtValue.ByteValue y)
            return y.value();
        throw new IllegalArgumentException("missing section Y");
    }

    static String text(CompoundValue tag, String key) {
        if (tag.values().get(key) instanceof NbtValue.StringValue s && !s.value().isBlank())
            return s.value();
        throw new IllegalArgumentException("missing " + key);
    }

    static List<NbtValue> list(CompoundValue tag, String key) {
        if (tag.values().get(key) instanceof ListValue list)
            return list.values();
        throw new IllegalArgumentException("missing " + key);
    }

    private static long[] data(CompoundValue tag) {
        if (!tag.values().containsKey("data"))
            return null;
        if (tag.values().get("data") instanceof NbtValue.LongArrayValue a)
            return a.value();
        throw new IllegalArgumentException("bad packed data");
    }

    private static boolean hasTerrain(CompoundValue section, BlockStateFormat format) {
        var palette = blockPalette(section);
        boolean[] solid = new boolean[palette.size()];
        for (int i = 0; i < palette.size(); i++) {
            String name = format.name(palette.get(i));
            check(name != null && !name.isBlank(), "invalid version-specific block state");
            solid[i] = !BlockStateFormat.air(name);
        }
        if (solid.length == 1)
            return solid[0];
        int bits = Math.max(4, PackedPalette.bits(solid.length));
        long[] words = data(compound(section.values().get("block_states")));
        boolean found = false;
        for (int cell = 0; cell < 4096; cell++) {
            int id = PackedPalette.cell(words, bits, cell);
            check(id < solid.length, "bad block palette index");
            found |= solid[id];
        }
        return found;
    }

    private static String blockName(NbtValue state) {
        if (state instanceof NbtValue.StringValue s)
            return s.value();
        var block = compound(state);
        return text(block,
                block.values().containsKey("Name")       ? "Name"
                        : block.values().containsKey("") ? ""
                                                         : "id");
    }

    private static List<NbtValue> blockPalette(CompoundValue sc) {
        var states = compound(sc.values().get("block_states"));
        var palette = list(states, "palette");
        check(!palette.isEmpty() && palette.size() <= 4096, "invalid block palette");
        int bits = Math.max(4, PackedPalette.bits(palette.size()));
        long[] words = data(states);
        check(palette.size() == 1 ? words == null
                                  : words != null && words.length == PackedPalette.wordCount(4096, bits),
                "wrong block array length");
        return palette;
    }

    static boolean pureAir(CompoundValue section) {
        var palette = blockPalette(section);
        return palette.size() == 1 && "minecraft:air".equals(blockName(palette.getFirst()));
    }

    private static List<NbtValue> canonicalBlocks(CompoundValue section) {
        return blockPalette(section)
                .stream()
                .map(value -> {
                    if (value instanceof CompoundValue tag && tag.values().size() > 1) {
                        Map<String, NbtValue> fields = new LinkedHashMap<>(tag.values());
                        if (fields.containsKey("Name"))
                            fields.put("id", fields.remove("Name"));
                        if (fields.containsKey("Properties"))
                            fields.put("properties", fields.remove("Properties"));
                        return (NbtValue) NbtValue.compound(fields);
                    }
                    return NbtValue.stringValue(blockName(value));
                })
                .toList();
    }

    /** Section palette order and compression may change on load. No edited blocks may be overwritten. */
    static boolean sameBlocks(CompoundValue a, CompoundValue b) {
        var left = canonicalBlocks(a);
        var right = canonicalBlocks(b);
        long[] lw = data(compound(a.values().get("block_states")));
        long[] rw = data(compound(b.values().get("block_states")));
        int lb = Math.max(4, PackedPalette.bits(left.size()));
        int rb = Math.max(4, PackedPalette.bits(right.size()));
        if (left.equals(right) && Arrays.equals(lw, rw))
            return true;
        for (int i = 0; i < 4096; i++) {
            int li = lw == null ? 0 : PackedPalette.cell(lw, lb, i);
            int ri = rw == null ? 0 : PackedPalette.cell(rw, rb, i);
            if (li >= left.size() || ri >= right.size() || !left.get(li).equals(right.get(ri)))
                return false;
        }
        return true;
    }

    CompoundValue get(int y) {
        return sections.get(y);
    }
    BiomePalette palette(int y) {
        return palettes.get(y);
    }
    List<Integer> changes() {
        return List.copyOf(changes);
    }

    boolean plainAir(int y) {
        return get(y) != null && pureAir(get(y)) && palette(y).names().equals(List.of(PLAINS));
    }

    boolean needsRepair() {
        for (int y = 0; y < HEIGHT; y++)
            if (get(y) == null || plainAir(y))
                return true;
        return false;
    }

    private static void requireLights(CompoundValue section) {
        for (String name : List.of("SkyLight", "BlockLight")) {
            if (section.values().containsKey(name))
                check(section.values().get(name) instanceof NbtValue.ByteArrayValue a
                                && a.value().length == 2048,
                        "invalid section light array");
        }
    }

    private void change(int y, CompoundValue section) {
        var p = AnvilBiomes.read(section, "biomes", this.version);
        check(NETHER.containsAll(p.names()), "unconfirmed Nether biome");
        sections.put(y, section);
        palettes.put(y, p);
        changes.add(y);
    }

    /** An omitted section must correspond to pure air. An explicit plains grid can be a resave
     * artifact, but its blocks still have to match before any registry labels can be learned. */
    void requireSameTerrain(ReplaySections other) {
        check(version == other.version, "recovery requires matching chunk DataVersions");
        for (int y = 0; y < HEIGHT; y++) {
            var left = get(y);
            var right = other.get(y);
            if (left != null && right != null)
                check(sameBlocks(left, right), "block data differs");
            else
                check((left == null || pureAir(left)) && (right == null || pureAir(right)),
                        "missing non-air terrain");
        }
    }

    void requireConsistent(ReplaySections other) {
        requireSameTerrain(other);
        for (int y = 0; y < HEIGHT; y++)
            if (get(y) != null && other.get(y) != null && !plainAir(y) && !other.plainAir(y))
                checkSameSamples(palette(y), other.palette(y));
    }

    void recover(ReplaySections reference) {
        requireConsistent(reference);
        check(cells == 64 || palettes.size() == HEIGHT, "incomplete block-biome terrain");
        for (int y = 0; y < HEIGHT; y++) {
            var same = reference.get(y);
            check(same != null, "incomplete evidence");
            if (get(y) == null) {
                check(Set.of("Y", "block_states", "biomes", "SkyLight", "BlockLight")
                                .containsAll(same.values().keySet()),
                        "unknown fields in recovered air section");
                change(y, same);
                continue;
            }
            if (plainAir(y) && !reference.plainAir(y)) {
                var updated = new LinkedHashMap<>(get(y).values());
                updated.put("biomes", same.values().get("biomes"));
                for (String field : List.of("SkyLight", "BlockLight")) {
                    if (same.values().containsKey(field))
                        updated.putIfAbsent(field, same.values().get(field));
                }
                change(y, NbtValue.compound(updated));
            } else if (!plainAir(y) && reference.plainAir(y)) {
                throw new IllegalArgumentException("missing retained biome evidence");
            }
        }
    }

    static void checkSameSamples(BiomePalette a, BiomePalette b) {
        check(a.sameSamples(b), "retained biome samples differ");
    }

    String infer() {
        check(cells == 64 || palettes.size() == HEIGHT, "incomplete block-biome terrain");
        int side = cells == 64 ? 4 : 16;
        int face = side * side;
        BiomePalette lower = null;
        for (int y = 0; y < HEIGHT; y++) {
            if (get(y) == null) {
                lower = null;
            } else if (!plainAir(y)) {
                lower = NETHER.containsAll(palette(y).names()) ? palette(y) : null;
            } else if (lower != null) {
                var samples = new ArrayList<String>(cells);
                for (int i = 0; i < cells; i++) samples.add(lower.nameAt(cells - face + i % face));
                var updated = new LinkedHashMap<>(get(y).values());
                updated.put("biomes", AnvilBiomes.encode(BiomePalette.pack(samples)));
                change(y, NbtValue.compound(updated));
            }
        }
        return "estimate only, extended the nearest trusted lower " + side + "x" + side + " face";
    }

    void checkOccupants() {
        for (String key : List.of("block_entities", "block_ticks", "fluid_ticks")) {
            if (!root.values().containsKey(key))
                continue;
            for (var value : list(root, key)) {
                var y = compound(value).values().get("y");
                check(y instanceof NbtValue.IntValue height && !changes.contains(height.value() >> 4),
                        "block entity or scheduled tick conflicts with air section");
            }
        }
    }

    CompoundValue materialize() {
        var fields = new LinkedHashMap<>(root.values());
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, new ArrayList<>(sections.values())));
        return NbtValue.compound(fields);
    }
}
