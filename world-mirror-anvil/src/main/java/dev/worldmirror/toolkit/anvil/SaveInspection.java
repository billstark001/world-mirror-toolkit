package dev.worldmirror.toolkit.anvil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Read-only access to native save evidence without opening a chunk importer. */
public final class SaveInspection {
    private SaveInspection() {}

    /** A playable copy must start from a save without pending World Mirror recovery. */
    public static void requireRecoveredSave(Path root) throws IOException {
        ImportSavePaths.requireRecoveredSave(root);
    }

    /** Validate sector locations and return occupied slots without decoding chunk payloads. */
    public static BitSet occupiedSlots(Path region) throws IOException {
        if (!Files.isRegularFile(region, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected a plain region file: " + region);
        return new RegionFileStore().occupiedSlots(region);
    }

    public static Map<String, Object> readCompressedNbt(Path path) throws IOException {
        try (var file = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
                var input = new GZIPInputStream(file)) {
            return new PortableNbtParser().parseDiskRoot(input, 16 * 1024 * 1024).portableFields();
        } catch (RuntimeException invalid) {
            throw new IOException("invalid saved NBT: " + path, invalid);
        }
    }
}
