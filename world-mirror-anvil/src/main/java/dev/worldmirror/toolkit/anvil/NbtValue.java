package dev.worldmirror.toolkit.anvil;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small immutable NBT AST used as an isolation layer around external NBT libraries. */
public sealed interface NbtValue permits NbtValue.ByteValue, NbtValue.ShortValue, NbtValue.IntValue,
        NbtValue.LongValue, NbtValue.FloatValue, NbtValue.DoubleValue, NbtValue.StringValue,
        NbtValue.ByteArrayValue, NbtValue.IntArrayValue, NbtValue.LongArrayValue, NbtValue.ListValue,
        NbtValue.CompoundValue {
    NbtTagId tagId();

    /** Retains numeric and array tag types for the shared Format codecs and digests. */
    default Object portable() {
        return switch (this) {
            case ByteValue tag -> tag.value();
            case ShortValue tag -> tag.value();
            case IntValue tag -> tag.value();
            case LongValue tag -> tag.value();
            case FloatValue tag -> tag.value();
            case DoubleValue tag -> tag.value();
            case StringValue tag -> tag.value();
            case ByteArrayValue tag -> tag.value();
            case IntArrayValue tag -> tag.value();
            case LongArrayValue tag -> tag.value();
            case ListValue tag -> tag.values().stream().map(NbtValue::portable).toList();
            case CompoundValue tag -> tag.portableFields();
        };
    }

    /** Converts a shared codec's receipt fields, without rebuilding the surrounding native chunk. */
    static NbtValue fromPortable(Object value) {
        return switch (value) {
            case Byte number -> new ByteValue(number);
            case Short number -> new ShortValue(number);
            case Integer number -> new IntValue(number);
            case Long number -> new LongValue(number);
            case Float number -> new FloatValue(number);
            case Double number -> new DoubleValue(number);
            case String text -> new StringValue(text);
            case byte[] array -> new ByteArrayValue(array);
            case int[] array -> new IntArrayValue(array);
            case long[] array -> new LongArrayValue(array);
            case Map<?, ?> map -> {
                Map<String, NbtValue> fields = new LinkedHashMap<>();
                map.forEach((key, nested) -> fields.put((String) key, fromPortable(nested)));
                yield compound(fields);
            }
            case List<?> list -> {
                var tags = list.stream().map(NbtValue::fromPortable).toList();
                NbtTagId type = tags.isEmpty() ? NbtTagId.END : tags.getFirst().tagId();
                if (tags.stream().anyMatch(tag -> tag.tagId() != type))
                    throw new IllegalArgumentException("Mixed native NBT list types");
                yield list(type, tags);
            }
            default -> throw new IllegalArgumentException("Unsupported portable NBT value: " + value);
        };
    }

    record ByteValue(byte value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.BYTE;
        }
    }
    record ShortValue(short value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.SHORT;
        }
    }
    record IntValue(int value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.INT;
        }
    }
    record LongValue(long value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.LONG;
        }
    }
    record FloatValue(float value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.FLOAT;
        }
    }
    record DoubleValue(double value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.DOUBLE;
        }
    }
    record StringValue(String value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.STRING;
        }
    }
    record ByteArrayValue(byte[] value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.BYTE_ARRAY;
        }
    }
    record IntArrayValue(int[] value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.INT_ARRAY;
        }
    }
    record LongArrayValue(long[] value) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.LONG_ARRAY;
        }
    }
    record ListValue(NbtTagId elementType, List<NbtValue> values) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.LIST;
        }
    }
    record CompoundValue(Map<String, NbtValue> values) implements NbtValue {
        public NbtTagId tagId() {
            return NbtTagId.COMPOUND;
        }

        public Map<String, Object> portableFields() {
            Map<String, Object> fields = new LinkedHashMap<>();
            values.forEach((name, nested) -> fields.put(name, nested.portable()));
            return fields;
        }
    }

    static ByteValue byteValue(boolean value) {
        return new ByteValue((byte) (value ? 1 : 0));
    }
    static ByteValue byteValue(int value) {
        return new ByteValue((byte) value);
    }
    static ShortValue shortValue(int value) {
        return new ShortValue((short) value);
    }
    static IntValue intValue(int value) {
        return new IntValue(value);
    }
    static LongValue longValue(long value) {
        return new LongValue(value);
    }
    static FloatValue floatValue(float value) {
        return new FloatValue(value);
    }
    static DoubleValue doubleValue(double value) {
        return new DoubleValue(value);
    }
    static StringValue stringValue(String value) {
        return new StringValue(value);
    }
    static ByteArrayValue byteArray(byte[] value) {
        return new ByteArrayValue(value);
    }
    static IntArrayValue intArray(int[] value) {
        return new IntArrayValue(value);
    }
    static LongArrayValue longArray(long[] value) {
        return new LongArrayValue(value);
    }
    static ListValue list(NbtTagId elementType, List<NbtValue> values) {
        return new ListValue(elementType, values);
    }
    static CompoundValue compound(Map<String, NbtValue> values) {
        return new CompoundValue(values);
    }
}
