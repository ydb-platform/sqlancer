package sqlancer.ydb.ast;

import sqlancer.common.ast.BinaryOperatorNode.Operator;
import sqlancer.common.ast.newast.NewUnaryPrefixOperatorNode;

public class YDBUnaryPrefixOperator extends NewUnaryPrefixOperatorNode<YDBExpression> implements YDBExpression {

    public enum YDBPrefixOperator implements Operator {
        NOT("NOT");

        private final String text;

        YDBPrefixOperator(String text) {
            this.text = text;
        }

        @Override
        public String getTextRepresentation() {
            return text;
        }
    }

    public YDBUnaryPrefixOperator(YDBExpression expr, YDBPrefixOperator op) {
        super(expr, op);
    }

}
