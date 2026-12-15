package sqlancer.ydb.ast;

import sqlancer.common.ast.newast.TableReferenceNode;
import sqlancer.ydb.YDBSchema.YDBTable;

public class YDBTableReference extends TableReferenceNode<YDBExpression, YDBTable> implements YDBExpression {

    public YDBTableReference(YDBTable table) {
        super(table);
    }

}
