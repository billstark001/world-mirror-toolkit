package dev.worldmirror.toolkit.anvil;

import io.github.billstark001.worldmirror.format.BiomePalette;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Anvil adapter. Use the source chunk's own version, even when the destination is newer. */
final class AnvilBiomes {
    private static final List<String> CONTAINERS = List.of("biomes", "noise_biomes");

    private AnvilBiomes() {}

    static NbtValue status(Map<String, NbtValue> fields) {
        if (!(fields.get("DataVersion") instanceof NbtValue.IntValue version)
                || fields.containsKey("Status") && fields.containsKey("status"))
            return null;
        return fields.get(AnvilVersion.chunk(version.value()).status);
    }

    static void validate(NbtValue.CompoundValue chunk, String dimension) {
        remap(new LinkedHashMap<>(chunk.values()), dimension);
    }

    static void remap(Map<String, NbtValue> fields, String dimension) {
        var tag = fields.get("sections");
        if (tag == null)
            return;
        if (!(tag instanceof NbtValue.ListValue sections))
            throw new IllegalArgumentException("Invalid terrain sections");
        if (!(fields.get("DataVersion") instanceof NbtValue.IntValue version))
            throw new IllegalArgumentException("Unknown biome DataVersion " + fields.get("DataVersion"));
        var updated = new ArrayList<NbtValue>(sections.values().size());
        boolean changed = false;
        for (NbtValue value : sections.values()) {
            if (!(value instanceof NbtValue.CompoundValue section))
                throw new IllegalArgumentException("Invalid terrain section");
            var mapped = section;
            for (String key : CONTAINERS) {
                if (!section.values().containsKey(key))
                    continue;
                try {
                    mapped = remapContainer(mapped, key, version.value(), dimension);
                } catch (IllegalArgumentException invalid) {
                    throw new IllegalArgumentException("Invalid " + key + " in " + dimension + " ("
                                    + fields.get("xPos") + ", " + fields.get("zPos") + ") section Y="
                                    + section.values().get("Y") + " - " + invalid.getMessage(),
                            invalid);
                }
            }
            updated.add(mapped);
            changed |= mapped != section;
        }
        if (changed)
            fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, updated));
    }

    private static NbtValue.CompoundValue remapContainer(
            NbtValue.CompoundValue section, String key, int version, String dimension) {
        var original = read(section, key, version);
        if (dimension == null)
            return section;
        var result = original.forSeededWorld(dimension);
        if (result == original)
            return section;
        var fields = new LinkedHashMap<>(section.values());
        fields.put(key, encode(result));
        return NbtValue.compound(fields);
    }

    static BiomePalette read(NbtValue.CompoundValue section, String key, int version) {
        boolean modern = AnvilVersion.chunk(version).biomeCells == 4096;
        if ((!modern && key.equals("noise_biomes"))
                || !(section.values().get(key) instanceof NbtValue.CompoundValue biomes)
                || !java.util.Set.of("palette", "data").containsAll(biomes.values().keySet())
                || !(biomes.values().get("palette") instanceof NbtValue.ListValue palette))
            throw new IllegalArgumentException("Invalid biome container");
        var names = new ArrayList<String>(palette.values().size());
        for (var value : palette.values()) {
            if (!(value instanceof NbtValue.StringValue name))
                throw new IllegalArgumentException("Invalid biome name");
            names.add(name.value());
        }
        var data = biomes.values().get("data");
        if (data != null && !(data instanceof NbtValue.LongArrayValue))
            throw new IllegalArgumentException("Invalid biome data tag");
        return BiomePalette.read(names, data == null ? null : ((NbtValue.LongArrayValue) data).value(),
                modern && key.equals("biomes") ? 4096 : 64);
    }

    static NbtValue.CompoundValue encode(BiomePalette palette) {
        var fields = new LinkedHashMap<String, NbtValue>();
        fields.put("palette",
                NbtValue.list(NbtTagId.STRING,
                        palette.names().stream().<NbtValue>map(NbtValue::stringValue).toList()));
        var data = palette.data();
        if (data != null)
            fields.put("data", NbtValue.longArray(data));
        return NbtValue.compound(fields);
    }
}
