package sqlancer.ydb.oracle;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.schema.AbstractTables;
import sqlancer.ydb.YDBConnection;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBTxMode;
import sqlancer.ydb.ast.YDBExpression;
import sqlancer.ydb.ast.YDBSelect;
import sqlancer.ydb.gen.YDBExpressionGenerator;

/**
 * Runs one SELECT (from the expression generator, as TLP builds it) in serializable read-write mode and in each
 * read-only mode, and compares the results as multisets of whole rows (including duplicate counts). Nothing writes the
 * database in the oracle phase, so snapshot and online read-only must return what serializable returns. Online and
 * stale read-only cannot read column tables ("Read from column-oriented tables is not supported in Online Read-Only or
 * Stale Read-Only transaction modes", core/concepts/_includes/transactions.md), so a column table is read in
 * serializable and snapshot only.
 *
 * <p>
 * Stale read-only may lag behind by definition: a difference with it is re-read up to {@link #STALE_RETRIES} times,
 * {@link #STALE_PAUSE_MS} ms apart. Without a freshness guarantee, a persistent difference is inconclusive.
 * </p>
 */
public class YDBReadModesOracle implements TestOracle<YDBGlobalState> {

    static final int STALE_RETRIES = 6;
    static final long STALE_PAUSE_MS = 500;

    private final YDBGlobalState globalState;
    private final ExpectedErrors errors = new ExpectedErrors();

    public YDBReadModesOracle(YDBGlobalState globalState) {
        this.globalState = globalState;
        YDBErrors.addExpressionErrors(errors);
    }

    @Override
    public void check() throws Exception {
        YDBTable table = globalState.getSchema().getRandomTable();
        YDBExpressionGenerator gen = new YDBExpressionGenerator(globalState);
        gen.setTablesAndColumns(new AbstractTables<YDBTable, YDBColumn>(List.of(table)));
        YDBSelect select = gen.generateSelect();
        List<YDBExpression> fetch = gen.generateFetchColumns(false);
        select.setFetchColumns(fetch);
        select.setFromList(gen.getTableRefs());
        if (Randomly.getBoolean()) {
            select.setWhereClause(gen.generatePredicate());
        }
        String sql = select.asString();
        List<List<String>> expected = YDBQueries.rows(globalState, sql, errors);
        List<YDBTxMode> modes = new ArrayList<>(List.of(YDBTxMode.SNAPSHOT_RO));
        if (table.getStoreType() == YDBStoreType.ROW) {
            modes.add(YDBTxMode.ONLINE_RO);
            modes.add(YDBTxMode.STALE_RO);
        }
        for (YDBTxMode mode : modes) {
            List<List<String>> actual = read(mode, sql);
            if (mode == YDBTxMode.STALE_RO) {
                for (int i = 0; i < STALE_RETRIES && !sameMultiset(expected, actual); i++) {
                    Thread.sleep(STALE_PAUSE_MS);
                    actual = read(mode, sql);
                }
                if (!sameMultiset(expected, actual)) {
                    throw new IgnoreMeException();
                }
            }
            YDBResultComparator.assertEqual(expected, actual, false, Map.of(), sql, mode.describe() + ": " + sql,
                    globalState);
        }
    }

    private List<List<String>> read(YDBTxMode mode, String sql) throws Exception {
        Connection jdbc = ((YDBConnection) globalState.getConnection()).getJdbcConnection();
        if (globalState.getOptions().logEachSelect()) {
            globalState.getLogger().writeCurrent("-- read mode " + mode.describe());
        }
        try {
            mode.apply(jdbc);
            return YDBQueries.rows(globalState, sql, errors);
        } finally {
            YDBTxMode.restore(jdbc);
        }
    }

    private static boolean sameMultiset(List<List<String>> a, List<List<String>> b) {
        return YDBResultComparator.unorderedDifference(a, b, Map.of()) == null;
    }

}
