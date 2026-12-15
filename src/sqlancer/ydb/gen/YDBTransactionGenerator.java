package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.List;

import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBTransaction;
import sqlancer.ydb.YDBTxMode;

/**
 * A multi-statement transaction ({@link YDBTransaction}) of one of three shapes:
 * <ul>
 * <li>a write transaction: 2 to {@link #MAX_STATEMENTS} DML statements on tables of one store kind (row tables only
 * with <code>--column-table-transactions false</code>), serializable read-write, then COMMIT or ROLLBACK at
 * random;</li>
 * <li>rarely, when the database has both kinds, a mixed one: UPSERT or REPLACE into a row table and into a column
 * table. YDB rejects it ("Write transactions that use both row-oriented and column-oriented tables are disabled at
 * current time", core/yql/reference/_includes/limitation-column-row-in-read-only-tx.md, observed on YDB); the error is
 * expected only here and a commit is reported;</li>
 * <li>a read-only one: SELECTs in snapshot, online or stale read-only mode (online and stale only on row tables: "Read
 * from column-oriented tables is not supported in Online Read-Only or Stale Read-Only transaction modes"), rarely with
 * a write at the end, which must fail ("can't be performed in read only transaction").</li>
 * </ul>
 */
public final class YDBTransactionGenerator {

    static final int MAX_STATEMENTS = 5;
    static final double MIXED_PROBABILITY = 0.1;
    static final double READ_ONLY_PROBABILITY = 0.2;

    private YDBTransactionGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        boolean bothKinds = !YDBDmlCommon.tablesOf(globalState, YDBStoreType.ROW).isEmpty()
                && !YDBDmlCommon.tablesOf(globalState, YDBStoreType.COLUMN).isEmpty();
        double p = Randomly.getPercentage();
        if (bothKinds && p < MIXED_PROBABILITY) {
            return mixed(globalState);
        }
        if (p < MIXED_PROBABILITY + READ_ONLY_PROBABILITY) {
            return readOnly(globalState);
        }
        YDBTable first = globalState.getDbmsSpecificOptions().columnTableTransactions
                ? YDBDmlCommon.randomTable(globalState) : YDBDmlCommon.randomTableOf(globalState, YDBStoreType.ROW);
        List<YDBTable> sameKind = YDBDmlCommon.tablesOf(globalState, first.getStoreType());
        List<SQLQueryAdapter> statements = new ArrayList<>();
        int n = globalState.getRandomly().getInteger(2, MAX_STATEMENTS + 1);
        for (int i = 0; i < n; i++) {
            statements.add(randomStatement(globalState, i == 0 ? first : Randomly.fromList(sameKind)));
        }
        return new YDBTransaction(statements, YDBTxMode.SERIALIZABLE_RW, Randomly.getBoolean(), statementErrors(),
                false);
    }

    private static SQLQueryAdapter mixed(YDBGlobalState globalState) {
        List<SQLQueryAdapter> statements = new ArrayList<>();
        YDBTable row = YDBDmlCommon.randomTableOf(globalState, YDBStoreType.ROW);
        YDBTable column = YDBDmlCommon.randomTableOf(globalState, YDBStoreType.COLUMN);
        boolean rowFirst = Randomly.getBoolean();
        for (YDBTable table : rowFirst ? List.of(row, column) : List.of(column, row)) {
            statements.add(new SQLQueryAdapter(
                    YDBDmlCommon.valuesWrite(globalState, Randomly.fromOptions("UPSERT", "REPLACE"), table)));
        }
        ExpectedErrors errors = statementErrors();
        YDBErrors.addMixedStoreWriteErrors(errors);
        return new YDBTransaction(statements, YDBTxMode.SERIALIZABLE_RW, Randomly.getBoolean(), errors, true);
    }

    private static SQLQueryAdapter readOnly(YDBGlobalState globalState) {
        YDBTable table = YDBDmlCommon.randomTable(globalState);
        YDBTxMode mode = table.getStoreType() == YDBStoreType.COLUMN ? YDBTxMode.SNAPSHOT_RO
                : Randomly.fromOptions(YDBTxMode.SNAPSHOT_RO, YDBTxMode.ONLINE_RO, YDBTxMode.STALE_RO);
        List<SQLQueryAdapter> statements = new ArrayList<>();
        int n = globalState.getRandomly().getInteger(1, 4);
        for (int i = 0; i < n; i++) {
            statements.add(new SQLQueryAdapter("SELECT COUNT(*) FROM " + YDBDmlCommon.path(globalState, table)
                    + YDBDmlCommon.whereClause(globalState, table)));
        }
        ExpectedErrors errors = statementErrors();
        boolean write = Randomly.getBooleanWithRatherLowProbability();
        if (write) {
            statements.add(randomStatement(globalState, table));
            YDBErrors.addTransactionErrors(errors);
        }
        return new YDBTransaction(statements, mode, Randomly.getBoolean(), errors, write);
    }

    /**
     * A random DML statement that writes <code>table</code> and reads only tables of its store kind.
     *
     * @param globalState
     *            the state
     * @param table
     *            the written table
     *
     * @return the statement; its errors are within {@link #statementErrors()}
     */
    public static SQLQueryAdapter randomStatement(YDBGlobalState globalState, YDBTable table) {
        switch (globalState.getRandomly().getInteger(0, 8)) {
        case 0:
            return new SQLQueryAdapter(YDBDmlCommon.valuesWrite(globalState, "UPSERT", table));
        case 1:
            return YDBInsertGenerator.getQuery(globalState, table);
        case 2:
            return YDBReplaceGenerator.getQuery(globalState, table);
        case 3:
            return YDBUpdateGenerator.getQuery(globalState, table);
        case 4:
            return YDBDeleteGenerator.getQuery(globalState, table);
        case 5:
            return YDBUpdateOnGenerator.getQuery(globalState, table, false);
        case 6:
            return YDBDeleteOnGenerator.getQuery(globalState, table, false);
        default:
            return YDBWriteSelectGenerator.getQuery(globalState, table, false);
        }
    }

    /**
     * The expected errors of any statement of {@link #randomStatement}.
     *
     * @return the errors
     */
    public static ExpectedErrors statementErrors() {
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        YDBErrors.addWriteErrors(errors);
        YDBErrors.addInsertErrors(errors);
        return errors;
    }

}
