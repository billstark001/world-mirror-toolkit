package dev.worldmirror.toolkit.anvil;

import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkDigests;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Verifies retained seed provenance before a timestamp replacement. */
final class SeedTerrainEvidence {
    private SeedTerrainEvidence() {}

    static boolean hasReceipt(NbtValue.CompoundValue chunk) {
        if (chunk == null)
            return false;
        var attachments = chunk.values().get(MirrorFormat.ATTACHMENTS);
        return attachments instanceof NbtValue.CompoundValue fields
                && fields.values().containsKey(SeedTerrainDigest.ATTACHMENT);
    }

    static boolean canBlendReplay(NbtValue.CompoundValue chunk) {
        var status = chunk.values().get("Status");
        var metadata = chunk.values().get(MirrorFormat.ATTACHMENTS);
        return (NbtValue.stringValue("full").equals(status)
                       || NbtValue.stringValue("minecraft:full").equals(status))
                && (!chunk.values().containsKey(SeedTerrainDigest.BLENDING_DATA)
                        || metadata instanceof NbtValue.CompoundValue attachments
                                && attachments.values().containsKey(SeedTerrainDigest.BLENDING_ATTACHMENT));
    }

    static boolean ownsBlend(NbtValue.CompoundValue chunk, String epoch) {
        return chunk != null && epoch != null
                && chunk.values().get(MirrorFormat.ATTACHMENTS) instanceof NbtValue.CompoundValue attachments
                && NbtValue.stringValue(epoch).equals(
                        attachments.values().get(SeedTerrainDigest.BLENDING_ATTACHMENT));
    }

    static NbtValue.CompoundValue prepareReplay(
            NbtValue.CompoundValue chunk, ChunkImportPlanner.Decision decision) {
        var fields = captureFields(chunk);
        if (decision.seeded())
            SeededBiomePalette.remap(fields, decision.update().dimension());
        String blendEpoch = decision.blendEpoch();
        if (blendEpoch != null) {
            var values = attachments(fields);
            values.put(SeedTerrainDigest.BLENDING_ATTACHMENT, NbtValue.stringValue(blendEpoch));
            fields.put(MirrorFormat.ATTACHMENTS, NbtValue.compound(values));
            fields.put(SeedTerrainDigest.BLENDING_DATA,
                    NbtValue.compound(Map.of("min_section",
                            NbtValue.intValue(SeedTerrainDigest.BLENDING_MIN_SECTION), "max_section",
                            NbtValue.intValue(SeedTerrainDigest.BLENDING_MAX_SECTION))));
        }
        return ChunkCaptureEvidence.write(NbtValue.compound(fields), decision);
    }

    private static Map<String, NbtValue> captureFields(NbtValue.CompoundValue chunk) {
        var fields = new LinkedHashMap<>(chunk.values());
        var values = attachments(fields);
        // Replay installs captured terrain. Ownership markers from the input world do not carry over.
        values.remove(SeedTerrainDigest.ATTACHMENT);
        values.remove(CaptureReceipt.ATTACHMENT);
        if (values.remove(SeedTerrainDigest.BLENDING_ATTACHMENT) != null)
            fields.remove(SeedTerrainDigest.BLENDING_DATA);
        if (values.isEmpty())
            fields.remove(MirrorFormat.ATTACHMENTS);
        else
            fields.put(MirrorFormat.ATTACHMENTS, NbtValue.compound(values));
        return fields;
    }

    private static Map<String, NbtValue> attachments(Map<String, NbtValue> fields) {
        var tag = fields.get(MirrorFormat.ATTACHMENTS);
        if (tag instanceof NbtValue.CompoundValue compound)
            return new LinkedHashMap<>(compound.values());
        if (tag != null)
            throw new IllegalArgumentException("Invalid replay chunk Fabric attachment data");
        return new LinkedHashMap<>();
    }

    static boolean sameReplayContent(
            NbtValue.CompoundValue chunk, NbtValue.CompoundValue expected, String seededDimension) {
        var expectedFields = captureFields(expected);
        if (seededDimension != null)
            SeededBiomePalette.remap(expectedFields, seededDimension);
        return ChunkDigests.payloadDigest(NbtValue.compound(captureFields(chunk)).portableFields())
                .equals(ChunkDigests.payloadDigest(NbtValue.compound(expectedFields).portableFields()));
    }

    static boolean isUnmodified(NbtValue.CompoundValue chunk) {
        if (!hasReceipt(chunk))
            return false;
        var attachments = (NbtValue.CompoundValue) chunk.values().get(MirrorFormat.ATTACHMENTS);
        if (!(attachments.values().get(SeedTerrainDigest.ATTACHMENT)
                            instanceof NbtValue.CompoundValue receipt)
                || !NbtValue.intValue(SeedTerrainDigest.SEED_SCHEMA_VERSION)
                        .equals(receipt.values().get(SeedTerrainDigest.SEED_SCHEMA))
                || !NbtValue.byteValue(false).equals(receipt.values().get(SeedTerrainDigest.SEED_EDITED))
                || !(receipt.values().get(SeedTerrainDigest.EPOCH) instanceof NbtValue.StringValue epoch)
                || !(receipt.values().get(SeedTerrainDigest.DATA_VERSION)
                                instanceof NbtValue.IntValue version)
                || !(receipt.values().get(SeedTerrainDigest.BASELINE)
                                instanceof NbtValue.StringValue baseline)
                || !(chunk.values().get("DataVersion") instanceof NbtValue.IntValue storedVersion)
                || version.value() <= 0 || version.value() != storedVersion.value()) {
            return false;
        }
        try {
            if (!UUID.fromString(epoch.value()).toString().equals(epoch.value()))
                return false;
            Map<String, Object> terrain = new LinkedHashMap<>();
            for (String field : new String[] {"sections", "block_entities"}) {
                if (chunk.values().containsKey(field))
                    terrain.put(field, chunk.values().get(field).portable());
            }
            return SeedTerrainDigest.digest(terrain).equals(baseline.value());
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }
}
