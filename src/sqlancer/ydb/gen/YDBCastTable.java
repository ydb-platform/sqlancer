package sqlancer.ydb.gen; // NOPMD TooManyStaticImports: the catalog reads better without the type prefix

import static sqlancer.ydb.YDBSchema.YDBTypeKind.BOOL;
import static sqlancer.ydb.YDBSchema.YDBTypeKind.DATE;
import static sqlancer.ydb.YDBSchema.YDBTypeKind.DECIMAL;
import static sqlancer.ydb.YDBSchema.YDBTypeKind.FLOATING;
import static sqlancer.ydb.YDBSchema.YDBTypeKind.INTERVAL;
import static sqlancer.ydb.YDBSchema.YDBTypeKind.JSON;
import static sqlancer.ydb.YDBSchema.YDBTypeKind.SIGNED;
import static sqlancer.ydb.YDBSchema.YDBTypeKind.STRING;
import static sqlancer.ydb.YDBSchema.YDBTypeKind.UNSIGNED;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBTypeKind;

/**
 * Which CAST(x AS T) the database accepts, by kind of type. Every one of the 25 x 25 pairs of YDBDataType was run on
 * YDB; the answer depends only on the kinds. A refused pair fails type checking with "Cannot cast type Bool into Date".
 * An accepted CAST is Optional when the value may not fit, and a value that does not fit gives NULL, not an error.
 */
public final class YDBCastTable {

    private static final Map<YDBTypeKind, Set<YDBTypeKind>> TARGETS = new EnumMap<>(YDBTypeKind.class);

    static {
        TARGETS.put(SIGNED, EnumSet.of(SIGNED, UNSIGNED, FLOATING, DECIMAL, BOOL, STRING, DATE, INTERVAL));
        TARGETS.put(UNSIGNED, EnumSet.of(SIGNED, UNSIGNED, FLOATING, DECIMAL, BOOL, STRING, DATE, INTERVAL));
        TARGETS.put(FLOATING, EnumSet.of(SIGNED, UNSIGNED, FLOATING, BOOL, STRING));
        TARGETS.put(DECIMAL, EnumSet.of(SIGNED, UNSIGNED, FLOATING, DECIMAL, STRING));
        TARGETS.put(BOOL, EnumSet.of(SIGNED, UNSIGNED, FLOATING, BOOL, STRING));
        TARGETS.put(STRING, EnumSet.allOf(YDBTypeKind.class));
        TARGETS.put(JSON, EnumSet.of(STRING, JSON));
        TARGETS.put(DATE, EnumSet.of(SIGNED, UNSIGNED, FLOATING, STRING, DATE));
        TARGETS.put(INTERVAL, EnumSet.of(SIGNED, UNSIGNED, FLOATING, STRING, INTERVAL));
    }

    private YDBCastTable() {
    }

    public static boolean canCast(YDBDataType from, YDBDataType to) {
        return TARGETS.get(from.getKind()).contains(to.getKind());
    }

}
