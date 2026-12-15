package sqlancer.ydb.ast;

import sqlancer.common.ast.BinaryOperatorNode.Operator;
import sqlancer.common.ast.newast.NewUnaryPrefixOperatorNode;

/**
 * Unary minus (signed integers, Float, Double, Decimal, intervals) and bit inversion (unsigned integers).
 */
public class YDBUnaryOperation extends NewUnaryPrefixOperatorNode<YDBExpression> implements YDBExpression {

    public enum YDBUnaryOperator implements Operator {
        MINUS("-"), //
        BIT_NOT("~");

        private final String text;

        YDBUnaryOperator(String text) {
            this.text = text;
        }

        @Override
        public String getTextRepresentation() {
            return text;
        }
    }

    public YDBUnaryOperation(YDBExpression expr, YDBUnaryOperator op) {
        super(expr, op);
    }

}
