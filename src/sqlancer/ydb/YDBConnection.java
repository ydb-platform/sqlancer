package sqlancer.ydb;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sqlancer.IgnoreMeException;
import sqlancer.SQLConnection;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import tech.ydb.core.Result;
import tech.ydb.core.Status;
import tech.ydb.core.StatusCode;
import tech.ydb.jdbc.YdbConnection;
import tech.ydb.scheme.SchemeClient;
import tech.ydb.scheme.description.Entry;
import tech.ydb.scheme.description.ListDirectoryResult;
import tech.ydb.table.SessionRetryContext;
import tech.ydb.table.TableClient;
import tech.ydb.table.description.TableDescription;
import tech.ydb.table.values.ListValue;

/**
 * The provider's JDBC connection. A statement, or the reading of its result set, that fails with a transient error of
 * the shared database (see {@link YDBErrors#isTransient}) throws IgnoreMeException, which skips the statement, the
 * oracle check or the database instead of reporting a bug. It also gives the scheme operations the provider needs and
 * plain JDBC does not have: creating and listing one directory, and describing one table.
 */
public class YDBConnection extends SQLConnection {

    private static final Pattern IDENTIFIER = Pattern.compile("`([^`]+)`");
    private final Connection connection;
    private final Map<String, YDBStoreType> stores = new LinkedHashMap<>();

    public YDBConnection(Connection connection) {
        super(connection);
        this.connection = connection;
    }

    @Override
    public Statement createStatement() throws SQLException {
        return skippingTransient(connection.createStatement(), Statement.class, "");
    }

    @Override
    public Statement prepareStatement(String sql) throws SQLException {
        return skippingTransient(connection.prepareStatement(sql), PreparedStatement.class, sql);
    }

    /**
     * Describes one table. Unlike DatabaseMetaData.getColumns, which lists the whole database to find the table, this
     * reads only the table itself.
     *
     * @param path
     *            the table, relative to the database root, as built by {@link YDBGlobalState#buildPath}
     *
     * @return the description: columns, their types and the primary key
     *
     * @throws SQLException
     *             if the table cannot be described
     */
    public TableDescription describeTable(String path) throws SQLException {
        String absolutePath = absolute(path);
        TableClient tableClient = connection.unwrap(YdbConnection.class).getCtx().getTableClient();
        Result<TableDescription> result = SessionRetryContext.create(tableClient).build()
                .supplyResult(session -> session.describeTable(absolutePath)).join();
        check(result.getStatus(), "describe table " + path);
        return result.getValue();
    }

    /**
     * Creates a directory and its parents, if they do not exist.
     *
     * @param path
     *            the directory, relative to the database root, as built by {@link YDBGlobalState#buildPath}
     *
     * @throws SQLException
     *             if the directory cannot be created
     */
    public void makeDirectories(String path) throws SQLException {
        Status status = schemeClient().makeDirectories(absolute(path)).join();
        check(status, "make directory " + path);
    }

    /**
     * Lists the tables directly in a directory; other entries (directories, topics, views and so on) are left out.
     *
     * @param path
     *            the directory, relative to the database root, as built by {@link YDBGlobalState#buildPath}
     *
     * @return the table names with their store types, empty if the directory does not exist
     *
     * @throws SQLException
     *             if the directory cannot be listed
     */
    public Map<String, YDBStoreType> listTables(String path) throws SQLException {
        Result<ListDirectoryResult> result = schemeClient().listDirectory(absolute(path)).join();
        stores.clear();
        Map<String, YDBStoreType> tables = new LinkedHashMap<>();
        if (result.getStatus().getCode() == StatusCode.SCHEME_ERROR) {
            return tables; // "Path not found"
        }
        check(result.getStatus(), "list directory " + path);
        for (Entry entry : result.getValue().getEntryChildren()) {
            switch (entry.getType()) {
            case TABLE:
                tables.put(entry.getName(), YDBStoreType.ROW);
                break;
            case COLUMN_TABLE:
                tables.put(entry.getName(), YDBStoreType.COLUMN);
                break;
            default:
                break;
            }
        }
        tables.forEach((name, store) -> stores.put(path + "/" + name, store));
        return tables;
    }

    // Generated SQL quotes every table path. A row table, an unknown identifier or no path is insufficient
    // evidence to recognise a column-store failure.
    static boolean columnOnly(String sql, Map<String, YDBStoreType> types) {
        Matcher names = IDENTIFIER.matcher(sql);
        boolean found = false;
        while (names.find()) {
            if (types.get(names.group(1)) != YDBStoreType.COLUMN) {
                return false;
            }
            found = true;
        }
        return found;
    }

    /**
     * The underlying JDBC connection, for transaction control only (autocommit, read-only, isolation, commit and
     * rollback; see {@link YDBTxMode}). Statements still go through {@link #createStatement} and
     * {@link #prepareStatement}, which skip transient errors.
     *
     * @return the driver's connection
     */
    public Connection getJdbcConnection() {
        return connection;
    }

    /**
     * BulkUpsert of rows into a table through the YDB SDK TableClient (core/recipes/ydb-sdk/bulk-upsert.md). The
     * driver's own <code>BULK UPSERT</code> statement is not used: it caches table descriptions by path and keeps the
     * old one after the table is dropped and created again ("Cannot parse BULK upsert: column c2 not found", observed
     * on YDB), which SQLancer does with every new database.
     *
     * @param path
     *            the table, relative to the database root, as built by {@link YDBGlobalState#buildPath}
     * @param rows
     *            the rows, a list of structs whose members are the written columns
     *
     * @throws SQLException
     *             if the database rejects the rows
     */
    public void bulkUpsert(String path, ListValue rows) throws SQLException {
        String absolutePath = absolute(path);
        TableClient tableClient = connection.unwrap(YdbConnection.class).getCtx().getTableClient();
        Status status = SessionRetryContext.create(tableClient).build()
                .supplyStatus(session -> session.executeBulkUpsert(absolutePath, rows)).join();
        check(status, "bulk upsert into " + path);
    }

    private SchemeClient schemeClient() throws SQLException {
        return connection.unwrap(YdbConnection.class).getCtx().getSchemeClient();
    }

    private String absolute(String path) throws SQLException {
        return connection.unwrap(YdbConnection.class).getCtx().getPrefixPath() + "/" + path;
    }

    private static void check(Status status, String operation) throws SQLException {
        if (status.isSuccess()) {
            return;
        }
        if (YDBErrors.isTransient(status.getCode())) {
            throw new IgnoreMeException();
        }
        throw new SQLException("Cannot " + operation + ": " + status);
    }

    // a result set a wrapped statement returns is wrapped too: reading it can fail with a transient error as well
    @SuppressWarnings("unchecked")
    private <T> T skippingTransient(T target, Class<T> type, String preparedSql) {
        return (T) Proxy.newProxyInstance(YDBConnection.class.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> {
                    String sql = type == Statement.class && method.getName().startsWith("execute") && args != null
                            && args.length > 0 && args[0] instanceof String ? (String) args[0] : preparedSql;
                    try {
                        Object result = method.invoke(target, args);
                        return method.getReturnType() == ResultSet.class && result != null
                                ? skippingTransient((ResultSet) result, ResultSet.class, sql) : result;
                    } catch (InvocationTargetException e) {
                        Throwable cause = e.getCause();
                        if (YDBErrors.isTransient(cause)) {
                            System.err.println("YDB transient error, skipped: " + oneLine(cause.getMessage()));
                            throw new IgnoreMeException();
                        }
                        if (YDBBugs.reportKnownError(cause, sql, columnOnly(sql, stores))) {
                            throw new IgnoreMeException();
                        }
                        throw cause;
                    }
                });
    }

    private static String oneLine(String message) {
        if (message == null) {
            return "";
        }
        String line = message.replace('\n', ' ');
        return line.length() > 300 ? line.substring(0, 300) : line;
    }

}
