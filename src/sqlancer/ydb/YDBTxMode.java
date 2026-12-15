package sqlancer.ydb;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * The YDB transaction modes and how the JDBC driver (ydb-jdbc-driver 2.4.2, Query Service executor) is told to use
 * them. Sources: core/recipes/ydb-sdk/tx-control.md (JDBC: modes go through setAutoCommit, setReadOnly and
 * setTransactionIsolation), the driver's tech.ydb.jdbc.YdbConst (ONLINE_CONSISTENT_READ_ONLY = 16,
 * STALE_CONSISTENT_READ_ONLY = 32) and QueryServiceExecutor.txMode(level, readOnly), checked on YDB.
 *
 * <p>
 * Driver quirk: setTransactionIsolation with a read-only level (16, 17, 32) also turns read-only on, and it stays on
 * after the level is set back to 8 until setReadOnly(false). So {@link #restore} sets the level first and read-only
 * second, and {@link #apply} sets read-only first.
 * </p>
 */
public enum YDBTxMode {

    SERIALIZABLE_RW(false, Connection.TRANSACTION_SERIALIZABLE), //
    SNAPSHOT_RO(true, Connection.TRANSACTION_SERIALIZABLE), //
    ONLINE_RO(true, 16), // YdbConst.ONLINE_CONSISTENT_READ_ONLY
    STALE_RO(true, 32); // YdbConst.STALE_CONSISTENT_READ_ONLY

    private final boolean readOnly;
    private final int isolation;

    YDBTxMode(boolean readOnly, int isolation) {
        this.readOnly = readOnly;
        this.isolation = isolation;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    /**
     * Whether the mode can read column tables. Online and stale read-only cannot: "Read from column-oriented tables is
     * not supported in Online Read-Only or Stale Read-Only transaction modes" (core/concepts/_includes/transactions.md,
     * observed on YDB), so they are only used on row tables.
     *
     * @return whether column tables may be read in this mode
     */
    public boolean canReadColumnTables() {
        return this == SERIALIZABLE_RW || this == SNAPSHOT_RO;
    }

    /**
     * Switches the connection to this mode. The connection must not be inside a transaction.
     *
     * @param connection
     *            the driver's connection
     *
     * @throws SQLException
     *             if the driver rejects the mode
     */
    public void apply(Connection connection) throws SQLException {
        connection.setReadOnly(readOnly);
        connection.setTransactionIsolation(isolation);
    }

    /**
     * A one-line description for the logs: the mode and the JDBC calls that select it.
     *
     * @return the description
     */
    public String describe() {
        return name() + " (JDBC: setReadOnly(" + readOnly + "), setTransactionIsolation(" + isolation + "))";
    }

    /**
     * Puts the connection back into the state every other action expects: no open transaction, autocommit, serializable
     * read-write. Called in finally blocks, also after errors and IgnoreMeException.
     *
     * @param connection
     *            the driver's connection
     *
     * @throws SQLException
     *             if the connection cannot be restored
     */
    public static void restore(Connection connection) throws SQLException {
        if (!connection.getAutoCommit()) {
            try {
                connection.rollback();
            } catch (SQLException e) {
                // the transaction is already gone (failed or committed); the calls below still reset the state
            }
            connection.setAutoCommit(true);
        }
        connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
        connection.setReadOnly(false);
    }

}
