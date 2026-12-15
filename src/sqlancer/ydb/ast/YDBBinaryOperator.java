package sqlancer.ydb.ast;

import sqlancer.Randomly;
import sqlancer.common.ast.BinaryOperatorNode.Operator;
import sqlancer.common.ast.newast.NewBinaryOperatorNode;

public class YDBBinaryOperator extends NewBinaryOperatorNode<YDBExpression> implements YDBExpression {

    /**
     * Comparisons: both operands of one comparison group, the result is Bool (Optional if an operand is).
     */
    public enum YDBComparisonOperator implements Operator {
        EQUALS("="), //
        DOUBLE_EQUALS("=="), //
        NOT_EQUALS("!="), //
        NOT_EQUALS_ANGLE("<>"), //
        LESS("<"), //
        LESS_EQUALS("<="), //
        GREATER(">"), //
        GREATER_EQUALS(">=");

        private final String text;

        YDBComparisonOperator(String text) {
            this.text = text;
        }

        @Override
        public String getTextRepresentation() {
            return text;
        }

        public static YDBComparisonOperator getRandom() {
            return Randomly.fromOptions(values());
        }
    }

    /**
     * Logical operators: Bool operands, Bool result.
     */
    public enum YDBLogicalOperator implements Operator {
        AND("AND"), //
        OR("OR");

        private final String text;

        YDBLogicalOperator(String text) {
            this.text = text;
        }

        @Override
        public String getTextRepresentation() {
            return text;
        }

        public static YDBLogicalOperator getRandom() {
            return Randomly.fromOptions(values());
        }
    }

    public YDBBinaryOperator(YDBExpression left, YDBExpression right, Operator op) {
        super(left, right, op);
    }

}
