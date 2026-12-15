package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;
import sqlancer.ydb.ast.YDBConstant;

/**
 * UPSERT INTO &lt;table&gt; (&lt;columns&gt;) VALUES (...), ... with literals of exactly the column types. Every NOT
 * NULL column is written (a new row without one fails), NULL goes only into Optional columns.
 */
public final class YDBUpsertGenerator {

    private static final int MAX_ROWS = 5;

    private YDBUpsertGenerator() {
    }

    public static SQLQueryAdapter getQuery(YDBGlobalState globalState) {
        Randomly r = globalState.getRandomly();
        YDBTable table = globalState.getSchema().getRandomTable();
        List<YDBColumn> columns = new ArrayList<>();
        for (YDBColumn column : table.getColumns()) {
            if (!column.isOptional() || Randomly.getBoolean()) {
                columns.add(column);
            }
        }
        StringBuilder sb = new StringBuilder("UPSERT INTO ");
        sb.append(globalState.getQuotedTablePath(table.getName()));
        sb.append(" (").append(columns.stream().map(YDBColumn::getName).collect(Collectors.joining(", ")))
                .append(") VALUES ");
        int nrRows = r.getInteger(1, MAX_ROWS + 1);
        for (int row = 0; row < nrRows; row++) {
            if (row != 0) {
                sb.append(", ");
            }
            sb.append('(');
            for (int i = 0; i < columns.size(); i++) {
                if (i != 0) {
                    sb.append(", ");
                }
                YDBColumn column = columns.get(i);
                YDBConstant value = column.isOptional() && Randomly.getBooleanWithRatherLowProbability()
                        ? YDBConstant.createNull()
                        : YDBExpressionGenerator.generateLiteral(r, column.getPrimitiveType());
                sb.append(YDBToStringVisitor.asString(value));
            }
            sb.append(')');
        }
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addWriteErrors(errors);
        return new SQLQueryAdapter(sb.toString(), errors);
    }

}
