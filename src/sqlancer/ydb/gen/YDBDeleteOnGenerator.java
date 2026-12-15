package sqlancer.ydb.gen;

import java.util.List;
import java.util.Map;

import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * DELETE FROM &lt;table&gt; ON SELECT &lt;key columns&gt; FROM &lt;source&gt; [WHERE ...], or DELETE FROM &lt;table&gt;
 * ON (&lt;key columns&gt;) VALUES (...). Keys that are not in the table and repeated keys are allowed
 * (core/yql/reference/syntax/delete.md, observed on YDB). The source is the table itself, another table of the same
 * kind whose columns match the key by type, or rarely a table of the other kind (mixed-store error, expected only
 * then).
 */
public final class YDBDeleteOnGenerator {

    private YDBDeleteOnGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        return getQuery(globalState, YDBDmlCommon.randomTable(globalState), YDBDmlCommon.mixKinds(globalState));
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState, YDBTable target, boolean mixKinds) {
        Randomly r = globalState.getRandomly();
        List<YDBColumn> keys = YDBDmlCommon.keyColumns(target);
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        String sql = "DELETE FROM " + YDBDmlCommon.path(globalState, target) + " ON ";
        if (!mixKinds && Randomly.getBooleanWithRatherLowProbability()) {
            return new YDBDmlQuery(sql + "(" + YDBDmlCommon.names(keys) + ") VALUES "
                    + YDBDmlCommon.valuesRows(r, keys, YDBDmlCommon.valuesRowCount(r)), errors);
        }
        YDBTable source = YDBDmlCommon.sourceTable(globalState, target, mixKinds);
        Map<YDBColumn, YDBColumn> match = YDBDmlCommon.matchColumns(keys, source.getColumns());
        if (match.size() != keys.size()) {
            source = target; // the source cannot provide every key column
            match = YDBDmlCommon.matchColumns(keys, source.getColumns());
        } else if (mixKinds) {
            YDBErrors.addMixedStoreWriteErrors(errors);
        }
        return new YDBDmlQuery(
                sql + "SELECT " + YDBDmlCommon.selectList(r, keys, match) + " FROM "
                        + YDBDmlCommon.path(globalState, source) + YDBDmlCommon.whereClause(globalState, source),
                errors);
    }

}
