package sqlancer.ydb.ast;

import sqlancer.common.ast.BinaryOperatorNode.Operator;

/**
 * Binary operators besides the comparisons and AND/OR of {@link YDBBinaryOperator}, used with that node class. Operand
 * and result types (observed on YDB): arithmetic over two operands of one numeric type gives that type (integer
 * division and remainder by zero give NULL); the bit operators take unsigned integers only ("Expected unsigned data
 * type, but got: Int32"); || joins String or Utf8; XOR takes Bool; IS [NOT] DISTINCT FROM takes comparable operands.
 */
public enum YDBOperator implements Operator {
    ADD("+"), //
    SUBTRACT("-"), //
    MULTIPLY("*"), //
    DIVIDE("/"), //
    MODULO("%"), //
    BIT_AND("&"), //
    BIT_OR("|"), //
    BIT_XOR("^"), //
    SHIFT_LEFT("<<"), //
    SHIFT_RIGHT(">>"), //
    ROTATE_LEFT("|<<"), //
    ROTATE_RIGHT(">>|"), //
    CONCAT("||"), //
    XOR("XOR"), //
    IS_DISTINCT_FROM("IS DISTINCT FROM"), //
    IS_NOT_DISTINCT_FROM("IS NOT DISTINCT FROM");

    private final String text;

    YDBOperator(String text) {
        this.text = text;
    }

    @Override
    public String getTextRepresentation() {
        return " " + text + " ";
    }

}
