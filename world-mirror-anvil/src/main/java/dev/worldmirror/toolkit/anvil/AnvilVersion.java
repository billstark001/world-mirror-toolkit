package dev.worldmirror.toolkit.anvil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Verified disk codecs. A save can still contain chunks from an older supported release. */
enum AnvilVersion {
    MC_26_1_2("26.1.2", 4790, BlockStateFormat.BEFORE_26_3, 64, "Status"),
    MC_26_2("26.2", 4903, BlockStateFormat.BEFORE_26_3, 64, "Status"),
    MC_26_3("26.3", 5023, BlockStateFormat.FROM_26_3, 64, "Status"),
    MC_26_4("26.4", 5136, BlockStateFormat.FROM_26_3, 4096, "status"),
    MC_26_4_1("26.4.1", 5141, BlockStateFormat.FROM_26_3, 4096, "status");

    private static final Map<Integer, AnvilVersion> VERSIONS =
            Stream.of(values()).collect(Collectors.toUnmodifiableMap(v -> v.dataVersion, v -> v));

    final String release;
    final int dataVersion;
    final BlockStateFormat blocks;
    final int biomeCells;
    final String status;

    AnvilVersion(String release, int dataVersion, BlockStateFormat blocks, int biomeCells, String status) {
        this.release = release;
        this.dataVersion = dataVersion;
        this.blocks = blocks;
        this.biomeCells = biomeCells;
        this.status = status;
    }

    static AnvilVersion chunk(int version) {
        var result = VERSIONS.get(version);
        if (result == null)
            throw new IllegalArgumentException("Unsupported replay terrain DataVersion " + version);
        return result;
    }

    static WorldSaveVersion readSave(Path root) throws IOException {
        var save = WorldSaveVersion.read(root);
        var format = VERSIONS.get(save.dataVersion());
        if (format == null || !format.release.equals(save.minecraftVersion()))
            throw new IOException("Unsupported terrain version " + save + " in " + root);
        return save;
    }
}
