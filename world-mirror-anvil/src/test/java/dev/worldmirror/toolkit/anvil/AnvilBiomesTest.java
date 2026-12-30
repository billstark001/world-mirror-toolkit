package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.core.IsolatedOutput;
import io.github.billstark001.worldmirror.format.BiomePalette;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AnvilBiomesTest {
    @Test
    void remapAndPreviewUseBothGridsAndTheSourceVersion() {
        var names =
                List.of("worldmirror:mirror_nether", "minecraft:nether_wastes", "minecraft:warped_forest");
        long[] words = new long[128];
        words[127] = Long.MIN_VALUE;
        var input = NbtValue.compound(Map.of("Y", NbtValue.byteValue(4), "biomes",
                AnvilBiomes.encode(BiomePalette.read(names, words, 4096)), "noise_biomes",
                AnvilBiomes.encode(BiomePalette.read(names, new long[] {0, Long.MIN_VALUE}, 64))));
        var fields = new LinkedHashMap<String, NbtValue>();
        fields.put("sections", NbtValue.list(NbtTagId.COMPOUND, List.of(input)));
        fields.put("DataVersion", NbtValue.intValue(5141));
        fields.put("status", NbtValue.stringValue("minecraft:full"));
        AnvilBiomes.validate(NbtValue.compound(fields), "minecraft:the_nether");
        assertTrue(SeedTerrainEvidence.canBlendReplay(NbtValue.compound(fields)));
        AnvilBiomes.remap(fields, "minecraft:the_nether");
        var output =
                (NbtValue.CompoundValue) ((NbtValue.ListValue) fields.get("sections")).values().getFirst();
        for (var key : List.of("biomes", "noise_biomes")) {
            var palette = AnvilBiomes.read(output, key, 5141);
            assertEquals("minecraft:nether_wastes", palette.nameAt(0));
            assertEquals("minecraft:warped_forest", palette.nameAt(key.equals("biomes") ? 4095 : 63));
            assertEquals(2, palette.names().size());
        }
        var before = fields.get("sections");
        AnvilBiomes.remap(fields, "minecraft:the_nether");
        assertSame(before, fields.get("sections"));
        fields.put("DataVersion", NbtValue.intValue(5023));
        assertFalse(SeedTerrainEvidence.canBlendReplay(NbtValue.compound(fields)));
        assertThrows(IllegalArgumentException.class,
                () -> AnvilBiomes.validate(NbtValue.compound(fields), "minecraft:the_nether"));
        fields.put("DataVersion", NbtValue.intValue(9999));
        assertThrows(IllegalArgumentException.class, () -> AnvilBiomes.remap(fields, "minecraft:the_nether"));
    }

    @Test
    void publicationRefusesNestedGameAndEvidenceDirectories(@TempDir Path folder) throws IOException {
        Path nested = Files.createDirectories(folder.resolve("saves/AnotherWorld"));
        assertThrows(IOException.class, () -> IsolatedOutput.requireNew(nested.resolve("repaired")));
        var world = Files.createDirectory(folder.resolve("detached"));
        Files.createFile(world.resolve("level.dat"));
        assertThrows(IOException.class, () -> IsolatedOutput.requireNew(world.resolve("copy")));
        assertThrows(IOException.class, () -> IsolatedOutput.requireNew(folder.resolve("child"), folder));
        assertEquals(
                folder.resolve("isolated"), IsolatedOutput.requireNew(folder.resolve("isolated"), world));
    }

    @Test
    void rejectsAmbiguousCompoundInsteadOfSilentlyDroppingTheFirstValue() {
        byte[] duplicate = {10, 0, 0, 1, 0, 1, 97, 3, 1, 0, 1, 97, 4, 0};
        assertThrows(dev.worldmirror.toolkit.core.ParseException.class,
                () -> new PortableNbtParser().parseDiskRoot(duplicate));
    }

    @Test
    void nativeNbtPreservesSupplementaryCharactersAndNulAcrossRepairs() throws IOException {
        String name = "a" + (char) 0 + "📦";
        var root = NbtValue.compound(Map.of(name, NbtValue.stringValue(name)));
        var payload = new PortableNbtWriter().writeDiskRoot(root);
        try (var input = new DataInputStream(new ByteArrayInputStream(payload))) {
            assertEquals(10, input.readUnsignedByte());
            assertEquals("", input.readUTF());
            assertEquals(8, input.readUnsignedByte());
            assertEquals(name, input.readUTF());
            assertEquals(name, input.readUTF());
        }
        assertEquals(root, new PortableNbtParser().parseDiskRoot(payload));
        byte[] legacy = {10, 0, 0, 8, 0, 1, 97, 0, 4, (byte) 240, (byte) 159, (byte) 147, (byte) 166, 0};
        assertEquals(
                NbtValue.stringValue("📦"), new PortableNbtParser().parseDiskRoot(legacy).values().get("a"));
    }
}
