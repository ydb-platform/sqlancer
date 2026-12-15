package sqlancer.ydb.gen;

import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBTypeKind;

/**
 * The catalog of aggregate functions with their result types (core/yql/reference/builtins/aggregation.md; argument and
 * result types checked on row and column tables on YDB). <code>%s</code> in the template is an argument: the aggregated
 * value, and for MIN_BY/MAX_BY then the comparable key.
 */
public enum YDBAggregateFunction {
    COUNT_STAR("COUNT(*)"), //
    COUNT("COUNT(%s)"), //
    COUNT_DISTINCT("COUNT(DISTINCT %s)"), //
    SUM("SUM(%s)"), //
    AVG("AVG(%s)"), //
    MIN("MIN(%s)"), //
    MAX("MAX(%s)"), //
    SOME("SOME(%s)"), //
    BOOL_AND("BOOL_AND(%s)"), //
    BOOL_OR("BOOL_OR(%s)"), //
    MIN_BY("MIN_BY(%s, %s)"), //
    MAX_BY("MAX_BY(%s, %s)");

    private final String template;

    YDBAggregateFunction(String template) {
        this.template = template;
    }

    public String getTemplate() {
        return template;
    }

    /**
     * Whether the function takes a value of the type. Json and JsonDocument may only be counted or picked by SOME,
     * MIN_BY and MAX_BY ("Uncompatible types" for MIN, COUNT(DISTINCT)).
     *
     * @param type
     *            the type of the aggregated value
     *
     * @return whether the call type-checks
     */
    public boolean accepts(YDBDataType type) {
        YDBTypeKind kind = type.getKind();
        switch (this) {
        case COUNT_STAR:
        case COUNT:
        case SOME:
        case MIN_BY:
        case MAX_BY:
            return true;
        case COUNT_DISTINCT:
        case MIN:
        case MAX:
            return type.isComparable();
        case SUM:
            return kind == YDBTypeKind.SIGNED || kind == YDBTypeKind.UNSIGNED || kind == YDBTypeKind.FLOATING
                    || kind == YDBTypeKind.DECIMAL || kind == YDBTypeKind.INTERVAL;
        case AVG:
            return SUM.accepts(type) || kind == YDBTypeKind.BOOL;
        case BOOL_AND:
        case BOOL_OR:
            return kind == YDBTypeKind.BOOL;
        default:
            throw new AssertionError(this);
        }
    }

    /**
     * The result type for an argument of the given type (observed: SUM of a signed integer is Int64, of an unsigned one
     * Uint64, of Decimal(p,s) Decimal(35,s); AVG of an integer, Bool, Float or Double is Double, of a Decimal or an
     * interval the same type).
     *
     * @param type
     *            the type of the aggregated value
     *
     * @return the result type, or null if YDBDataType has no constant for it (SUM of Decimal(22,9))
     */
    public YDBDataType getResultType(YDBDataType type) {
        switch (this) {
        case COUNT_STAR:
        case COUNT:
        case COUNT_DISTINCT:
            return YDBDataType.UINT64;
        case BOOL_AND:
        case BOOL_OR:
            return YDBDataType.BOOL;
        case SUM:
            switch (type.getKind()) {
            case SIGNED:
                return YDBDataType.INT64;
            case UNSIGNED:
                return YDBDataType.UINT64;
            case DECIMAL:
                return type == YDBDataType.DECIMAL_35_10 ? type : null;
            default:
                return type;
            }
        case AVG:
            switch (type.getKind()) {
            case DECIMAL:
            case INTERVAL:
                return type;
            default:
                return YDBDataType.DOUBLE;
            }
        default:
            return type;
        }
    }

}
