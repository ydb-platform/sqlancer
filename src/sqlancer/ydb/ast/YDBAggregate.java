package sqlancer.ydb.ast;

import java.util.List;

import sqlancer.common.ast.newast.NewFunctionNode;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBCompositeDataType;
import sqlancer.ydb.YDBSchema.YDBDataType;

/**
 * An aggregate MIN, MAX, SUM, COUNT over a column, or COUNT(*). Printed by the generic visitor as a function call.
 * Result types (checked on YDB): MIN and MAX keep the argument type, SUM over Int32 and Int64 is Int64, over Uint64 is
 * Uint64, over Double is Double, COUNT is Uint64; over an empty set MIN, MAX and SUM are NULL and COUNT is 0.
 */
public class YDBAggregate extends NewFunctionNode<YDBExpression, YDBAggregate.YDBAggregateFunction>
        implements YDBExpression {

    public enum YDBAggregateFunction {
        MIN, MAX, SUM, COUNT
    }

    // COUNT(*) is COUNT over this pseudo-column: the visitor prints a column reference as the bare column name
    private static final YDBColumn STAR = new YDBColumn("*", new YDBCompositeDataType(YDBDataType.UINT64, false),
            false);

    private final YDBColumn column;

    /**
     * @param func
     *            the aggregate function
     * @param column
     *            the argument, or null for COUNT(*)
     */
    public YDBAggregate(YDBAggregateFunction func, YDBColumn column) {
        super(List.of(new YDBColumnReference(column == null ? STAR : column)), func);
        if (column == null && func != YDBAggregateFunction.COUNT) {
            throw new IllegalArgumentException(func + "(*)");
        }
        if (func == YDBAggregateFunction.SUM && !canSum(column.getPrimitiveType())) {
            throw new IllegalArgumentException("SUM over " + column.getPrimitiveType());
        }
        this.column = column;
    }

    /**
     * Whether SUM is generated over a type. Decimal and other types added later are left out until their SUM is checked
     * for precision and overflow.
     *
     * @param type
     *            the argument type
     *
     * @return whether SUM over the type is generated
     */
    public static boolean canSum(YDBDataType type) {
        switch (type) {
        case INT32:
        case INT64:
        case UINT64:
        case DOUBLE:
            return true;
        default:
            return false;
        }
    }

    /**
     * The argument column.
     *
     * @return the column, or null for COUNT(*)
     */
    public YDBColumn getColumn() {
        return column;
    }

    public YDBDataType getResultType() {
        switch (getFunc()) {
        case COUNT:
            return YDBDataType.UINT64;
        case SUM:
            YDBDataType type = column.getPrimitiveType();
            return type == YDBDataType.INT32 ? YDBDataType.INT64 : type;
        default:
            return column.getPrimitiveType();
        }
    }

    /**
     * Whether the result depends on the order of summation: SUM over Double, which the oracles compare with a
     * tolerance.
     *
     * @return whether this is SUM over a Double column
     */
    public boolean isSumOverDouble() {
        return getFunc() == YDBAggregateFunction.SUM && column.getPrimitiveType() == YDBDataType.DOUBLE;
    }

    /**
     * The aggregate that folds the results of this aggregate over parts back into the result over the whole: MIN of
     * MIN, MAX of MAX, SUM of SUM, SUM of COUNT.
     *
     * @return the outer function
     */
    public YDBAggregateFunction getFoldFunction() {
        return getFunc() == YDBAggregateFunction.COUNT ? YDBAggregateFunction.SUM : getFunc();
    }

}
