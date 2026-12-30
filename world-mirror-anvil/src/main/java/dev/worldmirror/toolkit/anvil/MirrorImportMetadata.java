package dev.worldmirror.toolkit.anvil;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.WorldLineage;
import io.github.billstark001.worldmirror.legacy.LegacyMirrorMetadata;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Validates the graph-backed destination identity and advances its capture-time floor. */
record MirrorImportMetadata(ObjectNode document, Identity identity, long lastSyncTime) {
    record Identity(String sourceId, String nodeId, String parentNodeId, String kind, String role) {}

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_METADATA_BYTES = 16 * 1024 * 1024;

    static MirrorImportMetadata read(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("mirror metadata is missing or is not a regular file: " + file);
        }
        byte[] bytes;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MAX_METADATA_BYTES + 1);
        }
        if (bytes.length > MAX_METADATA_BYTES)
            throw new IOException("mirror metadata exceeds size limit: " + file);
        if (!(JSON.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                            .readTree(bytes)
                            instanceof ObjectNode value)
                || !MirrorFormat.FORMAT.equals(value.path("format").textValue())) {
            throw new IOException("unsupported mirror metadata format/schema in " + file);
        }
        var schema = value.path("metadataSchema");
        if (LegacyMirrorMetadata.requiresMigration(schema)) {
            throw new IOException("upgrade the mirror metadata in World Mirror before importing: " + file);
        }
        if (!schema.isIntegralNumber() || !schema.canConvertToInt()
                || schema.intValue() != MirrorFormat.METADATA_SCHEMA) {
            throw new IOException("unsupported mirror metadata format/schema in " + file);
        }
        String sourceId = textField(value, "sourceId");
        if (sourceId == null)
            throw new IOException("mirror metadata lacks sourceId: " + file);
        var sync = value.path("lastSyncTime");
        if (!sync.isIntegralNumber() || !sync.canConvertToLong() || sync.longValue() < 0) {
            throw new IOException("invalid mirror lastSyncTime: " + file);
        }
        String nodeId = textField(value, "nodeId");
        String parent = textField(value, "parentNodeId");
        String kind = textField(value, "kind");
        String role = textField(value, "role");
        boolean validParent = value.path("parentNodeId").isMissingNode()
                || value.path("parentNodeId").isNull() || WorldLineage.kindOfId(parent) != null;
        var nodeKind = WorldLineage.kindOfId(nodeId);
        boolean mirror = "MIRROR".equals(kind) && nodeKind == WorldLineage.Kind.MIRROR && validParent
                && ("SYNC".equals(role) || "SNAPSHOT".equals(role));
        boolean snapshot = "SNAPSHOT".equals(kind) && nodeKind == WorldLineage.Kind.SNAPSHOT
                && "SNAPSHOT".equals(role) && validParent;
        if (!mirror && !snapshot)
            throw new IOException("invalid mirror graph identity: " + file);
        requireGeneration(value.path("generation"), file);
        return new MirrorImportMetadata(
                value, new Identity(sourceId, nodeId, parent, kind, role), sync.longValue());
    }

    private static void requireGeneration(JsonNode generation, Path file) throws IOException {
        try {
            int revision = number(generation, "revision");
            if (revision != MirrorFormat.WORLDGEN_SCHEMA)
                throw new IllegalArgumentException("Unsupported generation revision " + revision);
            var epoch = optionalText(generation, "seedEpoch");
            var blend = generation.path("blendTerrain");
            if (!blend.isMissingNode() && !blend.isBoolean())
                throw new IllegalArgumentException("Invalid blendTerrain");
            int version = number(generation, "dataVersion");
            if (version > AnvilVersion.MC_26_4_1.dataVersion)
                throw new IllegalArgumentException("Newer generation DataVersion " + version);
            MirrorFormat.validateGeneration(generation.path("mode").textValue(), revision,
                    number(generation, "assetRevision"), version, number(generation, "cleanupRevision"),
                    optionalText(generation, "preset"), optionalText(generation, "settingsDigest"),
                    epoch == null ? null : MirrorFormat.parseSeedEpoch(epoch), blend.booleanValue());
        } catch (IllegalArgumentException invalid) {
            throw new IOException(
                    "Invalid mirror generation in " + file + ": " + invalid.getMessage(), invalid);
        }
    }

    private static int number(JsonNode generation, String key) {
        var value = generation.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt())
            throw new IllegalArgumentException("Invalid " + key);
        return value.intValue();
    }

    private static String optionalText(JsonNode generation, String key) {
        var value = generation.path(key);
        if (value.isNull() || value.isMissingNode())
            return null;
        if (!value.isTextual())
            throw new IllegalArgumentException("Invalid " + key);
        return value.textValue();
    }

    private static String textField(ObjectNode document, String name) {
        String value = document.path(name).textValue();
        return value == null || value.isBlank() || value.chars().anyMatch(Character::isISOControl) ? null
                                                                                                   : value;
    }

    boolean seeded() {
        return "SEEDED".equals(document.path("generation").path("mode").textValue());
    }

    String blendEpoch() {
        var generation = document.path("generation");
        return generation.path("blendTerrain").booleanValue() ? generation.path("seedEpoch").textValue()
                                                              : null;
    }

    static void advanceLastSync(Path metadataPath, Identity expected, long newestImported)
            throws IOException {
        MirrorImportMetadata read = read(metadataPath);
        if (!expected.equals(read.identity()))
            throw new IOException("mirror identity changed during import: " + metadataPath);
        ObjectNode metadata = read.document();
        metadata.put("lastSyncTime", Math.max(read.lastSyncTime(), newestImported));
        Path temporary = Files.createTempFile(metadataPath.getParent(), "worldmirror_meta-", ".tmp");
        try {
            JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), metadata);
            try {
                Files.move(temporary, metadataPath, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, metadataPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
