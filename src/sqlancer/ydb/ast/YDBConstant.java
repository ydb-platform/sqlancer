package sqlancer.ydb.ast;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

import sqlancer.ydb.YDBSchema.YDBDataType;

/**
 * A literal. YQL is strictly typed, so every literal is written in a form whose type is exactly the column type (forms
 * checked on YDB): <code>5</code> or <code>Int32("-5")</code> for Int32, <code>5l</code> or <code>Int64("-5")</code>
 * for Int64, <code>5ul</code> for Uint64, <code>Double("1.5")</code>, <code>"text"u</code> for Utf8,
 * <code>true</code>/<code>false</code>, <code>Timestamp("1970-01-01T00:00:00.000000Z")</code>, and <code>NULL</code>.
 */
public final class YDBConstant implements YDBExpression {

    // core/yql/reference/types/primitive.md; both bounds were written and read back on YDB
    public static final long MAX_TIMESTAMP_MICROS = 4291747199999999L;

    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(java.time.ZoneOffset.UTC);

    private final String text;
    private final YDBDataType type;

    private YDBConstant(String text, YDBDataType type) {
        this.text = text;
        this.type = type;
    }

    /**
     * The type of the literal.
     *
     * @return the type, or null for NULL
     */
    public YDBDataType getType() {
        return type;
    }

    public boolean isNull() {
        return type == null;
    }

    @Override
    public String toString() {
        return text;
    }

    public static YDBConstant createNull() {
        return new YDBConstant("NULL", null);
    }

    public static YDBConstant createInt32(int value) {
        return new YDBConstant(value >= 0 ? Integer.toString(value) : "Int32(\"" + value + "\")", YDBDataType.INT32);
    }

    public static YDBConstant createInt64(long value) {
        return new YDBConstant(value >= 0 ? value + "l" : "Int64(\"" + value + "\")", YDBDataType.INT64);
    }

    // the value is read as unsigned: -1 is 18446744073709551615
    public static YDBConstant createUint64(long value) {
        return new YDBConstant(Long.toUnsignedString(value) + "ul", YDBDataType.UINT64);
    }

    public static YDBConstant createDouble(double value) {
        String repr;
        if (Double.isNaN(value)) {
            repr = "nan";
        } else if (Double.isInfinite(value)) {
            repr = value > 0 ? "inf" : "-inf";
        } else {
            repr = Double.toString(value);
        }
        return new YDBConstant("Double(\"" + repr + "\")", YDBDataType.DOUBLE);
    }

    public static YDBConstant createUtf8(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20 || c == 0x7f || Character.isSurrogate(c)) {
                // control characters and lone surrogates are dropped: the string stays valid UTF-8 and readable in the
                // logs
                continue;
            } else {
                sb.append(c);
            }
        }
        sb.append("\"u");
        return new YDBConstant(sb.toString(), YDBDataType.UTF8);
    }

    public static YDBConstant createBool(boolean value) {
        return new YDBConstant(value ? "true" : "false", YDBDataType.BOOL);
    }

    public static YDBConstant createTimestamp(long micros) {
        if (micros < 0 || micros > MAX_TIMESTAMP_MICROS) {
            throw new IllegalArgumentException("Timestamp out of range: " + micros);
        }
        Instant instant = Instant.EPOCH.plus(micros, ChronoUnit.MICROS);
        return new YDBConstant("Timestamp(\"" + TIMESTAMP_FORMAT.format(instant) + "\")", YDBDataType.TIMESTAMP);
    }

}
