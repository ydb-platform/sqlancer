package sqlancer.ydb.ast;

import java.util.Collections;
import java.util.List;

import sqlancer.common.ast.SelectBase;
import sqlancer.common.ast.newast.Join;
import sqlancer.common.ast.newast.Select;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;

/**
 * SELECT &lt;columns&gt; FROM &lt;one table&gt; [WHERE ...] [ORDER BY ...]. Joins are not generated yet: the join list
 * stays empty.
 */
public class YDBSelect extends SelectBase<YDBExpression>
        implements Select<Join<YDBExpression, YDBTable, YDBColumn>, YDBExpression, YDBTable, YDBColumn>, YDBExpression {

    @Override
    public void setJoinClauses(List<Join<YDBExpression, YDBTable, YDBColumn>> joinStatements) {
        if (!joinStatements.isEmpty()) {
            throw new UnsupportedOperationException("joins are not generated for YDB yet");
        }
    }

    @Override
    public List<Join<YDBExpression, YDBTable, YDBColumn>> getJoinClauses() {
        return Collections.emptyList();
    }

    @Override
    public String asString() {
        return YDBToStringVisitor.asString(this);
    }

}
