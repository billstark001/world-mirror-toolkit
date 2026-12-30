package dev.worldmirror.toolkit.core;

import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;

/** On-disk dimension layout of a Minecraft save. */
public enum WorldLayout {
    LEGACY,
    NAMESPACED;
    private static final Pattern VERSION = Pattern.compile("^(\\d+)\\.(\\d+)(?:\\..*)?$");

    public static WorldLayout forVersion(String version) {
        if (version == null)
            return LEGACY;
        var match = VERSION.matcher(version);
        if (match.matches()) {
            int major = Integer.parseInt(match.group(1));
            int minor = Integer.parseInt(match.group(2));
            if (major > 26 || major == 26 && minor >= 1)
                return NAMESPACED;
        }
        return LEGACY;
    }

    public static WorldLayout parse(String value, String version) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "auto" -> forVersion(version);
            case "legacy" -> LEGACY;
            case "namespaced" -> NAMESPACED;
            default ->
                throw new IllegalArgumentException(
                        "unknown layout " + value + "; use auto, legacy, or namespaced");
        };
    }

    public Path dimensionPath(Path worldRoot, DimensionKey dimension) {
        if (this == LEGACY) {
            String subdir = dimension.saveSubdirectory();
            return ".".equals(subdir) ? worldRoot : worldRoot.resolve(subdir);
        }
        return worldRoot.resolve("dimensions").resolve(dimension.value().replace(':', '/'));
    }
}
