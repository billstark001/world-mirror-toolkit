package dev.worldmirror.toolkit.dh;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.worldmirror.toolkit.anvil.SaveInspection;
import dev.worldmirror.toolkit.core.MirrorSavePaths;
import dev.worldmirror.toolkit.core.WorldLayout;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Map;
import java.util.UUID;

/** Mirror metadata and native settings are separate evidence. Never expose a player's seed. */
public record Generation(String mode, String preset, String seedEpoch, Integer revision,
        Integer conversionDataVersion, String settingsDigest, String nativeGenerator, String nativeSettings,
        String biomeSource, String biomePreset, String fixedBiome, String problem) {
    private static final ObjectMapper JSON = new ObjectMapper();

    static Generation read(ClosedSave save, String dimension) {
        String mode = "UNKNOWN", preset = null, epoch = null, digest = null;
        Integer revision = null, version = null;
        String problem = null;
        try {
            var meta = MirrorSavePaths.at(save.root).metadata();
            if (Files.exists(meta)) {
                int limit = 16 * 1024 * 1024;
                byte[] data;
                try (var file = Files.newInputStream(meta, LinkOption.NOFOLLOW_LINKS)) {
                    data = file.readNBytes(limit + 1);
                }
                if (data.length > limit)
                    throw new IOException("Oversized metadata");
                var root = JSON.reader()
                                   .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                                   .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                                   .readTree(data);
                if (root == null || !MirrorFormat.FORMAT.equals(root.path("format").textValue())
                        || !root.path("metadataSchema").isInt()
                        || root.path("metadataSchema").intValue() != MirrorFormat.METADATA_SCHEMA)
                    throw new IOException("Unsupported mirror metadata");
                var generation = root.path("generation");
                mode = generation.path("mode").asText("UNKNOWN");
                preset = generation.path("preset").textValue();
                epoch = generation.path("seedEpoch").textValue();
                digest = generation.path("settingsDigest").textValue();
                if (generation.path("dataVersion").isInt())
                    version = generation.path("dataVersion").intValue();
                if (generation.path("revision").isInt())
                    revision = generation.path("revision").intValue();
                if ("SEEDED".equals(mode)
                        && (epoch == null || !epoch.equals(UUID.fromString(epoch).toString())
                                || digest == null || !digest.matches("[0-9a-f]{64}") || version == null))
                    problem = "Incomplete seed conversion metadata";
            }
        } catch (IllegalArgumentException | IOException invalid) {
            problem = "Unreadable mirror generation metadata";
        }
        String type = null, settings = null, source = null, biomePreset = null, fixed = null;
        try {
            Object nativeSettings = save.layout == WorldLayout.NAMESPACED
                    ? SaveInspection
                              .readCompressedNbt(save.root.resolve("data/minecraft/world_gen_settings.dat"))
                              .get("data")
                    : field(SaveInspection.readCompressedNbt(save.root.resolve("level.dat")).get("Data"),
                              "WorldGenSettings");
            Object generator = field(field(field(nativeSettings, "dimensions"), dimension), "generator");
            type = text(field(generator, "type"));
            settings = text(field(generator, "settings"));
            var biomes = field(generator, "biome_source");
            source = text(field(biomes, "type"));
            biomePreset = text(field(biomes, "preset"));
            fixed = text(field(biomes, "biome"));
            if (type == null)
                throw new IOException("Missing native generator");
        } catch (IOException e) {
            problem = (problem == null ? "" : problem + ". ") + "Unreadable native generator";
        }
        return new Generation(mode, preset, epoch, revision, version, digest, type, settings, source,
                biomePreset, fixed, problem);
    }

    boolean normalOverworld(String dimension) {
        return "minecraft:overworld".equals(dimension) && problem == null && mode.equals("SEEDED")
                && "minecraft:normal".equals(preset) && seedEpoch != null && !seedEpoch.isBlank()
                && "minecraft:noise".equals(nativeGenerator) && dimension.equals(nativeSettings)
                && "minecraft:multi_noise".equals(biomeSource) && dimension.equals(biomePreset)
                && fixedBiome == null;
    }

    private static String text(Object value) {
        return value instanceof String str ? str : null;
    }

    private static Object field(Object value, String name) {
        return value instanceof Map < ?, ? > map ? map.get(name) : null;
    }
}
