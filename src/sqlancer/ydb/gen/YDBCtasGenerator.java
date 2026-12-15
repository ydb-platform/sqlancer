package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBBugs;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;

/**
 * <code>CREATE TABLE &lt;new&gt; (PRIMARY KEY (...)) [PARTITION BY HASH(...)] WITH (STORE = COLUMN, ...) AS SELECT
 * &lt;columns&gt; FROM &lt;existing table&gt; [WHERE ...]</code>. Only into a column table: this database rejects CTAS
 * into a row table ("CTAS statement is disabled for row-oriented tables", observed on YDB). The source is a row or a
 * column table of the schema. The key of the new table is taken from NOT NULL columns of key types, because a column
 * table refuses a nullable key column ("Nullable key column").
 */
public final class YDBCtasGenerator {

    // keeps CTAS from filling the database directory: no CTAS once the database has this many tables
    static final int MAX_TABLES = 5;

    private static final int MAX_KEY_COLUMNS = 2;
    private static final int MAX_PARTITIONS = 4;

    private YDBCtasGenerator() {
    }

    static boolean canBeKey(YDBColumn column) {
        return !column.isOptional() && column.getPrimitiveType().isKeyType();
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        if (globalState.getSchema().getDatabaseTables().size() >= MAX_TABLES) {
            throw new IgnoreMeException();
        }
        Randomly r = globalState.getRandomly();
        YDBTable source = globalState.getSchema()
                .getRandomTableOrBailout(t -> t.getColumns().stream().anyMatch(YDBCtasGenerator::canBeKey));
        List<YDBColumn> keyCandidates = source.getColumns().stream().filter(YDBCtasGenerator::canBeKey)
                .collect(Collectors.toList());
        List<YDBColumn> key = Randomly.nonEmptySubset(keyCandidates,
                r.getInteger(1, Math.min(keyCandidates.size(), MAX_KEY_COLUMNS) + 1));
        List<YDBColumn> selected = new ArrayList<>(key);
        for (YDBColumn column : source.getColumns()) {
            if (!key.contains(column) && Randomly.getBoolean()) {
                selected.add(column);
            }
        }
        StringBuilder sb = new StringBuilder("CREATE TABLE ");
        sb.append(globalState.getQuotedTablePath(globalState.getSchema().getFreeTableName()));
        sb.append(" (PRIMARY KEY (").append(names(key)).append("))");
        if (Randomly.getBoolean()) {
            sb.append(" PARTITION BY HASH(").append(names(Randomly.nonEmptySubset(key))).append(')');
        }
        sb.append(" WITH (STORE = COLUMN, AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = ")
                .append(r.getInteger(1, MAX_PARTITIONS + 1)).append(')');
        sb.append(" AS SELECT ").append(names(Randomly.nonEmptySubset(selected, selected.size())));
        sb.append(" FROM ").append(globalState.getQuotedTablePath(source.getName()));
        ExpectedErrors errors = new ExpectedErrors();
        if (Randomly.getBoolean()) {
            YDBExpressionGenerator gen = new YDBExpressionGenerator(globalState).setColumns(source.getColumns());
            // the driver sends a statement that starts with CREATE as is, so the coalesce operator written "????"
            // for the parameter parser must be "??" here
            sb.append(" WHERE ").append(YDBToStringVisitor.asString(gen.generatePredicate()).replace("????", "??"));
            YDBErrors.addExpressionErrors(errors);
        }
        if (YDBBugs.ctasFailsWithoutErrorIssue) {
            errors.addRegexString("(?s)GENERIC_ERROR.*At function: PersistableRepr");
        }
        return new SQLQueryAdapter(sb.toString(), errors, true);
    }

    private static String names(List<YDBColumn> columns) {
        return columns.stream().map(YDBColumn::getName).collect(Collectors.joining(", "));
    }

}
