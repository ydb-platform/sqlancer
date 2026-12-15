package sqlancer.ydb.gen;

import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;

/**
 * A DML statement that, when it fails with an expected error, prints one line to stderr (<code>YDB expected
 * error: &lt;statement head&gt; | &lt;message&gt;</code>), so that a run can be summarized by error kind. Behaves like
 * SQLQueryAdapter otherwise.
 */
public class YDBDmlQuery extends SQLQueryAdapter {

    private static final long serialVersionUID = 1L;

    public YDBDmlQuery(String query, ExpectedErrors expectedErrors) {
        super(query, expectedErrors);
    }

    @Override
    public void checkException(Exception e) throws AssertionError {
        super.checkException(e); // throws unless the error is expected
        System.err.println("YDB expected error: " + head(getQueryString()) + " | " + message(e));
    }

    static String head(String sql) {
        return sql.length() > 200 ? sql.substring(0, 200) : sql;
    }

    public static String message(Exception e) {
        String message = String.valueOf(e.getMessage()).replace('\n', ' ');
        int issues = message.indexOf("issues = [");
        message = issues >= 0 ? message.substring(issues) : message;
        return message.length() > 300 ? message.substring(0, 300) : message;
    }

}
