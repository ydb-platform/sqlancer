package sqlancer.ydb.gen;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.IgnoreMeException;
import sqlancer.Main;
import sqlancer.Randomly;
import sqlancer.SQLConnection;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import tech.ydb.jdbc.YdbStatement;

/**
 * Statements that change neither data nor schema: <code>ANALYZE &lt;table&gt; [(&lt;columns&gt;)]</code>
 * (core/yql/reference/syntax/analyze.md) and
 * <code>ALTER TABLE ... COMPACT [WITH (CASCADE = ..., PARALLEL = ...)]</code>
 * (core/yql/reference/syntax/alter_table/compact.md). ANALYZE runs on row and column tables, COMPACT only on row
 * tables, as the documentation describes.
 */
public final class YDBMaintenanceGenerator {

    // compact.md: PARALLEL is a positive integer; small, the database is shared
    private static final int MAX_PARALLEL = 4;

    private YDBMaintenanceGenerator() {
    }

    public static SQLQueryAdapter analyze(YDBGlobalState globalState) {
        YDBTable table = globalState.getSchema().getRandomTable();
        StringBuilder sb = new StringBuilder("ANALYZE ");
        sb.append(globalState.getQuotedTablePath(table.getName()));
        if (Randomly.getBoolean()) {
            sb.append(" (").append(Randomly.nonEmptySubset(table.getColumns()).stream().map(YDBColumn::getName)
                    .collect(Collectors.joining(", "))).append(')');
        }
        if (Randomly.getBooleanWithSmallProbability()) {
            // analyze.md: a Double in (0, 1]; sampling is switched off on this database, an expected error
            sb.append(" SAMPLE ").append(Randomly.fromOptions("0.1", "0.5", "1"));
        }
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addAnalyzeErrors(errors);
        return new SchemeQuery(sb.toString(), errors);
    }

    // row tables only: compact.md describes ALTER TABLE ... COMPACT for row tables; on a column table it is accepted,
    // but database nodes were lost while such a COMPACT was in flight, so it is not sent
    public static SQLQueryAdapter compact(YDBGlobalState globalState) {
        YDBTable table = globalState.getSchema().getRandomTableOrBailout(t -> t.getStoreType() == YDBStoreType.ROW);
        StringBuilder sb = new StringBuilder("ALTER TABLE ");
        sb.append(globalState.getQuotedTablePath(table.getName())).append(" COMPACT");
        List<String> options = new ArrayList<>();
        if (Randomly.getBoolean()) {
            options.add("CASCADE = " + Randomly.fromOptions("TRUE", "FALSE"));
        }
        if (Randomly.getBoolean()) {
            options.add("PARALLEL = " + globalState.getRandomly().getInteger(1, MAX_PARALLEL + 1));
        }
        if (!options.isEmpty()) {
            sb.append(" WITH (").append(String.join(", ", Randomly.nonEmptySubset(options, options.size())))
                    .append(')');
        }
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addCompactErrors(errors);
        return new SQLQueryAdapter(sb.toString(), errors, false);
    }

    /**
     * A statement sent as a scheme query. The JDBC driver does not recognise ANALYZE as a scheme statement and runs it
     * in a transaction, which the database refuses ("Scheme operations cannot be executed inside transaction");
     * <code>YdbStatement.executeSchemeQuery</code> sends it as a scheme query.
     */
    private static final class SchemeQuery extends SQLQueryAdapter {

        private static final long serialVersionUID = 1L;

        SchemeQuery(String query, ExpectedErrors errors) {
            super(query, errors, false);
        }

        @Override
        protected <G extends sqlancer.GlobalState<?, ?, SQLConnection>> boolean internalExecute(
                SQLConnection connection, boolean reportException, String... fills) throws SQLException {
            try (Statement s = connection.createStatement()) {
                s.unwrap(YdbStatement.class).executeSchemeQuery(getUnterminatedQueryString());
                Main.nrSuccessfulActions.addAndGet(1);
                return true;
            } catch (SQLException e) {
                // the unwrapped statement bypasses YDBConnection's proxy, so transient errors are checked here
                if (YDBErrors.isTransient(e)) {
                    throw new IgnoreMeException();
                }
                Main.nrUnsuccessfulActions.addAndGet(1);
                if (reportException) {
                    checkException(e);
                }
                return false;
            }
        }
    }

}
