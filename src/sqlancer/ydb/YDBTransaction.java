package sqlancer.ydb;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import sqlancer.GlobalState;
import sqlancer.IgnoreMeException;
import sqlancer.Main;
import sqlancer.SQLConnection;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;

/**
 * Several statements in one explicit JDBC transaction, executed as one SQLancer statement: the mode is set
 * ({@link YDBTxMode#apply}), autocommit is turned off, the statements run in order, then COMMIT or ROLLBACK. The
 * connection is put back into autocommit serializable read-write in a finally block ({@link YDBTxMode#restore}), also
 * after an error or IgnoreMeException.
 *
 * <p>
 * The first statement that fails ends the transaction: YDB has already invalidated it (a later COMMIT does nothing,
 * observed on YDB), so the rest is not sent and the transaction is rolled back. Expected errors are given by the
 * caller: those of the statements plus the transaction-level ones (mixed row/column writes, a write in a read-only
 * mode), which only such transactions get. A transaction marked <code>mustFail</code> (built to be rejected) whose
 * statements all succeed is reported.
 * </p>
 *
 * <p>
 * The log shows the boundaries, the mode (with the JDBC calls that select it), the planned end and, after execution,
 * the outcome.
 * </p>
 */
public class YDBTransaction extends SQLQueryAdapter {

    private static final long serialVersionUID = 1L;

    private final List<String> statements;
    private final YDBTxMode mode;
    private final boolean commit;
    private final boolean mustFail;
    private String outcome = "not executed";

    /**
     * A transaction.
     *
     * @param statements
     *            the statements, in order
     * @param mode
     *            the transaction mode
     * @param commit
     *            COMMIT at the end if true, ROLLBACK otherwise
     * @param errors
     *            the expected errors of every statement in it plus the transaction-level ones
     * @param mustFail
     *            whether YDB must reject one of its statements (success is then reported)
     */
    public YDBTransaction(List<SQLQueryAdapter> statements, YDBTxMode mode, boolean commit, ExpectedErrors errors,
            boolean mustFail) {
        super(text(texts(statements), mode, commit), errors, false, false);
        this.statements = texts(statements);
        this.mode = mode;
        this.commit = commit;
        this.mustFail = mustFail;
    }

    private static List<String> texts(List<SQLQueryAdapter> statements) {
        List<String> texts = new ArrayList<>();
        for (SQLQueryAdapter statement : statements) {
            texts.add(statement.getUnterminatedQueryString());
        }
        return texts;
    }

    private static String text(List<String> statements, YDBTxMode mode, boolean commit) {
        StringBuilder sb = new StringBuilder("-- BEGIN TRANSACTION ").append(mode.describe())
                .append(", setAutoCommit(false)\n");
        for (String statement : statements) {
            sb.append(statement).append(";\n");
        }
        sb.append(commit ? "COMMIT;" : "ROLLBACK;");
        return sb.toString();
    }

    @Override
    public String getQueryString() {
        return text(statements, mode, commit) + "\n-- transaction outcome: " + outcome;
    }

    public String getOutcome() {
        return outcome;
    }

    @Override
    public <G extends GlobalState<?, ?, SQLConnection>> boolean execute(G globalState, boolean reportException,
            String... fills) throws SQLException {
        try {
            return run((YDBConnection) globalState.getConnection(), reportException);
        } finally {
            if (globalState.getOptions().logEachSelect()) {
                globalState.getLogger().writeCurrent("-- transaction outcome: " + outcome);
            }
        }
    }

    private boolean run(YDBConnection connection, boolean reportException) throws SQLException {
        Connection jdbc = connection.getJdbcConnection();
        try {
            mode.apply(jdbc);
            jdbc.setAutoCommit(false);
            for (int i = 0; i < statements.size(); i++) {
                // stays the outcome if the statement throws IgnoreMeException (a transient error or known bug);
                // overwritten
                // otherwise
                outcome = "skipped: transient error or known bug in statement " + (i + 1);
                try (Statement s = connection.createStatement()) {
                    s.execute(statements.get(i));
                } catch (SQLException e) {
                    outcome = "statement " + (i + 1) + " failed, transaction rolled back: " + oneLine(e);
                    return failed(e, reportException);
                }
            }
            try {
                if (commit) {
                    jdbc.commit();
                } else {
                    jdbc.rollback();
                }
            } catch (SQLException e) {
                if (YDBErrors.isTransient(e)) {
                    outcome = "skipped: transient error at " + (commit ? "COMMIT" : "ROLLBACK");
                    throw new IgnoreMeException();
                }
                outcome = (commit ? "COMMIT" : "ROLLBACK") + " failed: " + oneLine(e);
                return failed(e, reportException);
            }
            outcome = commit ? "committed" : "rolled back";
            if (mustFail) {
                throw new AssertionError(
                        "YDB accepted every statement of a transaction it must reject: " + getQueryString());
            }
            Main.nrSuccessfulActions.addAndGet(1);
            return true;
        } finally {
            YDBTxMode.restore(jdbc);
        }
    }

    private boolean failed(SQLException e, boolean reportException) {
        Main.nrUnsuccessfulActions.addAndGet(1);
        if (reportException) {
            checkException(e);
            System.err.println("YDB expected error: transaction " + mode + " | " + outcome);
        }
        return false;
    }

    private static String oneLine(Exception e) {
        String message = String.valueOf(e.getMessage()).replace('\n', ' ');
        int status = message.indexOf("Status{");
        return status >= 0 ? message.substring(status) : message;
    }

}
