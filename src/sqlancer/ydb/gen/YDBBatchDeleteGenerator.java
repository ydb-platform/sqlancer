package sqlancer.ydb.gen;

import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * BATCH DELETE FROM &lt;row table&gt; [WHERE &lt;predicate&gt;]; without WHERE rarely. Row tables only, no subqueries
 * ("BATCH can't be used with multiple writes or reads"), autocommit only; see YDBBatchUpdateGenerator and
 * core/yql/reference/syntax/batch-delete.md.
 */
public final class YDBBatchDeleteGenerator {

    private YDBBatchDeleteGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        YDBTable table = YDBDmlCommon.randomTableOf(globalState, YDBStoreType.ROW);
        String sql = "BATCH DELETE FROM " + YDBDmlCommon.path(globalState, table)
                + YDBDmlCommon.whereClause(globalState, table);
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        return new YDBDmlQuery(sql, errors);
    }

}
