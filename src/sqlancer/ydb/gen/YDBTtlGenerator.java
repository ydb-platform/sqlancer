package sqlancer.ydb.gen;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * TTL: <code>ALTER TABLE ... SET (TTL = Interval("P&lt;n&gt;D") ON col)</code>,
 * <code>ALTER TABLE ... RESET (TTL)</code> and the TTL item of the CREATE TABLE WITH clause. Only the DELETE action,
 * never <code>TO EXTERNAL DATA SOURCE</code> (core/yql/reference/syntax/create_table/with.md).
 *
 * <p>
 * Determinism. TTL deletes rows in the background, while an oracle compares several queries in a row, so a row that
 * expires between them would be a false alarm. A row expires at <code>value + interval</code> (core/concepts/ttl.md),
 * so the generator only sets a TTL where no value the generator can write expires during the run:
 * </p>
 *
 * <ul>
 * <li>Only on a Timestamp column. Timestamp literals lie between 1970-01-01 and 2105-12-31 (YDBConstant), so the
 * earliest instant a value stands for is the epoch.</li>
 * <li>Only intervals longer than the time from the epoch to now plus a year of margin, so even an epoch value expires
 * after the run. Short intervals, which really delete rows, are never generated.</li>
 * <li>Only on column tables. A row table requires an interval shorter than the time since 1970 ("TTL should be less
 * than ... The ttl behaviour is undefined before 1970", observed on YDB), that is shorter than the age of the oldest
 * value it may hold, so no safe interval exists for it.</li>
 * <li>Never on a numeric column: under <code>AS SECONDS</code>, <code>MILLISECONDS</code> or <code>MICROSECONDS</code>
 * this database deleted every row of a Uint64 column within a minute of such a TTL, however far in the future the value
 * was, and under <code>AS NANOSECONDS</code> it deleted rows with values close to the Uint64 maximum, where
 * <code>value + interval</code> overflows (observed on YDB, both reported as candidate bugs).</li>
 * </ul>
 *
 * <p>
 * A row that disappears under such a TTL is a bug of the database, not a false alarm of the generator.
 * </p>
 */
public final class YDBTtlGenerator {

    // candidate intervals, in days; Interval covers +-136 years (49673 days, core/yql/reference/types/primitive.md)
    static final int[] INTERVAL_DAYS = { 25000, 30000, 36500, 45000 };

    // a run never lasts this long, so an interval chosen at its start stays safe to its end
    static final long MARGIN_DAYS = 366;

    private YDBTtlGenerator() {
    }

    /**
     * The smallest interval, in days, that cannot expire a value at or after the epoch before now plus the margin.
     *
     * @param now
     *            the current time
     *
     * @return the minimal safe interval in days
     */
    static long minSafeIntervalDays(Instant now) {
        return Duration.between(Instant.EPOCH, now).toDays() + MARGIN_DAYS;
    }

    static List<Integer> safeIntervalDays(Instant now) {
        List<Integer> safe = new ArrayList<>();
        for (int days : INTERVAL_DAYS) {
            if (days > minSafeIntervalDays(now)) {
                safe.add(days);
            }
        }
        return safe;
    }

    /**
     * Whether a TTL may be set on a column of this type and table.
     *
     * @param type
     *            the column type
     * @param storeType
     *            the store type of the table
     *
     * @return whether a TTL on such a column keeps every generated value alive through the run
     */
    static boolean canBeTtlColumn(YDBDataType type, YDBStoreType storeType) {
        return type == YDBDataType.TIMESTAMP && storeType == YDBStoreType.COLUMN;
    }

    /**
     * The TTL value <code>Interval("P&lt;n&gt;D") ON column</code> with a safe interval.
     *
     * @param column
     *            the TTL column name
     *
     * @return the value of the TTL setting
     */
    static String ttlValue(String column) {
        List<Integer> days = safeIntervalDays(Instant.now());
        if (days.isEmpty()) {
            throw new IgnoreMeException(); // only after the year 2093: extend INTERVAL_DAYS up to 49672
        }
        return "Interval(\"P" + Randomly.fromList(days) + "D\") ON " + column;
    }

    /**
     * The TTL item of a CREATE TABLE WITH clause, or null. On the first key column: a column table needs the TTL column
     * to be the first key column or to have a min_max index (core/yql/reference/syntax/create_table/with.md).
     *
     * @param storeType
     *            the store type of the new table
     * @param firstKeyColumn
     *            the name of the first key column
     * @param firstKeyType
     *            its type
     *
     * @return <code>TTL = ...</code>, or null
     */
    static String createTableTtl(YDBStoreType storeType, String firstKeyColumn, YDBDataType firstKeyType) {
        if (!canBeTtlColumn(firstKeyType, storeType)) {
            return null;
        }
        return "TTL = " + ttlValue(firstKeyColumn);
    }

    public static SQLQueryAdapter setTtl(YDBGlobalState globalState) {
        YDBTable table = globalState.getSchema().getRandomTableOrBailout(
                t -> t.getColumns().stream().anyMatch(c -> canBeTtlColumn(c.getPrimitiveType(), t.getStoreType())));
        YDBColumn column = table.getRandomColumnOrBailout(c -> isLikelyTtlColumn(globalState, table, c));
        String sql = "ALTER TABLE " + globalState.getQuotedTablePath(table.getName()) + " SET (TTL = "
                + ttlValue(column.getName()) + ")";
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addTtlErrors(errors);
        return new SQLQueryAdapter(sql, errors, false);
    }

    private static boolean isLikelyTtlColumn(YDBGlobalState globalState, YDBTable table, YDBColumn column) {
        if (!canBeTtlColumn(column.getPrimitiveType(), table.getStoreType())) {
            return false;
        }
        // a column table needs the first key column or a min_max index; the schema does not keep the key order, so a
        // non-first key column is refused with an expected error, and rarely any column is tried
        return column.isPrimaryKey() || YDBLocalIndexGenerator.hasMinMaxIndex(globalState, table, column.getName())
                || Randomly.getBooleanWithRatherLowProbability();
    }

    public static SQLQueryAdapter resetTtl(YDBGlobalState globalState) {
        YDBTable table = globalState.getSchema().getRandomTable();
        return new SQLQueryAdapter("ALTER TABLE " + globalState.getQuotedTablePath(table.getName()) + " RESET (TTL)",
                new ExpectedErrors(), false);
    }

}
