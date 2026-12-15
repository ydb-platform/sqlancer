package sqlancer.ydb;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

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
     * within a group. Observed on YDB: all integers, Float and Double compare with each other; Decimal compares with
     * Decimal of any precision and scale (and with integers, which the generator does not use) but not with Float or
     * Double; String with Utf8; all date and time points with each other (Date with Timestamp64, and so on); Interval
     * with Interval64. Json and JsonDocument are not comparable at all.
     */
    public enum YDBComparisonGroup {
        NUMERIC, //
        DECIMAL, //
        STRING, //
        BOOL, //
        TIMESTAMP, //
        INTERVAL, //
        NONE
    }

    /**
     * What the expression generator may do with a type besides comparing it: which arithmetic, which functions.
     */
    public enum YDBTypeKind {
        SIGNED, //
        UNSIGNED, //
        FLOATING, //
        DECIMAL, //
        BOOL, //
        STRING, //
        JSON, //
        DATE, //
        INTERVAL
    }

    /**
     * The primitive YQL types the provider generates. A new type is a new constant here, a literal in
     * {@link sqlancer.ydb.ast.YDBConstant} and a branch in {@link sqlancer.ydb.gen.YDBExpressionGenerator}.
     *
     * <p>
     * Where a type may be used is data here, checked on YDB: every type may be a column of both row and column tables;
     * Float, Double, Json and JsonDocument may not be a key column of either ("Column k has wrong key type Double" for
     * a row table, "Type 'Double' specified for column 'k' is not supported as primary key" for a column table). The
     * other types may be a key column and a PARTITION BY HASH column of both.
     * </p>
     */
    public enum YDBDataType {

        INT8("Int8", YDBComparisonGroup.NUMERIC, YDBTypeKind.SIGNED, true, true, true), //
        INT16("Int16", YDBComparisonGroup.NUMERIC, YDBTypeKind.SIGNED, true, true, true), //
        INT32("Int32", YDBComparisonGroup.NUMERIC, YDBTypeKind.SIGNED, true, true, true), //
        INT64("Int64", YDBComparisonGroup.NUMERIC, YDBTypeKind.SIGNED, true, true, true), //
        UINT8("Uint8", YDBComparisonGroup.NUMERIC, YDBTypeKind.UNSIGNED, true, true, true), //
        UINT16("Uint16", YDBComparisonGroup.NUMERIC, YDBTypeKind.UNSIGNED, true, true, true), //
        UINT32("Uint32", YDBComparisonGroup.NUMERIC, YDBTypeKind.UNSIGNED, true, true, true), //
        UINT64("Uint64", YDBComparisonGroup.NUMERIC, YDBTypeKind.UNSIGNED, true, true, true), //
        FLOAT("Float", YDBComparisonGroup.NUMERIC, YDBTypeKind.FLOATING, true, false, false), //
        DOUBLE("Double", YDBComparisonGroup.NUMERIC, YDBTypeKind.FLOATING, true, false, false), //
        // the SDK prints the parameters with a space
        DECIMAL_22_9("Decimal(22,9)", "Decimal(22, 9)", YDBComparisonGroup.DECIMAL, YDBTypeKind.DECIMAL, true, true,
                true), //
        DECIMAL_35_10("Decimal(35,10)", "Decimal(35, 10)", YDBComparisonGroup.DECIMAL, YDBTypeKind.DECIMAL, true, true,
                true), //
        BOOL("Bool", YDBComparisonGroup.BOOL, YDBTypeKind.BOOL, true, true, true), //
        // the YDB SDK (and the JDBC driver) name String "Bytes" and Utf8 "Text"
        STRING("String", "Bytes", YDBComparisonGroup.STRING, YDBTypeKind.STRING, true, true, true), //
        UTF8("Utf8", "Text", YDBComparisonGroup.STRING, YDBTypeKind.STRING, true, true, true), //
        JSON("Json", YDBComparisonGroup.NONE, YDBTypeKind.JSON, true, false, false), //
        JSON_DOCUMENT("JsonDocument", YDBComparisonGroup.NONE, YDBTypeKind.JSON, true, false, false), //
        DATE("Date", YDBComparisonGroup.TIMESTAMP, YDBTypeKind.DATE, true, true, true), //
        DATETIME("Datetime", YDBComparisonGroup.TIMESTAMP, YDBTypeKind.DATE, true, true, true), //
        TIMESTAMP("Timestamp", YDBComparisonGroup.TIMESTAMP, YDBTypeKind.DATE, true, true, true), //
        INTERVAL("Interval", YDBComparisonGroup.INTERVAL, YDBTypeKind.INTERVAL, true, true, true), //
        DATE32("Date32", YDBComparisonGroup.TIMESTAMP, YDBTypeKind.DATE, true, true, true), //
        DATETIME64("Datetime64", YDBComparisonGroup.TIMESTAMP, YDBTypeKind.DATE, true, true, true), //
        TIMESTAMP64("Timestamp64", YDBComparisonGroup.TIMESTAMP, YDBTypeKind.DATE, true, true, true), //
        INTERVAL64("Interval64", YDBComparisonGroup.INTERVAL, YDBTypeKind.INTERVAL, true, true, true);

        private final String yqlName;
        private final String sdkName;
        private final YDBComparisonGroup comparisonGroup;
        private final YDBTypeKind kind;
        private final boolean columnTableColumn;
        private final boolean rowKey;
        private final boolean columnKey;

        YDBDataType(String yqlName, YDBComparisonGroup comparisonGroup, YDBTypeKind kind, boolean columnTableColumn,
                boolean rowKey, boolean columnKey) {
            this(yqlName, yqlName, comparisonGroup, kind, columnTableColumn, rowKey, columnKey);
        }

        YDBDataType(String yqlName, String sdkName, YDBComparisonGroup comparisonGroup, YDBTypeKind kind,
                boolean columnTableColumn, boolean rowKey, boolean columnKey) {
            this.yqlName = yqlName;
            this.sdkName = sdkName;
            this.comparisonGroup = comparisonGroup;
            this.kind = kind;
            this.columnTableColumn = columnTableColumn;
            this.rowKey = rowKey;
            this.columnKey = columnKey;
        }

        public String getYqlName() {
            return yqlName;
        }

        public String getSdkName() {
            return sdkName;
        }

        public int getDecimalPrecision() {
            return Integer.parseInt(yqlName.substring(yqlName.indexOf('(') + 1, yqlName.indexOf(',')));
        }

        public int getDecimalScale() {
            return Integer.parseInt(yqlName.substring(yqlName.indexOf(',') + 1, yqlName.indexOf(')')));
        }

        /**
         * Whether the type may be a primary key column (and so a PARTITION BY HASH column) of both row and column
         * tables.
         *
         * @return whether the type may be part of the key
         */
        public boolean isKeyType() {
            return rowKey && isColumnKey();
        }

        public boolean isKeyType(YDBStoreType storeType) {
            return storeType == YDBStoreType.ROW ? rowKey : isColumnKey();
        }

        private boolean isColumnKey() {
            return columnKey && !(YDBBugs.decimalKeyOnColumnTables && kind == YDBTypeKind.DECIMAL);
        }

        public boolean isColumnType(YDBStoreType storeType) {
            return storeType == YDBStoreType.ROW || columnTableColumn;
        }

        public YDBComparisonGroup getComparisonGroup() {
            return comparisonGroup;
        }

        public boolean isComparable() {
            return comparisonGroup != YDBComparisonGroup.NONE;
        }

        public YDBTypeKind getKind() {
            return kind;
        }

        /**
         * Whether the type is one of the 64-bit date types (Date32, Datetime64, Timestamp64, Interval64), whose ranges
         * are wider than those of Date, Datetime, Timestamp, Interval.
         *
         * @return whether the type is a wide date type
         */
        public boolean isWideDate() {
            return this == DATE32 || this == DATETIME64 || this == TIMESTAMP64 || this == INTERVAL64;
        }

        public static YDBDataType getRandom() {
            return Randomly.fromOptions(values());
        }

        public static YDBDataType getRandom(YDBStoreType storeType) {
            return Randomly.fromList(filter(t -> t.isColumnType(storeType)));
        }

        public static YDBDataType getRandomKeyType() {
            return Randomly.fromList(filter(YDBDataType::isKeyType));
        }

        public static YDBDataType getRandomKeyType(YDBStoreType storeType) {
            return Randomly.fromList(filter(t -> t.isKeyType(storeType)));
        }

        public static List<YDBDataType> filter(Predicate<YDBDataType> predicate) {
            List<YDBDataType> types = new ArrayList<>();
            for (YDBDataType type : values()) {
                if (predicate.test(type)) {
                    types.add(type);
                }
            }
            return types;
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
