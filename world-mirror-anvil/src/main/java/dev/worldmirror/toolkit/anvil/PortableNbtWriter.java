package dev.worldmirror.toolkit.anvil;

import dev.worldmirror.toolkit.core.ParseException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Map;

/** Writes the named compound root and modified UTF-8 strings required by native Java Edition saves. */
public final class PortableNbtWriter {
    public byte[] writeDiskRoot(NbtValue.CompoundValue root) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(baos);
            out.writeByte(NbtTagId.COMPOUND.id());
            out.writeUTF("");
            writePayload(out, root);
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new ParseException("failed to serialize NBT", ex);
        }
    }

    private void writeNamed(DataOutputStream out, String name, NbtValue value) throws IOException {
        out.writeByte(value.tagId().id());
        out.writeUTF(name);
        writePayload(out, value);
    }

    private void writePayload(DataOutputStream out, NbtValue value) throws IOException {
        switch (value) {
            case NbtValue.ByteValue v -> out.writeByte(v.value());
            case NbtValue.ShortValue v -> out.writeShort(v.value());
            case NbtValue.IntValue v -> out.writeInt(v.value());
            case NbtValue.LongValue v -> out.writeLong(v.value());
            case NbtValue.FloatValue v -> out.writeFloat(v.value());
            case NbtValue.DoubleValue v -> out.writeDouble(v.value());
            case NbtValue.StringValue v -> out.writeUTF(v.value());
            case NbtValue.ByteArrayValue v -> {
                out.writeInt(v.value().length);
                out.write(v.value());
            }
            case NbtValue.IntArrayValue v -> {
                out.writeInt(v.value().length);
                for (int item : v.value()) {
                    out.writeInt(item);
                }
            }
            case NbtValue.LongArrayValue v -> {
                out.writeInt(v.value().length);
                for (long item : v.value()) {
                    out.writeLong(item);
                }
            }
            case NbtValue.ListValue v -> {
                out.writeByte(v.elementType().id());
                out.writeInt(v.values().size());
                for (NbtValue item : v.values()) {
                    if (item.tagId() != v.elementType()) {
                        throw new ParseException("NBT list element type mismatch: expected " + v.elementType()
                                + ", got " + item.tagId());
                    }
                    writePayload(out, item);
                }
            }
            case NbtValue.CompoundValue v -> {
                for (Map.Entry<String, NbtValue> entry : v.values().entrySet()) {
                    writeNamed(out, entry.getKey(), entry.getValue());
                }
                out.writeByte(NbtTagId.END.id());
            }
        }
    }
}
