package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.List;

import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;

/**
 * CREATE TABLE of a row or a column table (WITH (STORE = COLUMN)).
 *
 * <p>
 * The primary key has one or two NOT NULL columns of a key type (YDBDataType.isKeyType), in both kinds of table: a
 * column table requires NOT NULL key columns ("Nullable key column", core/concepts/datamodel/_includes/table.md), and
 * row tables follow the same rule for uniformity. The other columns are randomly Optional or NOT NULL. A column table
 * is partitioned by PARTITION BY HASH over a subset of the key, with a small AUTO_PARTITIONING_MIN_PARTITIONS_COUNT
 * (the default is 64 partitions, too heavy for a shared database).
 * </p>
 */
public final class YDBTableGenerator {

    private static final int MAX_COLUMNS = 6;
    private static final int MAX_KEY_COLUMNS = 2;
    private static final int MAX_COLUMN_TABLE_PARTITIONS = 4;

    private YDBTableGenerator() {
    }

    private static final class ColumnDefinition {
        final String name;
        final YDBDataType type;
        final boolean notNull;

        ColumnDefinition(String name, YDBDataType type, boolean notNull) {
            this.name = name;
            this.type = type;
            this.notNull = notNull;
        }
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        Randomly r = globalState.getRandomly();
        String tableName = globalState.getSchema().getFreeTableName();
        boolean columnTable = Randomly.getPercentage() < globalState.getDbmsSpecificOptions().columnTableProbability;
        YDBStoreType storeType = columnTable ? YDBStoreType.COLUMN : YDBStoreType.ROW;

        int nrColumns = r.getInteger(1, MAX_COLUMNS + 1);
        int nrKeyColumns = r.getInteger(1, Math.min(nrColumns, MAX_KEY_COLUMNS) + 1);
        List<ColumnDefinition> columns = new ArrayList<>();
        List<String> keyColumns = new ArrayList<>();
        for (int i = 0; i < nrColumns; i++) {
            String name = "c" + i;
            if (i < nrKeyColumns) {
                columns.add(new ColumnDefinition(name, YDBDataType.getRandomKeyType(storeType), true));
                keyColumns.add(name);
            } else {
                columns.add(new ColumnDefinition(name, YDBDataType.getRandom(storeType), Randomly.getBoolean()));
            }
        }

        StringBuilder sb = new StringBuilder("CREATE TABLE ");
        sb.append(globalState.getQuotedTablePath(tableName));
        sb.append(" (");
        for (ColumnDefinition column : columns) {
            sb.append(column.name).append(' ').append(column.type.getYqlName());
            if (column.notNull) {
                sb.append(" NOT NULL");
            }
            sb.append(", ");
        }
        List<String> primaryKey = Randomly.nonEmptySubset(keyColumns, keyColumns.size());
        sb.append("PRIMARY KEY (").append(String.join(", ", primaryKey)).append("))");
        List<String> options = YDBTableOptions.getOptions(r, columnTable ? YDBStoreType.COLUMN : YDBStoreType.ROW,
                primaryKey.get(0), columns.get(keyColumns.indexOf(primaryKey.get(0))).type);
        if (columnTable) {
            sb.append(" PARTITION BY HASH(").append(String.join(", ", Randomly.nonEmptySubset(keyColumns))).append(")");
            sb.append(" WITH (STORE = COLUMN, AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = ")
                    .append(r.getInteger(1, MAX_COLUMN_TABLE_PARTITIONS + 1));
            options.forEach(o -> sb.append(", ").append(o));
            sb.append(")");
        } else if (!options.isEmpty()) {
            sb.append(" WITH (").append(String.join(", ", options)).append(")");
        }
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addCreateTableErrors(errors);
        return new SQLQueryAdapter(sb.toString(), errors, true);
    }

}
