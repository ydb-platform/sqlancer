package sqlancer.ydb.oracle;

import java.util.List;

import sqlancer.common.query.ExpectedErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.gen.YDBDmlCommon;

/** Reads for the YDB oracles: COUNT(*) and whole rows as structured lists. */
final class YDBQueries {

    private YDBQueries() {
    }

    /**
     * SELECT COUNT(*) FROM table [WHERE predicate].
     *
     * @param globalState
     *            the state
     * @param table
     *            the table
     * @param predicate
     *            the predicate, or null
     * @param errors
     *            expected errors; one of them skips the check
     *
     * @return the count
     *
     * @throws Exception
     *             if the query fails unexpectedly
     */
    static long count(YDBGlobalState globalState, YDBTable table, String predicate, ExpectedErrors errors)
            throws Exception {
        String sql = "SELECT COUNT(*) FROM " + YDBDmlCommon.path(globalState, table)
                + (predicate == null ? "" : " WHERE " + predicate);
        return Long.parseLong(rows(globalState, sql, errors).get(0).get(0));
    }

    static List<List<String>> rows(YDBGlobalState globalState, String sql, ExpectedErrors errors) {
        return YDBResultComparator.getRows(sql, errors, globalState);
    }

}
