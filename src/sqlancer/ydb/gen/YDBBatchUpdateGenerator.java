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
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * BATCH UPDATE &lt;row table&gt; SET &lt;column&gt; = &lt;literal&gt;, ... [WHERE &lt;predicate&gt;]. Restrictions
 * (core/yql/reference/syntax/batch-update.md, all confirmed on YDB): row tables only ("BATCH operations are not
 * supported for column tables at the current time"), idempotent SET only, so only literals ("Batch update is only
 * supported for idempotent updates" for <code>SET b = b</code>), no subqueries, no RETURNING, implicit transactions
 * only. Generated only in autocommit, never inside YDBTransaction: the JDBC driver runs BATCH as a scheme query,
 * outside the open transaction.
 */
public final class YDBBatchUpdateGenerator {

    private YDBBatchUpdateGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        YDBTable table = YDBDmlCommon.randomTableOf(globalState, YDBStoreType.ROW);
        List<YDBColumn> updatable = YDBDmlCommon.nonKeyColumns(table);
        if (updatable.isEmpty()) {
            throw new IgnoreMeException(); // every column is part of the key
        }
        List<String> assignments = new ArrayList<>();
        for (YDBColumn column : Randomly.nonEmptySubset(updatable)) {
            assignments.add(column.getName() + " = " + YDBDmlCommon.literal(globalState.getRandomly(), column));
        }
        String sql = "BATCH UPDATE " + YDBDmlCommon.path(globalState, table) + " SET " + String.join(", ", assignments)
                + YDBDmlCommon.whereClause(globalState, table);
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        YDBErrors.addWriteErrors(errors);
        return new YDBDmlQuery(sql, errors);
    }

}
