package dev.worldmirror.toolkit.core;

import java.util.Objects;
import java.util.regex.Pattern;

/** Namespaced Minecraft dimension key such as {@code minecraft:overworld}. */
public record DimensionKey(String value) {
    // Both layouts use the key as a relative directory. A trailing dot aliases another name on Windows.
    private static final Pattern COMPONENT = Pattern.compile("[a-z0-9_.-]*[a-z0-9_-]");
    public static final DimensionKey OVERWORLD = new DimensionKey("minecraft:overworld");
    public static final DimensionKey NETHER = new DimensionKey("minecraft:the_nether");
    public static final DimensionKey END = new DimensionKey("minecraft:the_end");

    public DimensionKey {
        Objects.requireNonNull(value, "value");
        String[] names = value.split(":", -1);
        if (names.length != 2 || !COMPONENT.matcher(names[0]).matches())
            throw new IllegalArgumentException("Invalid dimension key: " + value);
        for (String part : names[1].split("/", -1))
            if (!COMPONENT.matcher(part).matches())
                throw new IllegalArgumentException("Invalid dimension path: " + value);
    }

    /** Directory suffix used by vanilla save layout. */
    public String saveSubdirectory() {
        return switch (value) {
            case "minecraft:overworld" -> ".";
            case "minecraft:the_nether" -> "DIM-1";
            case "minecraft:the_end" -> "DIM1";
            default -> "dimensions/" + value.replace(':', '/');
        };
    }
}
