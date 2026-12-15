package sqlancer.ydb.ast;

import java.util.List;

import sqlancer.common.ast.newast.NewInOperatorNode;

public class YDBIn extends NewInOperatorNode<YDBExpression> implements YDBExpression {

    public YDBIn(YDBExpression left, List<YDBExpression> right, boolean isNegated) {
        super(left, right, isNegated);
    }

}
