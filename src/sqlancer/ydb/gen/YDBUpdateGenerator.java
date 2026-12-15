package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.List;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;

/**
 * UPDATE &lt;table&gt; SET &lt;column&gt; = &lt;value of the column type&gt;, ... [WHERE &lt;predicate&gt;].
 *
 * <p>
 * Key columns never appear in SET: "Cannot update primary key column" (observed on YDB). A NOT NULL column only gets a
 * non-NULL literal, because an Optional value (a NULL literal or an Optional column) is rejected with "Can't set NULL
 * or optional value to not null column". An Optional column also gets expressions over the table's columns of the same
 * type.
 * </p>
 */
public final class YDBUpdateGenerator {

    private YDBUpdateGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        return getQuery(globalState, YDBDmlCommon.randomTable(globalState));
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState, YDBTable table) {
        List<YDBColumn> updatable = YDBDmlCommon.nonKeyColumns(table);
        if (updatable.isEmpty()) {
            throw new IgnoreMeException(); // every column is part of the key
        }
        List<String> assignments = new ArrayList<>();
        for (YDBColumn column : Randomly.nonEmptySubset(updatable)) {
            assignments.add(column.getName() + " = " + value(globalState, table, column));
        }
        String sql = "UPDATE " + YDBDmlCommon.path(globalState, table) + " SET " + String.join(", ", assignments)
                + YDBDmlCommon.whereClause(globalState, table);
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        YDBErrors.addWriteErrors(errors);
        return new YDBDmlQuery(sql, errors);
    }

    private static String value(YDBGlobalState globalState, YDBTable table, YDBColumn column) {
        if (column.isOptional() && Randomly.getBoolean()) {
            YDBExpressionGenerator gen = new YDBExpressionGenerator(globalState);
            gen.setColumns(table.getColumns());
            return YDBToStringVisitor.asString(gen.generateExpression(column.getPrimitiveType()));
        }
        return YDBDmlCommon.literal(globalState.getRandomly(), column);
    }

}
