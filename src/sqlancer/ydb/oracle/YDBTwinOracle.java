package sqlancer.ydb.oracle;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.common.schema.AbstractTables;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.ast.YDBConstant;
import sqlancer.ydb.ast.YDBOracleAggregate;

/**
 * Differential oracle: the same data in a row and in a column table must give the same result of the same query.
 *
 * <p>
 * For a table T it creates, once per database, the twin <code>T_twin</code> in the same directory: the same columns,
 * types, NOT NULL and key columns, the opposite store type. YDBSchema leaves the twins out when it reads the schema, so
 * no oracle and no generator chooses one. The data is copied by the client: a write transaction that reads a row table
 * and writes a column table, or the other way round, is refused by the database ("Write transactions that use both
 * row-oriented and column-oriented tables are disabled at current time."), and CREATE TABLE AS SELECT makes only column
 * tables. After the copy, both tables must have the same rows (all copied columns, as multisets).
 * </p>
 *
 * <p>
 * Only the values {@link #literal} writes exactly are copied: the twin has the key and the other columns of such types,
 * and the queries use only these columns. A table with a key of another type is not chosen; an empty table is not
 * copied (there is nothing to compare yet); a table with a value that cannot be copied exactly is skipped before its
 * twin is created. The twin is made once per database, so TWIN refuses to run together with an oracle that changes the
 * data.
 * </p>
 */
public class YDBTwinOracle extends YDBOracleBase {

    private static final int MAX_PARTITIONS = 4;
    private static final int ROWS_PER_UPSERT = 100;
    private static final int MAX_LIMIT = 10;
    private static final int MAX_AGGREGATES = 2;
    private static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private enum Form {
        PROJECTION, DISTINCT, GROUP_BY, HAVING, ORDER_BY_KEY_LIMIT
    }

    // table name -> whether its twin is ready; false: the table cannot be copied, or building its twin failed
    private final Map<String, Boolean> twins = new HashMap<>();

    public YDBTwinOracle(YDBGlobalState state) {
        super(state);
    }

    public static String twinName(YDBTable table) {
        return table.getName() + YDBOracleGenerator.TWIN_SUFFIX;
    }

    @Override
    public void check() throws Exception {
        List<YDBTable> candidates = state.getSchema().getDatabaseTables().stream()
                .filter(t -> !Boolean.FALSE.equals(twins.get(t.getName())) && hasCopyableKey(t))
                .collect(Collectors.toList());
        if (candidates.isEmpty()) {
            throw new IgnoreMeException();
        }
        YDBTable source = Randomly.fromList(candidates);
        // the same table restricted to the columns that are copied
        YDBTable table = new YDBTable(source.getName(), source.getPath(),
                source.getColumns().stream().filter(c -> isCopyable(c.getPrimitiveType())).collect(Collectors.toList()),
                source.getStoreType());
        gen.setTablesAndColumns(new AbstractTables<>(List.of(table)));
        if (!twins.containsKey(table.getName())) {
            createTwin(table);
        }

        List<YDBColumn> columns = table.getColumns();
        String cols = YDBOracleGenerator.names(Randomly.nonEmptySubset(columns));
        String where = Randomly.getBoolean() ? " WHERE " + YDBOracleGenerator.asString(gen.generatePredicate()) : "";
        // the query is head + " FROM " + table + tail, with the same head and tail for the table and its twin
        String head = "SELECT " + cols;
        String tail = where;
        boolean ordered = false;
        Map<Integer, Double> tolerances = Map.of();
        Form form = Randomly.fromOptions(Form.values());
        switch (form) {
        case PROJECTION:
            tail = " WHERE " + YDBOracleGenerator.asString(gen.generatePredicate());
            break;
        case DISTINCT:
            head = "SELECT DISTINCT " + YDBOracleGenerator.names(Randomly.nonEmptySubset(gen.getGroupableColumns()));
            break;
        case GROUP_BY:
        case HAVING:
            List<YDBColumn> keys = Randomly.nonEmptySubset(gen.getGroupableColumns());
            List<YDBOracleAggregate> aggregates = new ArrayList<>();
            for (int i = Randomly.smallNumber() % MAX_AGGREGATES; i >= 0; i--) {
                aggregates.add(gen.generateFoldableAggregate());
            }
            String names = YDBOracleGenerator.names(keys);
            head = "SELECT " + names + ", " + aggregateList(aggregates);
            tail = where + " GROUP BY " + names;
            if (form == Form.HAVING) {
                tail += " HAVING " + YDBOracleGenerator.asString(gen.generateHavingPredicate(keys));
            }
            tolerances = tolerances(aggregates, keys.size(), gen.from());
            break;
        case ORDER_BY_KEY_LIMIT:
            // the key is unique, so ORDER BY all key columns defines the order of rows completely
            String orderBy = columns.stream().filter(YDBColumn::isPrimaryKey)
                    .map(c -> c.getName() + (Randomly.getBoolean() ? " DESC" : "")).collect(Collectors.joining(", "));
            tail = where + " ORDER BY " + orderBy + " LIMIT " + (1 + Randomly.getNotCachedInteger(0, MAX_LIMIT));
            ordered = true;
            break;
        default:
            throw new AssertionError(form);
        }
        compare(head + " FROM " + gen.from() + tail, head + " FROM " + state.getQuotedTablePath(twinName(table)) + tail,
                ordered, tolerances);
    }

    private static boolean hasCopyableKey(YDBTable table) {
        return table.getColumns().stream().filter(YDBColumn::isPrimaryKey)
                .allMatch(c -> isCopyable(c.getPrimitiveType()) && c.getPrimitiveType().isKeyType());
    }

    // records in twins whether the twin is ready; an empty table is left unrecorded and is tried again later
    private void createTwin(YDBTable table) throws Exception {
        String twin = state.getQuotedTablePath(twinName(table));
        List<YDBColumn> columns = table.getColumns();
        String names = YDBOracleGenerator.names(columns);
        List<List<String>> rows = YDBResultComparator.getRows("SELECT " + names + " FROM " + gen.from(), errors, state,
                false);
        if (rows.isEmpty()) {
            throw new IgnoreMeException();
        }
        twins.put(table.getName(), false);
        // literal() rejects a value it cannot write exactly here, before anything is created
        List<String> upserts = new ArrayList<>();
        for (int start = 0; start < rows.size(); start += ROWS_PER_UPSERT) {
            StringBuilder upsert = new StringBuilder("UPSERT INTO ").append(twin).append(" (").append(names)
                    .append(") VALUES ");
            for (int i = start; i < Math.min(rows.size(), start + ROWS_PER_UPSERT); i++) {
                upsert.append(i == start ? "(" : ", (");
                for (int c = 0; c < columns.size(); c++) {
                    upsert.append(c == 0 ? "" : ", ")
                            .append(literal(columns.get(c).getPrimitiveType(), rows.get(i).get(c)));
                }
                upsert.append(')');
            }
            upserts.add(upsert.toString());
        }
        List<String> keys = columns.stream().filter(YDBColumn::isPrimaryKey).map(YDBColumn::getName)
                .collect(Collectors.toList());
        StringBuilder ddl = new StringBuilder("CREATE TABLE ").append(twin).append(" (");
        for (YDBColumn column : columns) {
            ddl.append(column.getName()).append(' ').append(column.getPrimitiveType().getYqlName())
                    .append(column.isOptional() ? "" : " NOT NULL").append(", ");
        }
        ddl.append("PRIMARY KEY (").append(String.join(", ", keys)).append("))");
        if (table.getStoreType() == YDBStoreType.ROW) {
            ddl.append(" PARTITION BY HASH(").append(String.join(", ", Randomly.nonEmptySubset(keys)))
                    .append(") WITH (STORE = COLUMN, AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = ")
                    .append(1 + Randomly.getNotCachedInteger(0, MAX_PARTITIONS)).append(")");
        }
        ExpectedErrors createErrors = new ExpectedErrors();
        YDBErrors.addCreateTableErrors(createErrors);
        execute(ddl.toString(), createErrors);

        ExpectedErrors writeErrors = new ExpectedErrors();
        YDBErrors.addWriteErrors(writeErrors);
        for (String upsert : upserts) {
            execute(upsert, writeErrors);
        }
        compare("SELECT " + names + " FROM " + gen.from(), "SELECT " + names + " FROM " + twin, false, Map.of());
        twins.put(table.getName(), true);
    }

    // executeStatement writes the statement to the current log and to the statements of the database, which go into
    // the log of a failure; the schema read after CREATE TABLE leaves the twin out
    private void execute(String sql, ExpectedErrors expected) throws Exception {
        if (!state.executeStatement(new SQLQueryAdapter(sql, expected))) {
            throw new IgnoreMeException();
        }
    }

    // the types literal() writes exactly
    static boolean isCopyable(YDBDataType type) {
        switch (type) {
        case DOUBLE:
        case UTF8:
        case INT8:
        case INT16:
        case INT32:
        case INT64:
        case UINT8:
        case UINT16:
        case UINT32:
        case UINT64:
        case BOOL:
        case TIMESTAMP:
        case DATE:
        case DATETIME:
            return true;
        default:
            return false;
        }
    }

    /**
     * A literal of exactly the column type for a value as the driver's getString returns it. The forms
     * <code>Int64("...")</code>, <code>Uint64("18446744073709551615")</code>, <code>Bool("true")</code>,
     * <code>Timestamp("1970-01-01T00:00:01Z")</code> were checked on YDB; Double goes through
     * {@link YDBConstant#createDouble} (getString gives "Infinity", the literal needs "inf"). The narrower integers
     * take the same decimal form as Int64 and Uint64. A Date is written as getString gives it; a Datetime comes as a
     * LocalDateTime and is written with its seconds and Z. The other types (Float, Decimal, String, Json, Date32,
     * Datetime64, Timestamp64, Interval, Interval64) are skipped: getString does not give them back exactly.
     *
     * @param type
     *            the column type
     * @param value
     *            the value from getString, null for NULL
     *
     * @return the literal
     */
    static String literal(YDBDataType type, String value) {
        if (value == null) {
            return "NULL";
        }
        switch (type) {
        case DOUBLE:
            return YDBConstant.createDouble(Double.parseDouble(value)).toString();
        case UTF8:
            // createUtf8 drops control characters and surrogates: such a value would not be copied exactly
            if (value.chars().anyMatch(c -> c < 0x20 || c == 0x7f || Character.isSurrogate((char) c))) {
                throw new IgnoreMeException();
            }
            return YDBConstant.createUtf8(value).toString();
        case INT8:
        case INT16:
        case INT32:
        case INT64:
        case UINT8:
        case UINT16:
        case UINT32:
        case UINT64:
        case BOOL:
        case TIMESTAMP:
        case DATE:
            return type.getYqlName() + "(\"" + value + "\")";
        case DATETIME:
            // the driver gives a LocalDateTime, which leaves out zero seconds ("1970-01-01T00:00")
            return "Datetime(\"" + LocalDateTime.parse(value).format(DATETIME) + "Z\")";
        default:
            throw new IgnoreMeException();
        }
    }

}
