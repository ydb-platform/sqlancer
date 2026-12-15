package sqlancer.ydb.gen;

import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * DELETE FROM &lt;table&gt; [WHERE &lt;predicate&gt;]. The form without WHERE, which empties the table, is rare (see
 * YDBDmlCommon.NO_WHERE_PROBABILITY), so that the tables are not empty when the oracles run.
 */
public final class YDBDeleteGenerator {

    private YDBDeleteGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        return getQuery(globalState, YDBDmlCommon.randomTable(globalState));
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState, YDBTable table) {
        String sql = "DELETE FROM " + YDBDmlCommon.path(globalState, table)
                + YDBDmlCommon.whereClause(globalState, table);
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        return new YDBDmlQuery(sql, errors);
    }

}
