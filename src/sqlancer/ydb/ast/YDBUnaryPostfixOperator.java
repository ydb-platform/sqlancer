package sqlancer.ydb.ast;

import sqlancer.Randomly;
import sqlancer.common.ast.BinaryOperatorNode.Operator;
import sqlancer.common.ast.newast.NewUnaryPostfixOperatorNode;

public class YDBUnaryPostfixOperator extends NewUnaryPostfixOperatorNode<YDBExpression> implements YDBExpression {

    public enum YDBPostfixOperator implements Operator {
        IS_NULL("IS NULL"), //
        IS_NOT_NULL("IS NOT NULL");

        private final String text;

        YDBPostfixOperator(String text) {
            this.text = text;
        }

        @Override
        public String getTextRepresentation() {
            return text;
        }

        public static YDBPostfixOperator getRandom() {
            return Randomly.fromOptions(values());
        }
    }

    public YDBUnaryPostfixOperator(YDBExpression expr, YDBPostfixOperator op) {
        super(expr, op);
    }

}
