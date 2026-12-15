package sqlancer.ydb.ast;

import sqlancer.common.ast.newast.ColumnReferenceNode;
import sqlancer.ydb.YDBSchema.YDBColumn;

public class YDBColumnReference extends ColumnReferenceNode<YDBExpression, YDBColumn> implements YDBExpression {

    public YDBColumnReference(YDBColumn column) {
        super(column);
    }

}
