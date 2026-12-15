package sqlancer.ydb.ast;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import sqlancer.ydb.YDBSchema.YDBDataType;

/**
 * A literal. YQL is strictly typed, so every literal is written in a form whose type is exactly the column type (forms
 * checked on YDB): <code>Int8("-5")</code>, <code>5</code> or <code>Int32("-5")</code>, <code>5l</code>,
 * <code>Uint32("5")</code>, <code>5ul</code>, <code>Float("1.5")</code>, <code>Double("1.5")</code>,
 * <code>Decimal("1.5", 22, 9)</code>, <code>"b\xff"s</code>, <code>"text"u</code>, <code>Json('{"a":1}')</code>,
 * <code>JsonDocument('[1]')</code>, <code>Date("1970-01-01")</code>, <code>Datetime("...Z")</code>,
 * <code>Timestamp("...Z")</code>, <code>Interval("-P1DT2H3M4.000005S")</code> and the same for the 64-bit date types,
 * <code>true</code>, and <code>NULL</code> (untyped, for writes) or <code>CAST(NULL AS T)</code> (typed, for
 * expressions).
 *
 * <p>
 * A question mark is never written as is: the JDBC driver treats it as a parameter placeholder even after an escaped
 * quote inside a string literal (observed on YDB: <code>"{\"a?\":1}"</code> reached the database as
 * <code>"{\"a$jp1\":1}"</code>), so string literals write it as <code>\x3F</code>. A double quote is written as
 * <code>\x22</code> for the same reason: the driver does not read <code>\"</code> as an escape, loses track of the
 * string literal and then sends a <code>????</code> outside it unchanged (observed on YDB: <code>"a\""s</code> followed
 * by <code>(x ???? y)</code> gave "extraneous input" at the operator).
 * </p>
 */
public final class YDBConstant implements YDBExpression {

    // core/yql/reference/types/primitive.md; the bounds were read back on YDB
    public static final long MAX_TIMESTAMP_MICROS = 4291747199999999L;
    public static final long MAX_DATE_DAYS = 49672; // 2105-12-31
    public static final long MIN_DATE32_DAYS = -53375809; // -144169-01-01
    public static final long MAX_DATE32_DAYS = 53375807; // 148107-12-31
    public static final long MIN_DATETIME64_SECONDS = MIN_DATE32_DAYS * 86400;
    public static final long MAX_DATETIME64_SECONDS = MAX_DATE32_DAYS * 86400 + 86399;
    public static final long MAX_INTERVAL64_MICROS = 106751617L * 86400 * 1_000_000 - 1; // P106751616DT23H59M59.999999S

    private final String text;
    private final YDBDataType type;
    private final boolean isNull;

    private YDBConstant(String text, YDBDataType type, boolean isNull) {
        this.text = text;
        this.type = type;
        this.isNull = isNull;
    }

    private YDBConstant(String text, YDBDataType type) {
        this(text, type, false);
    }

    /**
     * The type of the literal.
     *
     * @return the type, or null for the untyped NULL
     */
    public YDBDataType getType() {
        return type;
    }

    public boolean isNull() {
        return isNull;
    }

    @Override
    public String toString() {
        return text;
    }

    /**
     * The untyped NULL, for the values of writes into Optional columns.
     *
     * @return NULL
     */
    public static YDBConstant createNull() {
        return new YDBConstant("NULL", null, true);
    }

    /**
     * A NULL of the given type: functions do not accept the untyped NULL ("Failed to find UDF function" for
     * <code>DateTime::GetYear(NULL)</code>), so expressions use <code>CAST(NULL AS T)</code>, an Optional&lt;T&gt;.
     *
     * @param type
     *            the type
     *
     * @return the typed NULL
     */
    public static YDBConstant createNull(YDBDataType type) {
        return new YDBConstant("CAST(NULL AS " + type.getYqlName() + ")", type, true);
    }

    private static YDBConstant typed(YDBDataType type, String value) {
        return new YDBConstant(type.getYqlName() + "(\"" + value + "\")", type);
    }

    public static YDBConstant createInt8(byte value) {
        return typed(YDBDataType.INT8, Byte.toString(value));
    }

    public static YDBConstant createInt16(int value) {
        return typed(YDBDataType.INT16, Integer.toString((short) value));
    }

    public static YDBConstant createInt32(int value) {
        return new YDBConstant(value >= 0 ? Integer.toString(value) : "Int32(\"" + value + "\")", YDBDataType.INT32);
    }

    public static YDBConstant createInt64(long value) {
        return new YDBConstant(value >= 0 ? value + "l" : "Int64(\"" + value + "\")", YDBDataType.INT64);
    }

    public static YDBConstant createUint8(int value) {
        return typed(YDBDataType.UINT8, Integer.toString(value & 0xff));
    }

    public static YDBConstant createUint16(int value) {
        return typed(YDBDataType.UINT16, Integer.toString(value & 0xffff));
    }

    public static YDBConstant createUint32(long value) {
        return typed(YDBDataType.UINT32, Long.toString(value & 0xffffffffL));
    }

    // the value is read as unsigned: -1 is 18446744073709551615
    public static YDBConstant createUint64(long value) {
        return new YDBConstant(Long.toUnsignedString(value) + "ul", YDBDataType.UINT64);
    }

    private static String floatingRepresentation(double value, String finite) {
        if (Double.isNaN(value)) {
            return "nan";
        } else if (Double.isInfinite(value)) {
            return value > 0 ? "inf" : "-inf";
        } else {
            return finite;
        }
    }

    public static YDBConstant createFloat(float value) {
        return typed(YDBDataType.FLOAT, floatingRepresentation(value, Float.toString(value)));
    }

    public static YDBConstant createDouble(double value) {
        return typed(YDBDataType.DOUBLE, floatingRepresentation(value, Double.toString(value)));
    }

    /**
     * A Decimal literal.
     *
     * @param type
     *            DECIMAL_22_9 or DECIMAL_35_10
     * @param value
     *            the value as a decimal string within the precision and scale of the type, e.g. "-12.5"
     *
     * @return the literal
     */
    public static YDBConstant createDecimal(YDBDataType type, String value) {
        return new YDBConstant(
                "Decimal(\"" + value + "\", " + type.getDecimalPrecision() + ", " + type.getDecimalScale() + ")", type);
    }

    public static YDBConstant createString(byte[] value) {
        StringBuilder sb = new StringBuilder("\"");
        for (byte b : value) {
            int c = b & 0xff;
            if (c == '\\') {
                sb.append("\\\\");
            } else if (c < 0x20 || c >= 0x7f || c == '?' || c == '"') {
                sb.append(String.format("\\x%02X", c));
            } else {
                sb.append((char) c);
            }
        }
        sb.append("\"s");
        return new YDBConstant(sb.toString(), YDBDataType.STRING);
    }

    public static YDBConstant createString(String value) {
        return createString(value.getBytes(StandardCharsets.UTF_8));
    }

    public static YDBConstant createUtf8(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\') {
                sb.append("\\\\");
            } else if (c == '?' || c == '"') {
                sb.append(String.format("\\x%02X", (int) c));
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

    /**
     * A Json or JsonDocument literal in single quotes, so that the double quotes of the document need no escaping.
     *
     * @param type
     *            JSON or JSON_DOCUMENT
     * @param document
     *            a valid JSON document without single quotes, backslashes and question marks
     *
     * @return the literal
     */
    public static YDBConstant createJson(YDBDataType type, String document) {
        if (document.indexOf('\'') >= 0 || document.indexOf('\\') >= 0 || document.indexOf('?') >= 0) {
            throw new IllegalArgumentException(document);
        }
        return new YDBConstant(type.getYqlName() + "('" + document + "')", type);
    }

    public static YDBConstant createBool(boolean value) {
        return new YDBConstant(value ? "true" : "false", YDBDataType.BOOL);
    }

    // YQL has no year 0: year -1 is the year before 1, which java.time calls year 0
    private static String formatDate(LocalDate date) {
        int year = date.getYear();
        String y = year > 0 ? String.format("%04d", year) : "-" + String.format("%04d", 1 - year);
        return String.format("%s-%02d-%02d", y, date.getMonthValue(), date.getDayOfMonth());
    }

    private static String formatDateTime(long seconds, long micros) {
        LocalDateTime t = LocalDateTime.ofEpochSecond(seconds, 0, ZoneOffset.UTC);
        String s = formatDate(t.toLocalDate())
                + String.format("T%02d:%02d:%02d", t.getHour(), t.getMinute(), t.getSecond());
        return micros < 0 ? s + "Z" : s + String.format(".%06dZ", micros);
    }

    private static void checkRange(long value, long min, long max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(value + " not in [" + min + ", " + max + "]");
        }
    }

    /**
     * A literal of one of the date and time types (not intervals).
     *
     * @param type
     *            DATE, DATETIME, TIMESTAMP, DATE32, DATETIME64 or TIMESTAMP64
     * @param value
     *            days for Date and Date32, seconds for Datetime and Datetime64, microseconds for the timestamps, since
     *            the epoch
     *
     * @return the literal
     */
    public static YDBConstant createDate(YDBDataType type, long value) {
        String text;
        switch (type) {
        case DATE:
            checkRange(value, 0, MAX_DATE_DAYS);
            text = formatDate(LocalDate.ofEpochDay(value));
            break;
        case DATE32:
            checkRange(value, MIN_DATE32_DAYS, MAX_DATE32_DAYS);
            text = formatDate(LocalDate.ofEpochDay(value));
            break;
        case DATETIME:
            checkRange(value, 0, (MAX_DATE_DAYS + 1) * 86400 - 1);
            text = formatDateTime(value, -1);
            break;
        case DATETIME64:
            checkRange(value, MIN_DATETIME64_SECONDS, MAX_DATETIME64_SECONDS);
            text = formatDateTime(value, -1);
            break;
        case TIMESTAMP:
            checkRange(value, 0, MAX_TIMESTAMP_MICROS);
            text = formatDateTime(Math.floorDiv(value, 1_000_000L), Math.floorMod(value, 1_000_000L));
            break;
        case TIMESTAMP64:
            checkRange(value, MIN_DATETIME64_SECONDS * 1_000_000L, MAX_DATETIME64_SECONDS * 1_000_000L + 999_999);
            text = formatDateTime(Math.floorDiv(value, 1_000_000L), Math.floorMod(value, 1_000_000L));
            break;
        default:
            throw new AssertionError(type);
        }
        return typed(type, text);
    }

    /**
     * An Interval or Interval64 literal in the ISO 8601 form <code>[-]PnDTnHnMn.nnnnnnS</code>.
     *
     * @param type
     *            INTERVAL or INTERVAL64
     * @param micros
     *            the value in microseconds
     *
     * @return the literal
     */
    public static YDBConstant createInterval(YDBDataType type, long micros) {
        long max = type == YDBDataType.INTERVAL ? MAX_TIMESTAMP_MICROS : MAX_INTERVAL64_MICROS;
        checkRange(micros, -max, max);
        long abs = Math.abs(micros);
        long days = abs / 86_400_000_000L;
        long rest = abs % 86_400_000_000L;
        String text = String.format("%sP%dDT%dH%dM%d.%06dS", micros < 0 ? "-" : "", days, rest / 3_600_000_000L,
                rest / 60_000_000L % 60, rest / 1_000_000L % 60, rest % 1_000_000L);
        return typed(type, text);
    }

}
