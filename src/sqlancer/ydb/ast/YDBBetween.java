package sqlancer.ydb.ast;

import sqlancer.common.ast.newast.NewBetweenOperatorNode;

public class YDBBetween extends NewBetweenOperatorNode<YDBExpression> implements YDBExpression {

    public YDBBetween(YDBExpression left, YDBExpression middle, YDBExpression right, boolean isTrue) {
        super(left, middle, right, isTrue);
    }

}
