package sqlancer.ydb.gen;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBBugs;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;

/**
 * Column changes (core/yql/reference/syntax/alter_table/columns.md): ADD COLUMN and DROP COLUMN for row and column
 * tables, ALTER COLUMN SET COMPRESSION and SET ENCODING for column tables only.
 */
public final class YDBAlterColumnGenerator {

    // keeps repeated ADD COLUMN from growing a table without bound
    private static final int MAX_COLUMNS = 10;

    // _includes/column_option_list_alter.md: zstd levels 0..22
    private static final int MAX_ZSTD_LEVEL = 22;

    private YDBAlterColumnGenerator() {
    }

    /**
     * ADD COLUMN with a free name (a name of a dropped column may come back, with another type). A row table may get a
     * NOT NULL column with a DEFAULT; a column table may not ("Default values are not supported in column tables"), so
     * its new column is Optional, sometimes with COMPRESSION or ENCODING.
     *
     * @param globalState
     *            the state
     *
     * @return the statement
     */
    public static SQLQueryAdapter addColumn(YDBGlobalState globalState) {
        YDBTable table = globalState.getSchema()
                .getRandomTableOrBailout(t -> t.getColumns().size() < MAX_COLUMNS && !isCrashingColumnTable(t));
        YDBDataType type = YDBDataType.getRandom();
        StringBuilder sb = new StringBuilder(alterTable(globalState, table));
        sb.append(" ADD COLUMN ").append(table.getFreeColumnName()).append(' ').append(type.getYqlName());
        if (table.getStoreType() == YDBStoreType.ROW) {
            if (Randomly.getBoolean()) {
                sb.append(" NOT NULL DEFAULT ").append(YDBToStringVisitor
                        .asString(YDBExpressionGenerator.generateLiteral(globalState.getRandomly(), type)));
            }
        } else {
            if (Randomly.getBooleanWithRatherLowProbability()) {
                sb.append(' ').append(compression(globalState));
            }
            if (Randomly.getBooleanWithRatherLowProbability()) {
                sb.append(' ').append(encoding(type));
            }
        }
        return new SQLQueryAdapter(sb.toString(), errors(), true);
    }

    /**
     * DROP COLUMN of a non-key column: key columns cannot be dropped ("Key column drop is not supported"). The last
     * non-key column may be dropped, the table keeps its key.
     *
     * @param globalState
     *            the state
     *
     * @return the statement
     */
    public static SQLQueryAdapter dropColumn(YDBGlobalState globalState) {
        YDBTable table = globalState.getSchema().getRandomTableOrBailout(
                t -> !isCrashingColumnTable(t) && t.getColumns().stream().anyMatch(c -> !c.isPrimaryKey()));
        YDBColumn column = table.getRandomColumnOrBailout(c -> !c.isPrimaryKey());
        return new SQLQueryAdapter(alterTable(globalState, table) + " DROP COLUMN " + column.getName(), errors(), true);
    }

    private static boolean isCrashingColumnTable(YDBTable table) {
        return YDBBugs.alterColumnOfColumnTables && table.getStoreType() == YDBStoreType.COLUMN;
    }

    /**
     * ALTER COLUMN SET COMPRESSION, column tables only (row tables refuse it: "Column Compression is not supported in
     * row tables. Use COLUMN FAMILY"). Key columns are allowed.
     *
     * @param globalState
     *            the state
     *
     * @return the statement
     */
    public static SQLQueryAdapter setCompression(YDBGlobalState globalState) {
        if (YDBBugs.columnCompressionOrEncodingChange) {
            throw new IgnoreMeException();
        }
        YDBTable table = columnTable(globalState);
        YDBColumn column = table.getRandomColumn();
        return new SQLQueryAdapter(alterTable(globalState, table) + " ALTER COLUMN " + column.getName() + " SET "
                + compression(globalState), errors(), false);
    }

    /**
     * ALTER COLUMN SET ENCODING, column tables only (row tables: "Column encoding is supported only for column
     * tables"): DICT, OFF or the default.
     *
     * @param globalState
     *            the state
     *
     * @return the statement
     */
    public static SQLQueryAdapter setEncoding(YDBGlobalState globalState) {
        if (YDBBugs.columnCompressionOrEncodingChange) {
            throw new IgnoreMeException();
        }
        YDBTable table = columnTable(globalState);
        YDBColumn column = table.getRandomColumnOrBailout(c -> supportsDictionary(c.getPrimitiveType()));
        return new SQLQueryAdapter(alterTable(globalState, table) + " ALTER COLUMN " + column.getName() + " SET "
                + encoding(column.getPrimitiveType()), errors(), false);
    }

    /**
     * Whether ENCODING(DICT) applies to the type: comparable types only (_includes/column_option_list_alter.md: not
     * Json, JsonDocument, Yson).
     *
     * @param type
     *            the column type
     *
     * @return whether the encoding may be set on such a column
     */
    static boolean supportsDictionary(YDBDataType type) {
        switch (type) {
        case INT32:
        case INT64:
        case UINT64:
        case DOUBLE:
        case UTF8:
        case BOOL:
        case TIMESTAMP:
            return true;
        default:
            return false;
        }
    }

    static YDBTable columnTable(YDBGlobalState globalState) {
        return globalState.getSchema().getRandomTableOrBailout(t -> t.getStoreType() == YDBStoreType.COLUMN);
    }

    // _includes/column_option_list_alter.md: off, lz4 or zstd; level only for zstd; no arguments is the default (lz4)
    private static String compression(YDBGlobalState globalState) {
        switch (Randomly.fromOptions(0, 1, 2, 3, 4)) {
        case 0:
            return "COMPRESSION()";
        case 1:
            return "COMPRESSION(algorithm=off)";
        case 2:
            return "COMPRESSION(algorithm=lz4)";
        case 3:
            return "COMPRESSION(algorithm=zstd)";
        default:
            return "COMPRESSION(algorithm=zstd, level=" + globalState.getRandomly().getInteger(0, MAX_ZSTD_LEVEL + 1)
                    + ")";
        }
    }

    private static String encoding(YDBDataType type) {
        if (!supportsDictionary(type)) {
            return Randomly.fromOptions("ENCODING(OFF)", "ENCODING()");
        }
        return Randomly.fromOptions("ENCODING(DICT)", "ENCODING(OFF)", "ENCODING()");
    }

    private static String alterTable(YDBGlobalState globalState, YDBTable table) {
        return "ALTER TABLE " + globalState.getQuotedTablePath(table.getName());
    }

    private static ExpectedErrors errors() {
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addAlterTableErrors(errors);
        return errors;
    }

}
