package dev.worldmirror.toolkit.anvil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

/** Version declared by a Minecraft level.dat, independent of World Mirror metadata. */
public record WorldSaveVersion(String minecraftVersion, int dataVersion) {
    private static final int MAX_WORLD_NBT_BYTES = 128 * 1024 * 1024;

    public static WorldSaveVersion read(Path root) throws IOException {
        Path file = root.resolve("level.dat");
        ImportSavePaths.requirePlainFile(file);
        try (var raw = Files.newInputStream(file); var in = new GZIPInputStream(raw)) {
            NbtValue.CompoundValue nbt = new PortableNbtParser().parseDiskRoot(in, MAX_WORLD_NBT_BYTES);
            if (!(nbt.values().get("Data") instanceof NbtValue.CompoundValue data)) {
                throw new IOException("level.dat has no Data compound: " + file);
            }
            if (!(data.values().get("DataVersion") instanceof NbtValue.IntValue dataVersion)) {
                throw new IOException("level.dat has no DataVersion: " + file);
            }
            if (dataVersion.value() <= 0
                    || !(data.values().get("Version") instanceof NbtValue.CompoundValue versionTag)
                    || !(versionTag.values().get("Name") instanceof NbtValue.StringValue name)
                    || name.value().isBlank())
                throw new IOException("level.dat has no usable game version: " + file);
            if (versionTag.values().containsKey("Id") && !dataVersion.equals(versionTag.values().get("Id")))
                throw new IOException("level.dat Version.Id disagrees with DataVersion: " + file);
            return new WorldSaveVersion(name.value(), dataVersion.value());
        } catch (RuntimeException invalid) {
            throw new IOException("invalid level.dat: " + file, invalid);
        }
    }
}
