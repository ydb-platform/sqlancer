package sqlancer.ydb.gen;

import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * REPLACE INTO &lt;table&gt; (&lt;columns&gt;) VALUES (...), ... — writes the row as given, so the columns that are
 * left out lose their old value (they become NULL, there are no DEFAULTs in the generated tables).
 *
 * <p>
 * Every NOT NULL column is written: leaving one out is rejected with "Missing not null column in input" even for a row
 * that already exists, because REPLACE does not read the old row (observed on YDB). A repeated key inside one statement
 * is allowed: the last row wins.
 * </p>
 */
public final class YDBReplaceGenerator {

    private YDBReplaceGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        return getQuery(globalState, YDBDmlCommon.randomTable(globalState));
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState, YDBTable table) {
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addWriteErrors(errors);
        return new YDBDmlQuery(YDBDmlCommon.valuesWrite(globalState, "REPLACE", table), errors);
    }

}
