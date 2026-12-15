package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * UPDATE &lt;table&gt; ON SELECT &lt;key columns&gt;, &lt;new values&gt; FROM &lt;source&gt; [WHERE ...], or UPDATE
 * &lt;table&gt; ON (&lt;columns&gt;) VALUES (...). Rows whose key is not in the table are ignored, a key repeated in
 * the input is allowed (the last row wins), and NOT NULL columns get only NOT NULL values (core/yql/reference/syntax
 * update.md, observed on YDB).
 *
 * <p>
 * The source is the table itself or another table of the same store kind; rarely (YDBDmlCommon.mixKinds) a table of the
 * other kind, which the database rejects with the mixed-store error, expected only for that statement.
 * </p>
 */
public final class YDBUpdateOnGenerator {

    private YDBUpdateOnGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        return getQuery(globalState, YDBDmlCommon.randomTable(globalState), YDBDmlCommon.mixKinds(globalState));
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState, YDBTable target, boolean mixKinds) {
        Randomly r = globalState.getRandomly();
        List<YDBColumn> nonKeys = YDBDmlCommon.nonKeyColumns(target);
        if (nonKeys.isEmpty()) {
            throw new IgnoreMeException(); // nothing to update
        }
        List<YDBColumn> columns = new ArrayList<>(YDBDmlCommon.keyColumns(target));
        columns.addAll(Randomly.nonEmptySubset(nonKeys));
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        YDBErrors.addWriteErrors(errors);
        String sql = "UPDATE " + YDBDmlCommon.path(globalState, target) + " ON ";
        if (!mixKinds && Randomly.getBooleanWithRatherLowProbability()) {
            return new YDBDmlQuery(sql + "(" + YDBDmlCommon.names(columns) + ") VALUES "
                    + YDBDmlCommon.valuesRows(r, columns, YDBDmlCommon.valuesRowCount(r)), errors);
        }
        YDBTable source = YDBDmlCommon.sourceTable(globalState, target, mixKinds);
        if (mixKinds) {
            YDBErrors.addMixedStoreWriteErrors(errors);
        }
        return new YDBDmlQuery(sql + "SELECT " + sourceList(r, columns, source) + " FROM "
                + YDBDmlCommon.path(globalState, source) + YDBDmlCommon.whereClause(globalState, source), errors);
    }

    // the select list of the source: key columns from matching source columns (so that existing keys are hit), the
    // updated columns from a matching source column or a literal
    private static String sourceList(Randomly r, List<YDBColumn> columns, YDBTable source) {
        Map<YDBColumn, YDBColumn> match = YDBDmlCommon.matchColumns(columns, source.getColumns());
        List<String> items = new ArrayList<>();
        for (YDBColumn column : columns) {
            YDBColumn from = match.get(column);
            boolean useLiteral = from == null || !column.isPrimaryKey() && Randomly.getBoolean();
            items.add((useLiteral ? YDBDmlCommon.literal(r, column) : from.getName()) + " AS " + column.getName());
        }
        return String.join(", ", items);
    }

}
