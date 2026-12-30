package dev.worldmirror.toolkit.anvil;

import io.github.billstark001.worldmirror.format.MirrorFormat;

import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkDigests;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.ChunkUpdate;
import io.github.billstark001.worldmirror.legacy.LegacyCaptureReceipt;
import java.util.LinkedHashMap;
import java.util.Map;

/** Adapts native NBT to the shared capture proof and its explicit legacy reader. */
final class ChunkCaptureEvidence {
    private ChunkCaptureEvidence() {}

    static boolean hasReceipt(NbtValue.CompoundValue chunk) {
        if (chunk == null)
            return false;
        var attachments = chunk.values().get(MirrorFormat.ATTACHMENTS);
        return attachments instanceof NbtValue.CompoundValue fields
                && fields.values().containsKey(CaptureReceipt.ATTACHMENT);
    }

    static String inputDigest(NbtValue.CompoundValue raw) {
        return ChunkDigests.inputDigest(raw.portableFields());
    }

    static String payloadDigest(NbtValue.CompoundValue saved) {
        return ChunkDigests.payloadDigest(saved.portableFields());
    }

    static CaptureReceipt.Scope scope(ChunkImportPlanner.Decision decision) {
        var update = decision.update();
        return new CaptureReceipt.Scope(decision.mirror().nodeId(), decision.mirror().sourceId(),
                update.dimension(), update.coordinate().x(), update.coordinate().z());
    }

    static NbtValue.CompoundValue write(
            NbtValue.CompoundValue prepared, ChunkImportPlanner.Decision decision) {
        var update = decision.update();
        var receipt = new CaptureReceipt(
                scope(decision), update.updateSource(), update.captureTime(), null, input(update), null);
        return seal(prepared, receipt);
    }

    static NbtValue.CompoundValue seal(NbtValue.CompoundValue prepared, CaptureReceipt receipt) {
        Map<String, Object> sealed = CaptureReceipt.write(prepared.portableFields(), receipt);
        var fields = new LinkedHashMap<>(prepared.values());
        var attachments = fields.get(MirrorFormat.ATTACHMENTS);
        Map<String, NbtValue> updated = attachments instanceof NbtValue.CompoundValue compound
                ? new LinkedHashMap<>(compound.values())
                : new LinkedHashMap<>();
        var sealedAttachments = (Map<?, ?>) sealed.get(MirrorFormat.ATTACHMENTS);
        updated.put(CaptureReceipt.ATTACHMENT,
                NbtValue.fromPortable(sealedAttachments.get(CaptureReceipt.ATTACHMENT)));
        fields.put(MirrorFormat.ATTACHMENTS, NbtValue.compound(updated));
        return NbtValue.compound(fields);
    }

    static CaptureReceipt.Input input(ChunkUpdate update) {
        return update.logicalOrigin() == null
                ? null
                : new CaptureReceipt.Input(update.logicalOrigin(), update.updateSource(),
                          update.captureTime(), update.inputDigest());
    }

    static void requireValidReceipt(NbtValue.CompoundValue chunk, CaptureReceipt.Scope scope) {
        if (!hasReceipt(chunk))
            return;
        var portable = chunk.portableFields();
        if (LegacyCaptureReceipt.isLegacy(portable))
            LegacyCaptureReceipt.read(portable, scope.node());
        else
            CaptureReceipt.read(portable, scope);
    }

    static boolean matches(NbtValue.CompoundValue chunk, CaptureReceipt.Scope expectedScope,
            ChunkUpdate update, NbtValue.CompoundValue expectedInput, String seededDimension) {
        if (!hasReceipt(chunk) || SeedTerrainEvidence.hasReceipt(chunk))
            return false;
        var portable = chunk.portableFields();
        if (LegacyCaptureReceipt.isLegacy(portable)) {
            var legacy = LegacyCaptureReceipt.read(portable, expectedScope.node());
            return legacy != null && legacy.source().equals(update.updateSource())
                    && legacy.time() == update.captureTime()
                    && SeedTerrainEvidence.sameReplayContent(chunk, expectedInput, seededDimension);
        }
        var receipt = CaptureReceipt.read(portable, expectedScope);
        return receipt != null && receipt.source().equals(ChunkIndexStore.REPLAY_IMPORT)
                && receipt.time() == update.captureTime()
                && java.util.Objects.equals(receipt.input(), input(update))
                && SeedTerrainEvidence.sameReplayContent(chunk, expectedInput, seededDimension);
    }

    static boolean canRematerializeCurrentInput(
            NbtValue.CompoundValue saved, CaptureReceipt.Scope scope, ChunkIndexStore.ChunkRecord row) {
        if (row == null || !ChunkIndexStore.REPLAY_IMPORT.equals(row.updateSource()) || !hasReceipt(saved))
            return false;
        var portable = saved.portableFields();
        if (LegacyCaptureReceipt.isLegacy(portable))
            return false;
        var receipt = CaptureReceipt.read(portable, scope);
        return receipt != null && receipt.indexRecord(payloadDigest(saved), row.completedAt()).equals(row);
    }

    static ChunkIndexStore.ChunkRecord indexRecord(
            ChunkImportPlanner.Decision decision, NbtValue.CompoundValue saved, Long completedAt) {
        var update = decision.update();
        CaptureReceipt.Input baseline = input(update);
        var previous = decision.previousIndex();
        String digest = payloadDigest(saved);
        Long completion = completedAt == null && previous != null && digest.equals(previous.payloadDigest())
                ? previous.completedAt()
                : completedAt;
        if (hasReceipt(saved)) {
            var portable = saved.portableFields();
            if (LegacyCaptureReceipt.isLegacy(portable)) {
                var receipt = LegacyCaptureReceipt.read(portable, decision.mirror().nodeId());
                if (receipt == null || !receipt.source().equals(update.updateSource())
                        || receipt.time() != update.captureTime())
                    throw new IllegalArgumentException("Legacy capture receipt changed after verification");
                baseline = null;
            } else {
                var receipt = CaptureReceipt.read(portable, scope(decision));
                if (receipt == null || !receipt.source().equals(update.updateSource())
                        || receipt.time() != update.captureTime())
                    throw new IllegalArgumentException("Capture receipt changed after verification");
                return receipt.indexRecord(digest, completion);
            }
        }
        return new ChunkIndexStore.ChunkRecord(update.coordinate().x(), update.coordinate().z(),
                update.captureTime(), update.updateSource(), null, digest, completion,
                baseline == null ? null : baseline.origin(), baseline == null ? null : baseline.source(),
                baseline == null ? null : baseline.time(), baseline == null ? null : baseline.digest());
    }
}
