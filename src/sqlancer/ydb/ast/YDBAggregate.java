package sqlancer.ydb.ast;

import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.gen.YDBAggregateFunction;

/**
 * An aggregate call such as <code>SUM(c1)</code> or <code>MIN_BY(c1, c2)</code>, with its result type.
 */
public class YDBAggregate extends YDBCall {

    private final YDBAggregateFunction function;
    private final YDBDataType argumentType;

    public YDBAggregate(YDBAggregateFunction function, YDBDataType argumentType, YDBExpression... args) {
        super(function.getTemplate(), args);
        this.function = function;
        this.argumentType = argumentType;
    }

    public YDBAggregateFunction getFunction() {
        return function;
    }

    /**
     * The result type (Optional unless the function is a COUNT).
     *
     * @return the type, or null if YDBDataType has no constant for it (SUM of Decimal(22,9) is Decimal(35,9))
     */
    public YDBDataType getResultType() {
        return function.getResultType(argumentType);
    }

}
