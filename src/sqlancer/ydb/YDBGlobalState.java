package sqlancer.ydb;

import java.sql.SQLException;
import java.util.regex.Pattern;

import sqlancer.SQLGlobalState;

public class YDBGlobalState extends SQLGlobalState<YDBOptions, YDBSchema> {

    // a SQLancer database or table name: a plain identifier, so that it never needs quoting or escaping
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    // one directory of the path prefix; '-' is allowed, as in common directory names
    private static final Pattern PREFIX_SEGMENT = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_-]*");

    @Override
    protected YDBSchema readSchema() throws SQLException {
        return YDBSchema.fromConnection(this);
    }

    /**
     * The directory of the current SQLancer database, relative to the YDB database root.
     *
     * @return <code>&lt;path-prefix&gt;/&lt;database name&gt;</code>
     */
    public String getDatabaseDirectory() {
        return buildPath(getDbmsSpecificOptions().pathPrefix, getDatabaseName(), null);
    }

    /**
     * The path of a table of the current SQLancer database, relative to the YDB database root.
     *
     * @param tableName
     *            the table name
     *
     * @return <code>&lt;path-prefix&gt;/&lt;database name&gt;/&lt;table name&gt;</code>
     */
    public String getTablePath(String tableName) {
        return buildPath(getDbmsSpecificOptions().pathPrefix, getDatabaseName(), tableName);
    }

    /**
     * The YQL identifier of a table of the current SQLancer database: its path in backticks.
     *
     * @param tableName
     *            the table name
     *
     * @return the quoted path, ready to be put into a statement
     */
    public String getQuotedTablePath(String tableName) {
        return quote(getTablePath(tableName));
    }

    public static String quote(String path) {
        // buildPath rejects backticks, so wrapping the path in backticks cannot be escaped from
        return "`" + path + "`";
    }

    /**
     * The only function that builds the path of a schema object. Every statement and every scheme call takes its path
     * from here, so that nothing outside <code>&lt;prefix&gt;/&lt;database&gt;</code> can be created, changed or
     * dropped. It rejects the arguments before any request is sent.
     *
     * @param prefix
     *            the directory under which the SQLancer databases live, relative to the YDB database root
     * @param databaseName
     *            the SQLancer database name
     * @param tableName
     *            the table name, or null for the path of the database directory
     *
     * @return <code>prefix/databaseName</code> or <code>prefix/databaseName/tableName</code>
     */
    public static String buildPath(String prefix, String databaseName, String tableName) {
        if (prefix == null || prefix.isEmpty()) {
            throw new IllegalArgumentException("empty YDB path prefix");
        }
        if (prefix.startsWith("/")) {
            throw new IllegalArgumentException("absolute YDB path prefix: " + prefix);
        }
        if (prefix.contains("..") || prefix.contains("`")) {
            throw new IllegalArgumentException("YDB path prefix contains '..' or a backtick: " + prefix);
        }
        for (String segment : prefix.split("/", -1)) {
            if (!PREFIX_SEGMENT.matcher(segment).matches()) {
                throw new IllegalArgumentException("invalid YDB path prefix: " + prefix);
            }
        }
        checkName(databaseName);
        String path = prefix + "/" + databaseName;
        if (tableName != null) {
            checkName(tableName);
            path += "/" + tableName;
        }
        return path;
    }

    private static void checkName(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid YDB database or table name: " + name);
        }
    }

}
