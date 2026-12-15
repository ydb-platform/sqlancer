package sqlancer.ydb.gen;

import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import sqlancer.GlobalState;
import sqlancer.IgnoreMeException;
import sqlancer.Main;
import sqlancer.Randomly;
import sqlancer.SQLConnection;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBConnection;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;
import sqlancer.ydb.ast.YDBConstant;
import tech.ydb.table.values.ListValue;
import tech.ydb.table.values.OptionalType;
import tech.ydb.table.values.PrimitiveValue;
import tech.ydb.table.values.StructValue;
import tech.ydb.table.values.Value;

/**
 * BulkUpsert of a batch of rows through the YDB SDK TableClient of the driver (YDBConnection.bulkUpsert;
 * core/recipes/ydb-sdk/bulk-upsert.md). The driver's own form <code>BULK UPSERT INTO t (cols) VALUES (?, ...)</code>
 * with addBatch/executeBatch works too, but keeps a stale table description after DROP and CREATE of the same path, so
 * it is not used. Works on row and column tables (checked on YDB, up to 3000 rows).
 *
 * <p>
 * Columns: a column table gets every column ("All columns are required during BulkUpsert for column table"), a row
 * table every NOT NULL column ("Missing not null columns") and a random subset of the Optional ones. NULL only in
 * Optional columns. A key may repeat inside one batch (the last row wins).
 * </p>
 *
 * <p>
 * Reproduction: the values come from <code>new java.util.Random(seed)</code> (see {@link #rows}). The log gets the BULK
 * UPSERT header with the row count and the seed and, for up to {@link YDBDmlCommon#MAX_VALUES_ROWS} rows, the
 * equivalent UPSERT with the same values; for bigger batches only the first {@link #LOGGED_ROWS} rows, so that the log
 * stays small.
 * </p>
 */
public final class YDBBulkUpsertGenerator {

    /** The largest batch. */
    public static final int MAX_BULK_ROWS = 5000;

    /** The smallest "big" batch. */
    static final int MIN_BIG_BULK_ROWS = 1000;

    static final int LOGGED_ROWS = 3;

    private static final Set<YDBDataType> SUPPORTED = EnumSet.of(YDBDataType.INT32, YDBDataType.INT64,
            YDBDataType.UINT64, YDBDataType.DOUBLE, YDBDataType.UTF8, YDBDataType.BOOL, YDBDataType.TIMESTAMP);

    private YDBBulkUpsertGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        Randomly r = globalState.getRandomly();
        YDBTable table = YDBDmlCommon.randomTable(globalState);
        List<YDBColumn> columns = table.getStoreType() == YDBStoreType.COLUMN ? table.getColumns()
                : YDBDmlCommon.writeColumns(table);
        // shortcut: values are generated for the seven types of the skeleton only, a table with a column of another
        // type is skipped; add the type to value, literal and primitive to write it
        if (!columns.stream().allMatch(c -> SUPPORTED.contains(c.getPrimitiveType()))) {
            throw new IgnoreMeException();
        }
        int nrRows;
        if (Randomly.getBooleanWithRatherLowProbability()) {
            nrRows = r.getInteger(MIN_BIG_BULK_ROWS, MAX_BULK_ROWS + 1);
        } else {
            nrRows = r.getInteger(1, 50);
        }
        return new YDBBulkUpsert(table, globalState.getQuotedTablePath(table.getName()), columns, nrRows,
                r.getInteger());
    }

    /**
     * The values of a batch, as Java objects of the binding type: Integer (Int32), Long (Int64, Uint64 as unsigned,
     * Timestamp as microseconds), Double, String (Utf8), Boolean, or null.
     *
     * @param columns
     *            the written columns
     * @param nrRows
     *            the number of rows
     * @param seed
     *            the seed
     *
     * @return the rows
     */
    public static List<List<Object>> rows(List<YDBColumn> columns, int nrRows, long seed) {
        Random random = new Random(seed);
        List<List<Object>> rows = new ArrayList<>();
        for (int i = 0; i < nrRows; i++) {
            List<Object> row = new ArrayList<>();
            for (YDBColumn column : columns) {
                row.add(column.isOptional() && random.nextInt(10) == 0 ? null
                        : value(random, column.getPrimitiveType()));
            }
            rows.add(row);
        }
        return rows;
    }

    // small ranges half of the time, so that keys repeat and comparisons find equal values
    private static Object value(Random random, YDBDataType type) {
        boolean small = random.nextBoolean();
        switch (type) {
        case INT32:
            return small ? random.nextInt(201) - 100 : random.nextInt();
        case INT64:
            return small ? (long) (random.nextInt(201) - 100) : random.nextLong();
        case UINT64:
            return small ? (long) random.nextInt(100) : random.nextLong();
        case DOUBLE:
            return small ? (double) (random.nextInt(201) - 100) : (random.nextDouble() - 0.5) * 1e9;
        case UTF8:
            StringBuilder sb = new StringBuilder();
            for (int i = random.nextInt(6); i > 0; i--) {
                sb.append((char) ('a' + random.nextInt(5)));
            }
            return sb.toString();
        case BOOL:
            return random.nextBoolean();
        case TIMESTAMP:
            return small ? random.nextInt(100) * 1_000_000L
                    : Math.floorMod(random.nextLong(), YDBConstant.MAX_TIMESTAMP_MICROS + 1);
        default:
            throw new AssertionError(type);
        }
    }

    /**
     * The YQL literal of a value from {@link #rows}.
     *
     * @param type
     *            the column type
     * @param value
     *            the value, or null
     *
     * @return the literal text
     */
    public static String literal(YDBDataType type, Object value) {
        if (value == null) {
            return "NULL";
        }
        YDBConstant constant;
        switch (type) {
        case INT32:
            constant = YDBConstant.createInt32((Integer) value);
            break;
        case INT64:
            constant = YDBConstant.createInt64((Long) value);
            break;
        case UINT64:
            constant = YDBConstant.createUint64((Long) value);
            break;
        case DOUBLE:
            constant = YDBConstant.createDouble((Double) value);
            break;
        case UTF8:
            constant = YDBConstant.createUtf8((String) value);
            break;
        case BOOL:
            constant = YDBConstant.createBool((Boolean) value);
            break;
        case TIMESTAMP:
            constant = YDBConstant.createDate(YDBDataType.TIMESTAMP, (Long) value);
            break;
        default:
            throw new AssertionError(type);
        }
        return YDBToStringVisitor.asString(constant);
    }

    /**
     * The equivalent UPSERT of a batch: same table, columns and values.
     *
     * @param quotedPath
     *            the quoted table path
     * @param columns
     *            the columns
     * @param rows
     *            the rows
     *
     * @return the UPSERT text
     */
    public static String equivalentUpsert(String quotedPath, List<YDBColumn> columns, List<List<Object>> rows) {
        List<String> values = new ArrayList<>();
        for (List<Object> row : rows) {
            List<String> literals = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                literals.add(literal(columns.get(i).getPrimitiveType(), row.get(i)));
            }
            values.add("(" + String.join(", ", literals) + ")");
        }
        return "UPSERT INTO " + quotedPath + " (" + YDBDmlCommon.names(columns) + ") VALUES "
                + String.join(", ", values);
    }

    /** One BulkUpsert batch; executes through YDBConnection.bulkUpsert. */
    public static class YDBBulkUpsert extends SQLQueryAdapter {

        private static final long serialVersionUID = 1L;

        private final String path;
        private final transient List<YDBColumn> columns;
        private final transient List<List<Object>> rows;

        YDBBulkUpsert(YDBTable table, String quotedPath, List<YDBColumn> columns, int nrRows, long seed) {
            this(table, quotedPath, columns, rows(columns, nrRows, seed), seed);
        }

        private YDBBulkUpsert(YDBTable table, String quotedPath, List<YDBColumn> columns, List<List<Object>> rows,
                long seed) {
            super(logText(quotedPath, columns, rows, seed), errors(), false, false);
            this.path = table.getPath();
            this.columns = columns;
            this.rows = rows;
        }

        private static ExpectedErrors errors() {
            ExpectedErrors errors = new ExpectedErrors();
            YDBErrors.addWriteErrors(errors);
            return errors;
        }

        private static String logText(String quotedPath, List<YDBColumn> columns, List<List<Object>> rows, long seed) {
            boolean all = rows.size() <= YDBDmlCommon.MAX_VALUES_ROWS;
            List<List<Object>> logged = all ? rows : rows.subList(0, LOGGED_ROWS);
            return "-- BULK UPSERT INTO " + quotedPath + " (" + YDBDmlCommon.names(columns) + "): " + rows.size()
                    + " rows, YDBBulkUpsertGenerator.rows(columns, " + rows.size() + ", " + seed + ")"
                    + (all ? ", equivalent UPSERT:" : ", first " + LOGGED_ROWS + " rows as UPSERT:") + "\n"
                    + equivalentUpsert(quotedPath, columns, logged) + ";";
        }

        @Override
        protected <G extends GlobalState<?, ?, SQLConnection>> boolean internalExecute(SQLConnection connection,
                boolean reportException, String... fills) throws SQLException {
            try {
                ((YDBConnection) connection).bulkUpsert(path, toListValue(columns, rows));
                Main.nrSuccessfulActions.addAndGet(1);
                return true;
            } catch (SQLException e) {
                Main.nrUnsuccessfulActions.addAndGet(1);
                if (reportException) {
                    checkException(e);
                    System.err.println("YDB expected error: BULK UPSERT | " + YDBDmlQuery.message(e));
                }
                return false;
            }
        }
    }

    /**
     * The rows as the SDK value of a BulkUpsert: a list of structs, Optional columns as Optional values.
     *
     * @param columns
     *            the columns
     * @param rows
     *            the rows from {@link #rows}
     *
     * @return the list value
     */
    public static ListValue toListValue(List<YDBColumn> columns, List<List<Object>> rows) {
        Value<?>[] structs = new Value<?>[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Value<?>> members = new LinkedHashMap<>();
            for (int j = 0; j < columns.size(); j++) {
                YDBColumn column = columns.get(j);
                Object value = rows.get(i).get(j);
                if (column.isOptional()) {
                    OptionalType type = OptionalType.of(primitive(column.getPrimitiveType(), null).getType());
                    members.put(column.getName(), value == null ? type.emptyValue()
                            : type.newValue(primitive(column.getPrimitiveType(), value)));
                } else {
                    members.put(column.getName(), primitive(column.getPrimitiveType(), value));
                }
            }
            structs[i] = StructValue.of(members);
        }
        return ListValue.of(structs);
    }

    // with value == null, a placeholder value that only gives the type
    private static PrimitiveValue primitive(YDBDataType type, Object value) {
        switch (type) {
        case INT32:
            return PrimitiveValue.newInt32(value == null ? 0 : (Integer) value);
        case INT64:
            return PrimitiveValue.newInt64(value == null ? 0 : (Long) value);
        case UINT64:
            return PrimitiveValue.newUint64(value == null ? 0 : (Long) value);
        case DOUBLE:
            return PrimitiveValue.newDouble(value == null ? 0 : (Double) value);
        case UTF8:
            return PrimitiveValue.newText(value == null ? "" : (String) value);
        case BOOL:
            return PrimitiveValue.newBool(value != null && (Boolean) value);
        case TIMESTAMP:
            return PrimitiveValue.newTimestamp(Instant.EPOCH.plus(value == null ? 0 : (Long) value, ChronoUnit.MICROS));
        default:
            throw new AssertionError(type);
        }
    }

}
