package sqlancer.ydb;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sqlancer.Randomly;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.common.query.SQLancerResultSet;
import sqlancer.common.schema.AbstractRelationalTable;
import sqlancer.common.schema.AbstractSchema;
import sqlancer.common.schema.AbstractTableColumn;
import sqlancer.common.schema.TableIndex;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.oracle.YDBOracleGenerator;
import tech.ydb.table.description.TableColumn;
import tech.ydb.table.description.TableDescription;
import tech.ydb.table.values.Type;

public class YDBSchema extends AbstractSchema<YDBGlobalState, YDBTable> {

    /**
     * Groups of types whose values YQL compares with each other without an explicit cast. Comparing values of different
     * groups is a type error (<code>Uncompatible types in compare</code>), so the expression generator only compares
     * within a group.
     */
    public enum YDBComparisonGroup {
        NUMERIC, //
        STRING, //
        BOOL, //
        TIMESTAMP
    }

    /**
     * The primitive YQL types the provider generates. A new type is a new constant here, a literal in
     * {@link sqlancer.ydb.ast.YDBConstant} and a branch in {@link sqlancer.ydb.gen.YDBExpressionGenerator}.
     */
    public enum YDBDataType {

        INT32("Int32", true, YDBComparisonGroup.NUMERIC), //
        INT64("Int64", true, YDBComparisonGroup.NUMERIC), //
        UINT64("Uint64", true, YDBComparisonGroup.NUMERIC), //
        // not a key type: "Column k has wrong key type Double" (row table), "Type 'Double' specified for column 'k' is
        // not supported as primary key" (column table), observed on YDB
        DOUBLE("Double", false, YDBComparisonGroup.NUMERIC), //
        // the YDB SDK (and the JDBC driver) name Utf8 "Text"
        UTF8("Utf8", "Text", true, YDBComparisonGroup.STRING), //
        BOOL("Bool", true, YDBComparisonGroup.BOOL), //
        TIMESTAMP("Timestamp", true, YDBComparisonGroup.TIMESTAMP);

        private final String yqlName;
        private final String sdkName;
        private final boolean keyType;
        private final YDBComparisonGroup comparisonGroup;

        YDBDataType(String yqlName, boolean keyType, YDBComparisonGroup comparisonGroup) {
            this(yqlName, yqlName, keyType, comparisonGroup);
        }

        YDBDataType(String yqlName, String sdkName, boolean keyType, YDBComparisonGroup comparisonGroup) {
            this.yqlName = yqlName;
            this.sdkName = sdkName;
            this.keyType = keyType;
            this.comparisonGroup = comparisonGroup;
        }

        public String getYqlName() {
            return yqlName;
        }

        /**
         * Whether the type may be a primary key column (and so a PARTITION BY HASH column) of both row and column
         * tables.
         *
         * @return whether the type may be part of the key
         */
        public boolean isKeyType() {
            return keyType;
        }

        public YDBComparisonGroup getComparisonGroup() {
            return comparisonGroup;
        }

        public static YDBDataType getRandom() {
            return Randomly.fromOptions(values());
        }

        public static YDBDataType getRandomKeyType() {
            List<YDBDataType> keyTypes = new ArrayList<>();
            for (YDBDataType type : values()) {
                if (type.isKeyType()) {
                    keyTypes.add(type);
                }
            }
            return Randomly.fromList(keyTypes);
        }

        public static YDBDataType fromSdkName(String name) {
            for (YDBDataType type : values()) {
                if (type.sdkName.equals(name)) {
                    return type;
                }
            }
            throw new AssertionError("unsupported YDB column type: " + name);
        }
    }

    /**
     * A column type: a primitive type, which is Optional (nullable) unless the column is NOT NULL.
     */
    public static class YDBCompositeDataType {

        private final YDBDataType primitiveType;
        private final boolean optional;

        public YDBCompositeDataType(YDBDataType primitiveType, boolean optional) {
            this.primitiveType = primitiveType;
            this.optional = optional;
        }

        public YDBDataType getPrimitiveDataType() {
            return primitiveType;
        }

        public boolean isOptional() {
            return optional;
        }

        @Override
        public String toString() {
            return optional ? primitiveType.getYqlName() + "?" : primitiveType.getYqlName();
        }
    }

    public static class YDBColumn extends AbstractTableColumn<YDBTable, YDBCompositeDataType> {

        private final boolean primaryKey;

        public YDBColumn(String name, YDBCompositeDataType type, boolean primaryKey) {
            super(name, null, type);
            this.primaryKey = primaryKey;
        }

        @Override
        public boolean isPrimaryKey() {
            return primaryKey;
        }

        public boolean isOptional() {
            return getType().isOptional();
        }

        public YDBDataType getPrimitiveType() {
            return getType().getPrimitiveDataType();
        }
    }

    public enum YDBStoreType {
        ROW, //
        COLUMN
    }

    public static class YDBTable extends AbstractRelationalTable<YDBColumn, TableIndex, YDBGlobalState> {

        private final String path;
        private final YDBStoreType storeType;

        public YDBTable(String name, String path, List<YDBColumn> columns, YDBStoreType storeType) {
            super(name, columns, new ArrayList<>(), false);
            this.path = path;
            this.storeType = storeType;
        }

        /**
         * The table path relative to the database root, as built by {@link YDBGlobalState#buildPath}.
         *
         * @return the path, without quotes
         */
        public String getPath() {
            return path;
        }

        public YDBStoreType getStoreType() {
            return storeType;
        }

        /**
         * The number of rows of the table, read once. The default implementation reads <code>FROM name</code> without
         * the database directory and turns every error into a skip; here a transient status still skips (through
         * {@link YDBConnection}), and any other error is reported.
         *
         * @param globalState
         *            the state with the connection
         *
         * @return the number of rows
         */
        @Override
        public long getNrRows(YDBGlobalState globalState) {
            if (rowCount == NO_ROW_COUNT_AVAILABLE) {
                SQLQueryAdapter q = new SQLQueryAdapter("SELECT COUNT(*) FROM " + YDBGlobalState.quote(path));
                try (SQLancerResultSet rs = q.executeAndGet(globalState)) {
                    if (rs == null || !rs.next()) {
                        throw new AssertionError(q.getQueryString());
                    }
                    rowCount = rs.getLong(1);
                } catch (SQLException e) {
                    throw new AssertionError(q.getQueryString(), e);
                }
            }
            return rowCount;
        }
    }

    public YDBSchema(List<YDBTable> databaseTables) {
        super(databaseTables);
    }

    /**
     * Reads the tables of the current SQLancer database directory only.
     *
     * @param state
     *            the global state with the connection and the directory of the database
     *
     * @return the schema
     *
     * @throws SQLException
     *             if listing the directory or describing a table fails
     */
    public static YDBSchema fromConnection(YDBGlobalState state) throws SQLException {
        YDBConnection con = (YDBConnection) state.getConnection();
        List<YDBTable> tables = new ArrayList<>();
        for (Map.Entry<String, YDBStoreType> entry : con.listTables(state.getDatabaseDirectory()).entrySet()) {
            if (entry.getKey().endsWith(YDBOracleGenerator.TWIN_SUFFIX)) {
                continue; // the copies of the TWIN oracle are not tables of the generated database
            }
            String path = state.getTablePath(entry.getKey());
            List<YDBColumn> columns = getColumns(con.describeTable(path));
            YDBTable table = new YDBTable(entry.getKey(), path, columns, entry.getValue());
            for (YDBColumn column : columns) {
                column.setTable(table);
            }
            tables.add(table);
        }
        return new YDBSchema(tables);
    }

    private static List<YDBColumn> getColumns(TableDescription description) {
        Set<String> keyColumns = new HashSet<>(description.getPrimaryKeys());
        List<YDBColumn> columns = new ArrayList<>();
        for (TableColumn column : description.getColumns()) {
            Type type = column.getType();
            boolean optional = type.getKind() == Type.Kind.OPTIONAL;
            YDBDataType primitiveType = YDBDataType.fromSdkName((optional ? type.unwrapOptional() : type).toString());
            columns.add(new YDBColumn(column.getName(), new YDBCompositeDataType(primitiveType, optional),
                    keyColumns.contains(column.getName())));
        }
        return columns;
    }

}
