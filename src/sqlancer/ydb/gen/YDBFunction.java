package sqlancer.ydb.gen; // NOPMD TooManyStaticImports: the catalog reads better without the type prefix

import static sqlancer.ydb.YDBSchema.YDBDataType.BOOL;
import static sqlancer.ydb.YDBSchema.YDBDataType.DATE;
import static sqlancer.ydb.YDBSchema.YDBDataType.DATE32;
import static sqlancer.ydb.YDBSchema.YDBDataType.DATETIME;
import static sqlancer.ydb.YDBSchema.YDBDataType.DATETIME64;
import static sqlancer.ydb.YDBSchema.YDBDataType.DOUBLE;
import static sqlancer.ydb.YDBSchema.YDBDataType.INT32;
import static sqlancer.ydb.YDBSchema.YDBDataType.INT64;
import static sqlancer.ydb.YDBSchema.YDBDataType.INTERVAL;
import static sqlancer.ydb.YDBSchema.YDBDataType.INTERVAL64;
import static sqlancer.ydb.YDBSchema.YDBDataType.JSON;
import static sqlancer.ydb.YDBSchema.YDBDataType.JSON_DOCUMENT;
import static sqlancer.ydb.YDBSchema.YDBDataType.STRING;
import static sqlancer.ydb.YDBSchema.YDBDataType.TIMESTAMP;
import static sqlancer.ydb.YDBSchema.YDBDataType.TIMESTAMP64;
import static sqlancer.ydb.YDBSchema.YDBDataType.UINT16;
import static sqlancer.ydb.YDBSchema.YDBDataType.UINT32;
import static sqlancer.ydb.YDBSchema.YDBDataType.UINT64;
import static sqlancer.ydb.YDBSchema.YDBDataType.UINT8;
import static sqlancer.ydb.YDBSchema.YDBDataType.UTF8;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import sqlancer.ydb.YDBBugs;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBTypeKind;

/**
 * The catalog of built-in functions and UDFs: one line is one signature (template, result type, argument types).
 * <code>%s</code> in the template is an argument, <code>%p</code> a JsonPath literal chosen by the generator.
 * Signatures and result types were checked on YDB; sources are core/yql/reference/builtins/basic.md, builtins/json.md
 * and udf/list/{string,unicode,math,datetime}.md.
 *
 * <p>
 * Only the first argument may be Optional: a UDF lifts an Optional first argument, but the others must have exactly the
 * declared type ("Mismatch type argument #2, type diff: String!=Optional&lt;String&gt;"), and some built-ins behave the
 * same ("FIND: Failed to convert type: Optional&lt;String&gt; to String"). The generator therefore makes every argument
 * after the first non-Optional. Functions returning TzTimestamp (DateTime::StartOf*) are wrapped into DateTime::Make*:
 * the JDBC driver cannot read Tz types. Non-deterministic functions (Random*, CurrentUtc*) are not here on purpose: the
 * TLP oracle evaluates a predicate three times and expects the same result.
 * </p>
 */
public enum YDBFunction {

    // builtins/basic.md
    LENGTH_STRING("LENGTH(%s)", UINT32, STRING), //
    LEN_UTF8("LEN(%s)", UINT32, UTF8), //
    SUBSTRING("SUBSTRING(%s, %s, %s)", STRING, STRING, UINT32, UINT32), //
    SUBSTRING_FROM("SUBSTRING(%s, %s)", STRING, STRING, UINT32), //
    FIND("FIND(%s, %s)", UINT32, STRING, STRING), //
    RFIND("RFIND(%s, %s)", UINT32, STRING, STRING), //
    FIND_UTF8("FIND(%s, %s)", UINT32, UTF8, UTF8), //
    STARTS_WITH("StartsWith(%s, %s)", BOOL, STRING, STRING), //
    ENDS_WITH("EndsWith(%s, %s)", BOOL, UTF8, UTF8), //
    BYTE_AT("ByteAt(%s, %s)", UINT8, STRING, UINT32), //
    TEST_BIT("TestBit(%s, %s)", BOOL, UINT32, UINT8), //
    SET_BIT("SetBit(%s, %s)", UINT32, UINT32, UINT8), //
    ABS("Abs(%s)",
            t -> t.getKind() == YDBTypeKind.SIGNED || t.getKind() == YDBTypeKind.FLOATING
                    || t.getKind() == YDBTypeKind.DECIMAL || t.getKind() == YDBTypeKind.INTERVAL,
            1), //
    MIN_OF("MIN_OF(%s, %s)", YDBFunction::isMinMaxArgument, 2), //
    MAX_OF("MAX_OF(%s, %s)", YDBFunction::isMinMaxArgument, 2), //
    GREATEST("GREATEST(%s, %s, %s)", YDBFunction::isMinMaxArgument, 3), //
    LEAST("LEAST(%s, %s)", YDBFunction::isMinMaxArgument, 2), //
    // udf/list/string.md
    STRING_CONTAINS("String::Contains(%s, %s)", BOOL, STRING, STRING), //
    STRING_HAS_PREFIX("String::HasPrefix(%s, %s)", BOOL, STRING, STRING), //
    STRING_HAS_SUFFIX("String::HasSuffix(%s, %s)", BOOL, STRING, STRING), //
    STRING_TO_LOWER("String::ToLower(%s)", STRING, STRING), //
    STRING_TO_UPPER("String::ToUpper(%s)", STRING, STRING), //
    STRING_ASCII_TO_LOWER("String::AsciiToLower(%s)", STRING, STRING), //
    STRING_STRIP("String::Strip(%s)", STRING, STRING), //
    STRING_COLLAPSE("String::Collapse(%s)", STRING, STRING), //
    STRING_REVERSE("String::Reverse(%s)", STRING, STRING), //
    STRING_REPLACE_ALL("String::ReplaceAll(%s, %s, %s)", STRING, STRING, STRING, STRING), //
    STRING_HEX_ENCODE("String::HexEncode(%s)", STRING, STRING), //
    STRING_BASE64_ENCODE("String::Base64Encode(%s)", STRING, STRING), //
    STRING_ESCAPE_C("String::EscapeC(%s)", STRING, STRING), //
    STRING_LEFT_PAD("String::LeftPad(%s, %s)", STRING, STRING, UINT64), //
    STRING_RIGHT_PAD("String::RightPad(%s, %s, %s)", STRING, STRING, UINT64, STRING), //
    // udf/list/unicode.md
    UNICODE_GET_LENGTH("Unicode::GetLength(%s)", UINT64, UTF8), //
    UNICODE_TO_UPPER("Unicode::ToUpper(%s)", UTF8, UTF8), //
    UNICODE_TO_LOWER("Unicode::ToLower(%s)", UTF8, UTF8), //
    UNICODE_REVERSE("Unicode::Reverse(%s)", UTF8, UTF8), //
    UNICODE_STRIP("Unicode::Strip(%s)", UTF8, UTF8), //
    UNICODE_NORMALIZE("Unicode::Normalize(%s)", UTF8, UTF8), //
    UNICODE_SUBSTRING("Unicode::Substring(%s, %s, %s)", UTF8, UTF8, UINT64, UINT64), //
    UNICODE_FIND("Unicode::Find(%s, %s)", UINT64, UTF8, UTF8), //
    UNICODE_RFIND("Unicode::RFind(%s, %s)", UINT64, UTF8, UTF8), //
    UNICODE_REPLACE_ALL("Unicode::ReplaceAll(%s, %s, %s)", UTF8, UTF8, UTF8, UTF8), //
    UNICODE_IS_ASCII("Unicode::IsAscii(%s)", BOOL, UTF8), //
    UNICODE_LEVENSTEIN("Unicode::LevensteinDistance(%s, %s)", UINT64, UTF8, UTF8), //
    // udf/list/math.md
    MATH_ABS("Math::Abs(%s)", DOUBLE, DOUBLE), //
    MATH_SQRT("Math::Sqrt(%s)", DOUBLE, DOUBLE), //
    MATH_CBRT("Math::Cbrt(%s)", DOUBLE, DOUBLE), //
    MATH_FLOOR("Math::Floor(%s)", DOUBLE, DOUBLE), //
    MATH_CEIL("Math::Ceil(%s)", DOUBLE, DOUBLE), //
    MATH_ROUND("Math::Round(%s)", DOUBLE, DOUBLE), //
    MATH_ROUND_PRECISION("Math::Round(%s, %s)", DOUBLE, DOUBLE, INT32), //
    MATH_TRUNC("Math::Trunc(%s)", DOUBLE, DOUBLE), //
    MATH_EXP("Math::Exp(%s)", DOUBLE, DOUBLE), //
    MATH_LOG("Math::Log(%s)", DOUBLE, DOUBLE), //
    MATH_LOG2("Math::Log2(%s)", DOUBLE, DOUBLE), //
    MATH_LOG10("Math::Log10(%s)", DOUBLE, DOUBLE), //
    MATH_SIN("Math::Sin(%s)", DOUBLE, DOUBLE), //
    MATH_COS("Math::Cos(%s)", DOUBLE, DOUBLE), //
    MATH_TANH("Math::Tanh(%s)", DOUBLE, DOUBLE), //
    MATH_SIGMOID("Math::Sigmoid(%s)", DOUBLE, DOUBLE), //
    MATH_POW("Math::Pow(%s, %s)", DOUBLE, DOUBLE, DOUBLE), //
    MATH_ATAN2("Math::Atan2(%s, %s)", DOUBLE, DOUBLE, DOUBLE), //
    MATH_HYPOT("Math::Hypot(%s, %s)", DOUBLE, DOUBLE, DOUBLE), //
    MATH_PI("Math::Pi()", DOUBLE), //
    MATH_E("Math::E()", DOUBLE), //
    MATH_IS_FINITE("Math::IsFinite(%s)", BOOL, DOUBLE), //
    MATH_IS_INF("Math::IsInf(%s)", BOOL, DOUBLE), //
    MATH_IS_NAN("Math::IsNaN(%s)", BOOL, DOUBLE), //
    MATH_FUZZY_EQUALS("Math::FuzzyEquals(%s, %s)", BOOL, DOUBLE, DOUBLE), //
    MATH_MOD("Math::Mod(%s, %s)", INT64, INT64, INT64), //
    MATH_REM("Math::Rem(%s, %s)", INT64, INT64, INT64), //
    // udf/list/datetime.md
    DATETIME_GET_YEAR("DateTime::GetYear(%s)", UINT16, TIMESTAMP), //
    DATETIME_GET_YEAR_DATE("DateTime::GetYear(%s)", UINT16, DATE), //
    DATETIME_GET_YEAR_64("DateTime::GetYear(%s)", INT32, TIMESTAMP64), //
    DATETIME_GET_MONTH("DateTime::GetMonth(%s)", UINT8, DATE), //
    DATETIME_GET_MONTH_64("DateTime::GetMonth(%s)", UINT8, DATETIME64), //
    DATETIME_GET_DAY_OF_MONTH("DateTime::GetDayOfMonth(%s)", UINT8, DATETIME), //
    DATETIME_GET_DAY_OF_WEEK("DateTime::GetDayOfWeek(%s)", UINT8, DATE), //
    DATETIME_GET_DAY_OF_YEAR("DateTime::GetDayOfYear(%s)", UINT16, DATE), //
    DATETIME_GET_WEEK_OF_YEAR("DateTime::GetWeekOfYear(%s)", UINT8, DATE32), //
    DATETIME_GET_HOUR("DateTime::GetHour(%s)", UINT8, TIMESTAMP), //
    DATETIME_GET_HOUR_64("DateTime::GetHour(%s)", UINT8, TIMESTAMP64), //
    DATETIME_GET_MINUTE("DateTime::GetMinute(%s)", UINT8, DATETIME), //
    DATETIME_GET_SECOND("DateTime::GetSecond(%s)", UINT8, TIMESTAMP), //
    DATETIME_GET_MICROSECOND("DateTime::GetMicrosecondOfSecond(%s)", UINT32, TIMESTAMP), //
    DATETIME_MAKE_DATE("DateTime::MakeDate(%s)", DATE, TIMESTAMP), //
    DATETIME_MAKE_DATETIME("DateTime::MakeDatetime(%s)", DATETIME, DATE), //
    DATETIME_MAKE_TIMESTAMP("DateTime::MakeTimestamp(%s)", TIMESTAMP, DATETIME), //
    DATETIME_MAKE_DATE32("DateTime::MakeDate32(%s)", DATE32, TIMESTAMP64), //
    DATETIME_MAKE_DATETIME64("DateTime::MakeDatetime64(%s)", DATETIME64, DATE32), //
    DATETIME_MAKE_TIMESTAMP64("DateTime::MakeTimestamp64(%s)", TIMESTAMP64, DATE32), //
    DATETIME_START_OF_DAY("DateTime::MakeTimestamp(DateTime::StartOfDay(%s))", TIMESTAMP, TIMESTAMP), //
    DATETIME_START_OF_WEEK("DateTime::MakeDate(DateTime::StartOfWeek(%s))", DATE, DATE), //
    DATETIME_START_OF_MONTH("DateTime::MakeDatetime(DateTime::StartOfMonth(%s))", DATETIME, DATETIME), //
    DATETIME_START_OF_QUARTER("DateTime::MakeDate(DateTime::StartOfQuarter(%s))", DATE, TIMESTAMP), //
    DATETIME_START_OF_YEAR("DateTime::MakeDate(DateTime::StartOfYear(%s))", DATE, DATE), //
    DATETIME_END_OF_MONTH("DateTime::MakeDate(DateTime::EndOfMonth(%s))", DATE, DATE), //
    DATETIME_START_OF_DAY_64("DateTime::MakeTimestamp64(DateTime::StartOfDay(%s))", TIMESTAMP64, TIMESTAMP64), //
    DATETIME_FORMAT("DateTime::Format(\"%Y-%m-%d %H:%M:%S\")(%s)", STRING, TIMESTAMP), //
    DATETIME_FORMAT_64("DateTime::Format(\"%Y-%m-%dT%H:%M:%SZ\")(%s)", STRING, DATETIME64), //
    DATETIME_TO_SECONDS("DateTime::ToSeconds(%s)", UINT32, TIMESTAMP), //
    DATETIME_TO_SECONDS_DATE("DateTime::ToSeconds(%s)", UINT32, DATE), //
    DATETIME_TO_MILLISECONDS("DateTime::ToMilliseconds(%s)", UINT64, DATETIME), //
    DATETIME_TO_MICROSECONDS("DateTime::ToMicroseconds(%s)", UINT64, TIMESTAMP), //
    DATETIME_TO_SECONDS_64("DateTime::ToSeconds(%s)", INT64, TIMESTAMP64), //
    DATETIME_INTERVAL_TO_DAYS("DateTime::ToDays(%s)", INT32, INTERVAL), //
    DATETIME_INTERVAL_TO_HOURS("DateTime::ToHours(%s)", INT32, INTERVAL), //
    DATETIME_INTERVAL_TO_SECONDS("DateTime::ToSeconds(%s)", INT32, INTERVAL), //
    DATETIME_INTERVAL_TO_MICROSECONDS("DateTime::ToMicroseconds(%s)", INT64, INTERVAL), //
    DATETIME_INTERVAL64_TO_SECONDS("DateTime::ToSeconds(%s)", INT64, INTERVAL64), //
    DATETIME_INTERVAL64_TO_DAYS("DateTime::ToDays(%s)", INT32, INTERVAL64), //
    DATETIME_FROM_SECONDS("DateTime::FromSeconds(%s)", TIMESTAMP, UINT32), //
    DATETIME_FROM_MILLISECONDS("DateTime::FromMilliseconds(%s)", TIMESTAMP, UINT64), //
    DATETIME_FROM_MICROSECONDS("DateTime::FromMicroseconds(%s)", TIMESTAMP, UINT64), //
    DATETIME_FROM_SECONDS_64("DateTime::FromSeconds64(%s)", TIMESTAMP64, INT64), //
    DATETIME_INTERVAL_FROM_DAYS("DateTime::IntervalFromDays(%s)", INTERVAL, INT32), //
    DATETIME_INTERVAL_FROM_HOURS("DateTime::IntervalFromHours(%s)", INTERVAL, INT32), //
    DATETIME_INTERVAL_FROM_MINUTES("DateTime::IntervalFromMinutes(%s)", INTERVAL, INT32), //
    DATETIME_INTERVAL_FROM_SECONDS("DateTime::IntervalFromSeconds(%s)", INTERVAL, INT32), //
    DATETIME_INTERVAL_FROM_MILLISECONDS("DateTime::IntervalFromMilliseconds(%s)", INTERVAL, INT64), //
    DATETIME_INTERVAL_FROM_MICROSECONDS("DateTime::IntervalFromMicroseconds(%s)", INTERVAL, INT64), //
    DATETIME_INTERVAL64_FROM_DAYS("DateTime::Interval64FromDays(%s)", INTERVAL64, INT32), //
    // builtins/json.md
    JSON_EXISTS("JSON_EXISTS(%s, %p)", BOOL, JSON), //
    JSON_EXISTS_DOCUMENT("JSON_EXISTS(%s, %p)", BOOL, JSON_DOCUMENT), //
    JSON_VALUE("JSON_VALUE(%s, %p)", UTF8, JSON), //
    JSON_VALUE_INT64("JSON_VALUE(%s, %p RETURNING Int64)", INT64, JSON_DOCUMENT), //
    JSON_VALUE_DOUBLE("JSON_VALUE(%s, %p RETURNING Double)", DOUBLE, JSON), //
    JSON_VALUE_BOOL("JSON_VALUE(%s, %p RETURNING Bool)", BOOL, JSON_DOCUMENT), //
    JSON_VALUE_STRING("JSON_VALUE(%s, %p RETURNING String)", STRING, JSON), //
    JSON_VALUE_UINT8("JSON_VALUE(%s, %p RETURNING Uint8)", UINT8, JSON_DOCUMENT), //
    JSON_VALUE_DATE("JSON_VALUE(%s, %p RETURNING Date)", DATE, JSON), //
    JSON_QUERY("JSON_QUERY(%s, %p)", JSON_DOCUMENT, JSON), //
    JSON_QUERY_WRAPPER("JSON_QUERY(%s, %p WITH WRAPPER)", JSON_DOCUMENT, JSON_DOCUMENT);

    private final String template;
    private final YDBDataType resultType;
    private final List<YDBDataType> argumentTypes;
    private final Predicate<YDBDataType> typeVariable;

    YDBFunction(String template, YDBDataType resultType, YDBDataType... argumentTypes) {
        this.template = template;
        this.resultType = resultType;
        this.argumentTypes = Arrays.asList(argumentTypes);
        this.typeVariable = null;
    }

    // a generic function: the result and every argument have one type, any type the predicate accepts
    YDBFunction(String template, Predicate<YDBDataType> typeVariable, int arity) {
        this.template = template;
        this.resultType = null;
        this.argumentTypes = Collections.nCopies(arity, null);
        this.typeVariable = typeVariable;
    }

    public String getTemplate() {
        return template;
    }

    public int getArity() {
        return argumentTypes.size();
    }

    public boolean returns(YDBDataType type) {
        return typeVariable == null ? resultType == type : typeVariable.test(type);
    }

    /**
     * The argument types for a call whose result has the given type.
     *
     * @param result
     *            a type for which {@link #returns} holds
     *
     * @return the argument types
     */
    public List<YDBDataType> getArgumentTypes(YDBDataType result) {
        return typeVariable == null ? argumentTypes : Collections.nCopies(argumentTypes.size(), result);
    }

    private static boolean isMinMaxArgument(YDBDataType type) {
        if (YDBBugs.minMaxOfWideDateTypes && type.isWideDate()) {
            return false;
        }
        return type.isComparable();
    }

    public static List<YDBFunction> returning(YDBDataType type) {
        List<YDBFunction> functions = new ArrayList<>();
        for (YDBFunction function : values()) {
            if (function.returns(type)) {
                functions.add(function);
            }
        }
        return functions;
    }

}
