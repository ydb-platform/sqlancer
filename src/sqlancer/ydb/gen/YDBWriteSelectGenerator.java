package sqlancer.ydb.gen;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * INSERT | UPSERT | REPLACE INTO &lt;table&gt; (&lt;columns&gt;) SELECT &lt;source column or literal&gt; AS
 * &lt;column&gt;, ... FROM &lt;source&gt; [WHERE ...], between tables of the current SQLancer database.
 *
 * <p>
 * Target columns are filled from source columns of exactly the same type (YDBDmlCommon.matchColumns: an Optional source
 * never goes into a NOT NULL target); a NOT NULL target without a match gets a literal, an Optional one is left out.
 * Source and target are of the same store kind; rarely of different kinds (row to column or column to row), which the
 * database rejects with the mixed-store error (observed on YDB), expected only for that statement. INSERT gets
 * "Conflict with existing key" (a selected key already in the target, or repeated in the selection on a row table).
 * </p>
 */
public final class YDBWriteSelectGenerator {

    private YDBWriteSelectGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        return getQuery(globalState, YDBDmlCommon.randomTable(globalState), YDBDmlCommon.mixKinds(globalState));
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState, YDBTable target, boolean mixKinds) {
        String verb = Randomly.fromOptions("INSERT", "UPSERT", "REPLACE");
        YDBTable source = YDBDmlCommon.sourceTable(globalState, target, mixKinds);
        List<YDBColumn> written = YDBDmlCommon.writeColumns(target);
        Map<YDBColumn, YDBColumn> match = YDBDmlCommon.matchColumns(written, source.getColumns());
        List<YDBColumn> targets = written.stream().filter(c -> !c.isOptional() || match.containsKey(c))
                .collect(Collectors.toList());
        String sql = verb + " INTO " + YDBDmlCommon.path(globalState, target) + " (" + YDBDmlCommon.names(targets)
                + ") SELECT " + YDBDmlCommon.selectList(globalState.getRandomly(), targets, match) + " FROM "
                + YDBDmlCommon.path(globalState, source) + YDBDmlCommon.whereClause(globalState, source);
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        YDBErrors.addWriteErrors(errors);
        if ("INSERT".equals(verb)) {
            YDBErrors.addInsertErrors(errors);
        }
        if (mixKinds) {
            YDBErrors.addMixedStoreWriteErrors(errors);
        }
        return new YDBDmlQuery(sql, errors);
    }

}
