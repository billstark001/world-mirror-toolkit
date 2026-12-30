package dev.worldmirror.toolkit.anvil;

import java.util.LinkedHashMap;
import java.util.Map;

/** Block-state codecs used by the supported Anvil versions, independent of registry mapping JSON. */
enum BlockStateFormat {
    BEFORE_26_3("Name", "Properties"),
    FROM_26_3("id", "properties");

    private final String id;
    private final String properties;

    BlockStateFormat(String id, String properties) {
        this.id = id;
        this.properties = properties;
    }

    NbtValue.CompoundValue encode(String name, Map<String, String> values) {
        // The compound codec accepts stateless blocks too. A homogeneous list also handles mixed palettes.
        Map<String, NbtValue> out = new LinkedHashMap<>();
        out.put(id, NbtValue.stringValue(name));
        if (!values.isEmpty()) {
            Map<String, NbtValue> fields = new LinkedHashMap<>();
            values.forEach((key, value) -> fields.put(key, NbtValue.stringValue(value)));
            out.put(properties, NbtValue.compound(fields));
        }
        return NbtValue.compound(out);
    }

    /** Unknown shapes must never make a destination eligible for empty-only replacement. */
    String name(NbtValue state) {
        if (this == FROM_26_3 && state instanceof NbtValue.StringValue text)
            return text.value();
        if (!(state instanceof NbtValue.CompoundValue block))
            return null;
        var values = block.values();
        // Native NBT wraps string entries under the empty key in mixed lists.
        if (this == FROM_26_3 && values.size() == 1 && values.get("") instanceof NbtValue.StringValue text)
            return text.value();
        if (!(values.get(id) instanceof NbtValue.StringValue text))
            return null;
        if (values.size() == 1)
            return text.value();
        if (values.size() != 2 || !(values.get(properties) instanceof NbtValue.CompoundValue fields)
                || fields.values().values().stream().anyMatch(
                        value -> !(value instanceof NbtValue.StringValue)))
            return null;
        return text.value();
    }

    static boolean air(String name) {
        return "minecraft:air".equals(name) || "minecraft:cave_air".equals(name)
                || "minecraft:void_air".equals(name);
    }
}
