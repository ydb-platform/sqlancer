package sqlancer.ydb.oracle;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;
import sqlancer.ydb.YDBTransaction;
import sqlancer.ydb.YDBTxMode;
import sqlancer.ydb.ast.YDBConstant;
import sqlancer.ydb.gen.YDBDmlCommon;
import sqlancer.ydb.gen.YDBDmlQuery;
import sqlancer.ydb.gen.YDBExpressionGenerator;
import sqlancer.ydb.gen.YDBTransactionGenerator;

/**
 * Checks an invariant around one DML statement on a table of the current SQLancer database (in the oracle phase the
 * thread is alone on its database, so nothing else writes). Predicates come from the typed expression generator, which
 * has no non-deterministic functions. A statement that fails with an expected error skips the check. Every successful
 * write is checked against the complete expected rows, including unchanged columns and keys.
 * <ul>
 * <li>DELETE WHERE p: before, COUNT(*) is N and the TLP branches p, NOT p, p IS NULL add up to N; after, COUNT(*) is N
 * minus the rows of p, and no row satisfies p.</li>
 * <li>UPDATE SET c = literal WHERE p, p not referring to c: COUNT(*) and COUNT(*) WHERE p do not change, and at least
 * as many rows as p had have c = literal. IF computes the expected value independently of the write.</li>
 * <li>INSERT or UPSERT of k rows with new, distinct keys: COUNT(*) grows by exactly k.</li>
 * <li>1-3 DML statements in a transaction that is rolled back: COUNT(*) and every row of the table are unchanged, also
 * when a statement failed.</li>
 * </ul>
 */
public class YDBDmlOracle implements TestOracle<YDBGlobalState> {

    private static final int MAX_NEW_ROWS = 5;

    private final YDBGlobalState globalState;
    private final ExpectedErrors readErrors = new ExpectedErrors();

    public YDBDmlOracle(YDBGlobalState globalState) {
        this.globalState = globalState;
        YDBErrors.addExpressionErrors(readErrors);
        YDBErrors.addOracleReadErrors(readErrors);
    }

    @Override
    public void check() throws Exception {
        YDBTable table = globalState.getSchema().getRandomTable();
        switch (pickCheck(globalState.getDbmsSpecificOptions().dmlOracleCheck,
                globalState.getRandomly().getInteger(0, 10))) {
        case DELETE:
            checkDelete(table);
            break;
        case UPDATE:
            checkUpdate(table);
            break;
        case INSERT:
            checkInsert(table);
            break;
        default:
            checkRollback(table);
            break;
        }
    }

    /** The checks of this oracle; ALL picks one at random each time (see --dml-oracle-check). */
    public enum Check {
        ALL, DELETE, UPDATE, INSERT, ROLLBACK
    }

    /**
     * Picks the check to run.
     *
     * @param option
     *            the --dml-oracle-check option
     * @param choice
     *            a random number in [0, 10), used only for ALL
     *
     * @return the check: the option itself unless it is ALL; for ALL DELETE 20%, UPDATE 30%, INSERT 30%, ROLLBACK 20%
     */
    public static Check pickCheck(Check option, int choice) {
        if (option != Check.ALL) {
            return option;
        }
        if (choice < 2) {
            return Check.DELETE;
        } else if (choice < 5) {
            return Check.UPDATE;
        } else if (choice < 8) {
            return Check.INSERT;
        }
        return Check.ROLLBACK;
    }

    private void checkDelete(YDBTable table) throws Exception {
        String p = YDBDmlCommon.predicate(globalState, table.getColumns());
        long n = count(table, null);
        long np = count(table, p);
        long nNot = count(table, "NOT (" + p + ")");
        long nNull = count(table, "(" + p + ") IS NULL");
        if (np + nNot + nNull != n) {
            throw new AssertionError(String.format(
                    "COUNT(*) is %d, but the branches p, NOT p, p IS NULL count %d + %d" + " + %d (p: %s)", n, np, nNot,
                    nNull, p));
        }
        String survivors = selectAll(table) + " WHERE NOT (" + p + ") OR (" + p + ") IS NULL";
        List<List<String>> expected = rows(survivors);
        execute("DELETE FROM " + YDBDmlCommon.path(globalState, table) + " WHERE " + p);
        long after = count(table, null);
        long npAfter = count(table, p);
        compareAfter(table, expected, survivors);
        if (after != n - np || npAfter != 0) {
            throw new AssertionError(
                    String.format("DELETE WHERE p: before %d rows, %d of them p; after %d rows (expected"
                            + " %d), %d of them p (expected 0); p: %s", n, np, after, n - np, npAfter, p));
        }
    }

    private void checkUpdate(YDBTable table) throws Exception {
        // c = literal needs a comparable type: Json and JsonDocument fail type annotation
        List<YDBColumn> nonKeys = YDBDmlCommon.nonKeyColumns(table).stream()
                .filter(col -> col.getPrimitiveType().isComparable()).collect(Collectors.toList());
        if (nonKeys.isEmpty()) {
            throw new IgnoreMeException();
        }
        YDBColumn c = Randomly.fromList(nonKeys);
        List<YDBColumn> others = table.getColumns().stream().filter(col -> col != c).collect(Collectors.toList());
        String p = YDBDmlCommon.predicate(globalState, others);
        String literal = YDBToStringVisitor
                .asString(YDBExpressionGenerator.generateLiteral(globalState.getRandomly(), c.getPrimitiveType()));
        String isLiteral = c.getName() + " = " + literal;
        long n = count(table, null);
        long np = count(table, p);
        String projection = table
                .getColumns().stream().map(col -> col == c
                        ? "IF(" + p + ", " + literal + ", " + c.getName() + ") AS " + c.getName() : col.getName())
                .collect(Collectors.joining(", "));
        String reference = "SELECT " + projection + " FROM " + YDBDmlCommon.path(globalState, table);
        List<List<String>> expected = rows(reference);
        execute("UPDATE " + YDBDmlCommon.path(globalState, table) + " SET " + c.getName() + " = " + literal + " WHERE "
                + p);
        long after = count(table, null);
        long npAfter = count(table, p);
        long nLiteral = count(table, isLiteral);
        compareAfter(table, expected, reference);
        if (after != n || npAfter != np || nLiteral < np) {
            throw new AssertionError(String.format(
                    "UPDATE SET %s WHERE p: before %d rows, %d of them p; after %d rows"
                            + " (expected %d), %d of them p (expected %d), %d with %s (expected at least %d); p: %s",
                    isLiteral, n, np, after, n, npAfter, np, nLiteral, isLiteral, np, p));
        }
    }

    private void checkInsert(YDBTable table) throws Exception {
        Randomly r = globalState.getRandomly();
        List<YDBColumn> keys = YDBDmlCommon.keyColumns(table);
        List<YDBColumn> columns = YDBDmlCommon.writeColumns(table);
        int k = r.getInteger(1, MAX_NEW_ROWS + 1);
        List<String> projections = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        List<String> keyConditions = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            List<String> values = new ArrayList<>();
            List<String> keyCondition = new ArrayList<>();
            for (YDBColumn column : columns) {
                String value = YDBDmlCommon.literal(r, column);
                values.add(value);
                if (keys.contains(column)) {
                    keyCondition.add(column.getName() + " = " + value);
                }
            }
            String condition = "(" + String.join(" AND ", keyCondition) + ")";
            projections.add(literalRow(table, columns, values));
            keyConditions.add(condition);
            rows.add("(" + String.join(", ", values) + ")");
        }
        if (count(table, String.join(" OR ", keyConditions)) != 0) {
            throw new IgnoreMeException(); // a key is already there
        }
        long n = count(table, null);
        String reference = String.join(" UNION ALL ", projections);
        List<List<String>> additions = rows(reference);
        if (additions.size() != k) {
            throw new AssertionError("Unexpected number of literal rows: " + reference);
        }
        checkDistinctKeys(table, additions);
        List<List<String>> expected = new ArrayList<>(rows(selectAll(table)));
        expected.addAll(additions);
        String verb = Randomly.fromOptions("INSERT", "UPSERT");
        execute(verb + " INTO " + YDBDmlCommon.path(globalState, table) + " (" + YDBDmlCommon.names(columns)
                + ") VALUES " + String.join(", ", rows));
        long after = count(table, null);
        compareAfter(table, expected, selectAll(table) + " UNION ALL " + reference);
        if (after != n + k) {
            throw new AssertionError(String.format("%s of %d new keys: COUNT(*) went from %d to %d (expected %d)", verb,
                    k, n, after, n + k));
        }
    }

    private static String literalRow(YDBTable table, List<YDBColumn> columns, List<String> values) {
        List<String> items = new ArrayList<>();
        for (YDBColumn column : table.getColumns()) {
            int index = columns.indexOf(column);
            String value = index < 0 ? "NULL" : values.get(index);
            if ("NULL".equals(value)) {
                value = YDBConstant.createNull(column.getPrimitiveType()).toString();
            }
            items.add(value + " AS " + column.getName());
        }
        return "SELECT " + String.join(", ", items);
    }

    // Different SQL literals (e.g. decimal 0 and -0) can denote the same key.
    static void checkDistinctKeys(YDBTable table, List<List<String>> additions) {
        Set<List<String>> seen = new HashSet<>();
        for (List<String> row : additions) {
            List<String> key = new ArrayList<>();
            for (int i = 0; i < table.getColumns().size(); i++) {
                if (table.getColumns().get(i).isPrimaryKey()) {
                    key.add(row.get(i));
                }
            }
            if (!seen.add(key)) {
                throw new IgnoreMeException();
            }
        }
    }

    private String selectAll(YDBTable table) {
        return "SELECT " + YDBDmlCommon.names(table.getColumns()) + " FROM " + YDBDmlCommon.path(globalState, table);
    }

    private List<List<String>> rows(String sql) {
        return YDBQueries.rows(globalState, sql, readErrors);
    }

    private void compareAfter(YDBTable table, List<List<String>> expected, String reference) {
        String actual = selectAll(table);
        YDBResultComparator.assertEqual(expected, rows(actual), false, Map.of(), "before: " + reference,
                "after: " + actual, globalState);
    }

    private void checkRollback(YDBTable table) throws Exception {
        if (!globalState.getDbmsSpecificOptions().columnTableTransactions
                && table.getStoreType() == sqlancer.ydb.YDBSchema.YDBStoreType.COLUMN) {
            throw new IgnoreMeException();
        }
        String all = selectAll(table);
        List<List<String>> before = rows(all);
        List<SQLQueryAdapter> statements = new ArrayList<>();
        for (int i = globalState.getRandomly().getInteger(1, 4); i > 0; i--) {
            statements.add(YDBTransactionGenerator.randomStatement(globalState, table));
        }
        YDBTransaction tx = new YDBTransaction(statements, YDBTxMode.SERIALIZABLE_RW, false,
                YDBTransactionGenerator.statementErrors(), false);
        globalState.executeStatement(tx);
        compareAfter(table, before, all + " (" + tx.getOutcome() + ")");
    }

    private long count(YDBTable table, String predicate) throws Exception {
        return YDBQueries.count(globalState, table, predicate, readErrors);
    }

    private void execute(String sql) throws Exception {
        ExpectedErrors errors = YDBTransactionGenerator.statementErrors();
        if (!globalState.executeStatement(new YDBDmlQuery(sql, errors))) {
            throw new IgnoreMeException(); // an expected error: nothing to check
        }
    }

}
