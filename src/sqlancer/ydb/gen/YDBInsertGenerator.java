package sqlancer.ydb.gen;

import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * INSERT INTO &lt;table&gt; (&lt;columns&gt;) VALUES (...), ... — a write that fails if a key is already in the table.
 *
 * <p>
 * A key that exists, and (on row tables) a key repeated inside one statement, are legal statements that the database
 * rejects: "Conflict with existing key" (YDBErrors.addInsertErrors). Nothing is written then: the statement is one
 * transaction. Column tables accept a repeated key inside one INSERT (the last row wins).
 * </p>
 */
public final class YDBInsertGenerator {

    private YDBInsertGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        return getQuery(globalState, YDBDmlCommon.randomTable(globalState));
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState, YDBTable table) {
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addWriteErrors(errors);
        YDBErrors.addInsertErrors(errors);
        return new YDBDmlQuery(YDBDmlCommon.valuesWrite(globalState, "INSERT", table), errors);
    }

}
