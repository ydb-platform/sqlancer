package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.Randomly;
import sqlancer.common.ast.newast.Join;
import sqlancer.common.gen.TLPWhereGenerator;
import sqlancer.common.gen.TypedExpressionGenerator;
import sqlancer.common.schema.AbstractTables;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.ast.YDBBinaryOperator;
import sqlancer.ydb.ast.YDBBinaryOperator.YDBComparisonOperator;
import sqlancer.ydb.ast.YDBBinaryOperator.YDBLogicalOperator;
import sqlancer.ydb.ast.YDBColumnReference;
import sqlancer.ydb.ast.YDBConstant;
import sqlancer.ydb.ast.YDBExpression;
import sqlancer.ydb.ast.YDBSelect;
import sqlancer.ydb.ast.YDBTableReference;
import sqlancer.ydb.ast.YDBUnaryPostfixOperator;
import sqlancer.ydb.ast.YDBUnaryPostfixOperator.YDBPostfixOperator;
import sqlancer.ydb.ast.YDBUnaryPrefixOperator;
import sqlancer.ydb.ast.YDBUnaryPrefixOperator.YDBPrefixOperator;

/**
 * A typed expression generator: every expression is generated for a requested type, and YQL has no implicit casts to
 * Bool, so a WHERE predicate is always a Bool (or Optional&lt;Bool&gt;) expression. Operands of a comparison come from
 * one comparison group (YDBComparisonGroup), so the expression always type-checks.
 *
 * <p>
 * A new Bool node is a new constant in {@link BoolExpression} and a case in {@link #generateBoolExpression}. A node of
 * another type (an arithmetic operator, a function) goes into {@link #generateExpression(YDBDataType, int)}, in the
 * branch of its result type.
 * </p>
 */
public class YDBExpressionGenerator extends TypedExpressionGenerator<YDBExpression, YDBColumn, YDBDataType> implements
        TLPWhereGenerator<YDBSelect, Join<YDBExpression, YDBTable, YDBColumn>, YDBExpression, YDBTable, YDBColumn> {

    private enum BoolExpression {
        LEAF, //
        COMPARISON, //
        LOGICAL, //
        NOT, //
        NULL_CHECK
    }

    private final YDBGlobalState globalState;
    private YDBTable table;

    public YDBExpressionGenerator(YDBGlobalState globalState) {
        this.globalState = globalState;
    }

    @Override
    protected YDBExpression generateExpression(YDBDataType type, int depth) {
        if (depth >= globalState.getOptions().getMaxExpressionDepth()) {
            return generateLeafNode(type);
        }
        switch (type) {
        case BOOL:
            return generateBoolExpression(depth);
        default:
            // Int32, Int64, Uint64, Double, Utf8, Timestamp: only columns and literals so far
            return generateLeafNode(type);
        }
    }

    private YDBExpression generateBoolExpression(int depth) {
        switch (Randomly.fromOptions(BoolExpression.values())) {
        case LEAF:
            return generateLeafNode(YDBDataType.BOOL);
        case COMPARISON:
            YDBDataType leftType = getRandomType();
            YDBDataType rightType = getRandomTypeOfGroup(leftType);
            return new YDBBinaryOperator(generateExpression(leftType, depth + 1),
                    generateExpression(rightType, depth + 1), YDBComparisonOperator.getRandom());
        case LOGICAL:
            return new YDBBinaryOperator(generateExpression(YDBDataType.BOOL, depth + 1),
                    generateExpression(YDBDataType.BOOL, depth + 1), YDBLogicalOperator.getRandom());
        case NOT:
            return new YDBUnaryPrefixOperator(generateExpression(YDBDataType.BOOL, depth + 1), YDBPrefixOperator.NOT);
        case NULL_CHECK:
            return new YDBUnaryPostfixOperator(generateExpression(getRandomType(), depth + 1),
                    YDBPostfixOperator.getRandom());
        default:
            throw new AssertionError();
        }
    }

    private static YDBDataType getRandomTypeOfGroup(YDBDataType type) {
        List<YDBDataType> sameGroup = new ArrayList<>();
        for (YDBDataType candidate : YDBDataType.values()) {
            if (candidate.getComparisonGroup() == type.getComparisonGroup()) {
                sameGroup.add(candidate);
            }
        }
        return Randomly.fromList(sameGroup);
    }

    @Override
    public YDBExpression generateConstant(YDBDataType type) {
        if (Randomly.getBooleanWithRatherLowProbability()) {
            return YDBConstant.createNull();
        }
        return generateLiteral(globalState.getRandomly(), type);
    }

    /**
     * A non-NULL literal of exactly the given type; also used for the values of writes.
     *
     * @param r
     *            the source of randomness
     * @param type
     *            the type of the literal
     *
     * @return the literal
     */
    public static YDBConstant generateLiteral(Randomly r, YDBDataType type) {
        switch (type) {
        case INT32:
            return YDBConstant.createInt32((int) r.getInteger());
        case INT64:
            return YDBConstant.createInt64(r.getInteger());
        case UINT64:
            return YDBConstant.createUint64(r.getInteger());
        case DOUBLE:
            double value = Randomly.getBoolean() ? r.getDouble() : (double) r.getInteger();
            return YDBConstant.createDouble(Randomly.getBoolean() ? value : -value);
        case UTF8:
            return YDBConstant.createUtf8(r.getString());
        case BOOL:
            return YDBConstant.createBool(Randomly.getBoolean());
        case TIMESTAMP:
            long micros;
            if (Randomly.getBoolean()) {
                // whole seconds from a small, often repeated set, so that equal values occur
                micros = Math.floorMod(r.getInteger() * 1_000_000L, YDBConstant.MAX_TIMESTAMP_MICROS + 1);
            } else {
                micros = r.getLong(0, YDBConstant.MAX_TIMESTAMP_MICROS + 1);
            }
            return YDBConstant.createTimestamp(micros);
        default:
            throw new AssertionError(type);
        }
    }

    @Override
    protected YDBExpression generateColumn(YDBDataType type) {
        List<YDBColumn> ofType = columns.stream().filter(c -> c.getPrimitiveType() == type)
                .collect(Collectors.toList());
        return new YDBColumnReference(Randomly.fromList(ofType));
    }

    @Override
    protected YDBDataType getRandomType() {
        // mostly the type of a column of the table, so that expressions refer to the data rather than only to literals
        if (!columns.isEmpty() && !Randomly.getBooleanWithRatherLowProbability()) {
            return Randomly.fromList(columns).getPrimitiveType();
        }
        return YDBDataType.getRandom();
    }

    @Override
    protected boolean canGenerateColumnOfType(YDBDataType type) {
        return columns.stream().anyMatch(c -> c.getPrimitiveType() == type);
    }

    @Override
    public YDBExpression generatePredicate() {
        return generateExpression(YDBDataType.BOOL);
    }

    @Override
    public YDBExpression negatePredicate(YDBExpression predicate) {
        return new YDBUnaryPrefixOperator(predicate, YDBPrefixOperator.NOT);
    }

    @Override
    public YDBExpression isNull(YDBExpression expr) {
        return new YDBUnaryPostfixOperator(expr, YDBPostfixOperator.IS_NULL);
    }

    @Override
    public YDBExpressionGenerator setTablesAndColumns(AbstractTables<YDBTable, YDBColumn> tables) {
        // queries read one table: YQL has no comma-separated FROM list, and joins are not generated yet
        this.table = Randomly.fromList(tables.getTables());
        this.columns = table.getColumns();
        return this;
    }

    @Override
    public YDBExpression generateBooleanExpression() {
        return generatePredicate();
    }

    @Override
    public YDBSelect generateSelect() {
        return new YDBSelect();
    }

    @Override
    public List<Join<YDBExpression, YDBTable, YDBColumn>> getRandomJoinClauses() {
        return Collections.emptyList();
    }

    @Override
    public List<YDBExpression> getTableRefs() {
        return List.of(new YDBTableReference(table));
    }

    @Override
    public List<YDBExpression> generateFetchColumns(boolean shouldCreateDummy) {
        // no SELECT *: the oracles compare the first column, so its choice stays explicit
        return columnReferences(Randomly.nonEmptySubset(columns));
    }

    @Override
    public List<YDBExpression> generateOrderBys() {
        return columnReferences(Randomly.nonEmptySubset(columns));
    }

    private static List<YDBExpression> columnReferences(List<YDBColumn> columns) {
        return columns.stream().map(YDBColumnReference::new).collect(Collectors.toList());
    }

}
