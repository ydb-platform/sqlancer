package sqlancer.ydb.ast;

import java.util.List;

import sqlancer.common.ast.newast.NewFunctionNode;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBCompositeDataType;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBTypeKind;

/**
 * An aggregate MIN, MAX, SUM, COUNT over a column, or COUNT(*), as the oracles of sqlancer.ydb.oracle fold it over
 * partitions (the expression generator has its own {@link YDBAggregate}). Printed by the generic visitor as a function
 * call. Result types (checked on YDB): MIN and MAX keep the argument type, SUM over a signed integer is Int64, over an
 * unsigned one Uint64, over Double is Double, COUNT is Uint64; over an empty set MIN, MAX and SUM are NULL and COUNT is
 * 0.
 */
public class YDBOracleAggregate extends NewFunctionNode<YDBExpression, YDBOracleAggregate.YDBAggregateFunction>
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
    public YDBOracleAggregate(YDBAggregateFunction func, YDBColumn column) {
        super(List.of(new YDBColumnReference(column == null ? STAR : column)), func);
        if (column == null && func != YDBAggregateFunction.COUNT) {
            throw new IllegalArgumentException(func + "(*)");
        }
        if ((func == YDBAggregateFunction.MIN || func == YDBAggregateFunction.MAX)
                && !column.getPrimitiveType().isComparable()) {
            throw new IllegalArgumentException(func + " over " + column.getPrimitiveType());
        }
        if (func == YDBAggregateFunction.SUM && !canSum(column.getPrimitiveType())) {
            throw new IllegalArgumentException("SUM over " + column.getPrimitiveType());
        }
        this.column = column;
    }

    /**
     * Whether SUM is generated over a type: integers (the sum is Int64 or Uint64 and wraps around modulo 2^64 the same
     * way in any order) and Double (compared with a tolerance). Float, Decimal and intervals are left out until their
     * SUM is checked for precision and overflow.
     *
     * @param type
     *            the argument type
     *
     * @return whether SUM over the type is generated
     */
    public static boolean canSum(YDBDataType type) {
        YDBTypeKind kind = type.getKind();
        return kind == YDBTypeKind.SIGNED || kind == YDBTypeKind.UNSIGNED || type == YDBDataType.DOUBLE;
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
            switch (type.getKind()) {
            case SIGNED:
                return YDBDataType.INT64;
            case UNSIGNED:
                return YDBDataType.UINT64;
            default:
                return type;
            }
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
