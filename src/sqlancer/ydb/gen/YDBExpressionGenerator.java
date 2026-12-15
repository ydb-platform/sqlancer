package sqlancer.ydb.gen;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;

import sqlancer.Randomly;
import sqlancer.common.ast.newast.Join;
import sqlancer.common.gen.TLPWhereGenerator;
import sqlancer.common.gen.TypedExpressionGenerator;
import sqlancer.common.schema.AbstractTables;
import sqlancer.ydb.YDBBugs;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBSchema.YDBTypeKind;
import sqlancer.ydb.ast.YDBAggregate;
import sqlancer.ydb.ast.YDBBetween;
import sqlancer.ydb.ast.YDBBinaryOperator;
import sqlancer.ydb.ast.YDBBinaryOperator.YDBComparisonOperator;
import sqlancer.ydb.ast.YDBBinaryOperator.YDBLogicalOperator;
import sqlancer.ydb.ast.YDBCall;
import sqlancer.ydb.ast.YDBColumnReference;
import sqlancer.ydb.ast.YDBConstant;
import sqlancer.ydb.ast.YDBExpression;
import sqlancer.ydb.ast.YDBIn;
import sqlancer.ydb.ast.YDBOperator;
import sqlancer.ydb.ast.YDBSelect;
import sqlancer.ydb.ast.YDBTableReference;
import sqlancer.ydb.ast.YDBUnaryOperation;
import sqlancer.ydb.ast.YDBUnaryOperation.YDBUnaryOperator;
import sqlancer.ydb.ast.YDBUnaryPostfixOperator;
import sqlancer.ydb.ast.YDBUnaryPostfixOperator.YDBPostfixOperator;
import sqlancer.ydb.ast.YDBUnaryPrefixOperator;
import sqlancer.ydb.ast.YDBUnaryPrefixOperator.YDBPrefixOperator;

/**
 * A typed expression generator: every expression is generated for a requested type T and has type T or
 * Optional&lt;T&gt; (checked against the result types the database reports by test/sqlancer/dbms/TestYDBExpressions).
 * YQL has no implicit casts to Bool, so a WHERE predicate is always a Bool (or Optional&lt;Bool&gt;) expression.
 * Operands of a comparison come from one comparison group (YDBComparisonGroup); other types are joined through CAST.
 *
 * <p>
 * A new Bool node is a new constant in {@link BoolExpression} and a case in {@link #generateBoolExpression}. A node of
 * any other type is a constant of {@link Node} and a case in {@link #generateNode}; a new function is one line in
 * {@link YDBFunction}.
 * </p>
 */
public class YDBExpressionGenerator extends TypedExpressionGenerator<YDBExpression, YDBColumn, YDBDataType> implements
        TLPWhereGenerator<YDBSelect, Join<YDBExpression, YDBTable, YDBColumn>, YDBExpression, YDBTable, YDBColumn> {

    private enum BoolExpression {
        LEAF, //
        COMPARISON, //
        LOGICAL, //
        NOT, //
        NULL_CHECK, //
        DISTINCT, //
        BETWEEN, //
        IN, //
        LIKE, //
        REGEXP, //
        GENERIC
    }

    /**
     * Nodes of any type; a Bool predicate uses some of them through {@link BoolExpression#GENERIC}.
     */
    private enum Node {
        LEAF, //
        CAST, //
        IF, //
        CASE, //
        COALESCE, //
        FUNCTION, //
        ARITHMETIC, //
        UNARY
    }

    private static final String[] LIKE_OPERATORS = { "LIKE", "ILIKE", "NOT LIKE", "NOT ILIKE" };
    private static final String[] REGEXP_OPERATORS = { "REGEXP", "RLIKE", "MATCH", "NOT REGEXP" };
    // the JDBC driver reads '?' as a parameter placeholder and sends "??" as '?', so the operator form of COALESCE is
    // written "????" and reaches the database as "??" (observed on YDB)
    private static final String[] COALESCE_FORMS = { "COALESCE(%s, %s)", "NVL(%s, %s)", "(%s ???? %s)" };
    private static final List<String> SIGNED_MINIMUMS = List.of(YDBConstant.createInt8(Byte.MIN_VALUE).toString(),
            YDBConstant.createInt16(Short.MIN_VALUE).toString(), YDBConstant.createInt32(Integer.MIN_VALUE).toString(),
            YDBConstant.createInt64(Long.MIN_VALUE).toString());
    private static final String[] JSON_PATHS = { "$", "$.a", "$.b", "$.a.b", "$.a[0]", "$.c[1]", "lax $.a.b",
            "strict $.a", "$.*", "$.a[last]", "$.b.size()" };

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
        if (type == YDBDataType.BOOL) {
            return generateBoolExpression(depth);
        }
        return generateNode(type, depth, Randomly.fromOptions(Node.values()));
    }

    private YDBExpression generateNode(YDBDataType type, int depth, Node node) {
        switch (node) {
        case CAST:
            List<YDBDataType> sources = YDBDataType.filter(from -> YDBCastTable.canCast(from, type));
            return new YDBCall("CAST(%s AS " + type.getYqlName() + ")",
                    generateExpression(Randomly.fromList(sources), depth + 1));
        case IF:
            return new YDBCall("IF(%s, %s, %s)", generateExpression(YDBDataType.BOOL, depth + 1),
                    generateExpression(type, depth + 1), generateExpression(type, depth + 1));
        case CASE:
            return generateCase(type, depth);
        case COALESCE:
            return new YDBCall(Randomly.fromOptions(COALESCE_FORMS), generateExpression(type, depth + 1),
                    generateExpression(type, depth + 1));
        case FUNCTION:
            List<YDBFunction> functions = YDBFunction.returning(type);
            if (functions.isEmpty()) {
                return generateLeafNode(type);
            }
            return generateCall(Randomly.fromList(functions), type, depth);
        case ARITHMETIC:
            return generateArithmetic(type, depth);
        case UNARY:
            return generateUnary(type, depth);
        default:
            return generateLeafNode(type);
        }
    }

    // CASE always has ELSE: without it the database refuses the query ("ELSE is required")
    private YDBExpression generateCase(YDBDataType type, int depth) {
        List<YDBExpression> args = new ArrayList<>();
        StringBuilder template = new StringBuilder("(CASE");
        YDBDataType switchType = null;
        if (Randomly.getBoolean()) {
            switchType = getRandomComparableType();
            template.append(" %s");
            args.add(generateExpression(switchType, depth + 1));
        }
        int nrBranches = Randomly.smallNumber() + 1;
        for (int i = 0; i < nrBranches; i++) {
            template.append(" WHEN %s THEN %s");
            args.add(switchType == null ? generateExpression(YDBDataType.BOOL, depth + 1)
                    : generateExpression(getRandomTypeOfGroup(switchType), depth + 1));
            args.add(generateExpression(type, depth + 1));
        }
        template.append(" ELSE %s END)");
        args.add(generateExpression(type, depth + 1));
        return new YDBCall(template.toString(), args);
    }

    private YDBExpression generateCall(YDBFunction function, YDBDataType type, int depth) {
        String template = function.getTemplate().replace("%p", "\"" + Randomly.fromOptions(JSON_PATHS) + "\"");
        List<YDBDataType> argumentTypes = function.getArgumentTypes(type);
        List<YDBExpression> args = new ArrayList<>();
        for (int i = 0; i < argumentTypes.size(); i++) {
            // only the first argument may be Optional (see YDBFunction)
            args.add(i == 0 ? generateExpression(argumentTypes.get(i), depth + 1)
                    : generateNonOptional(argumentTypes.get(i), depth + 1));
        }
        return new YDBCall(template, args);
    }

    // an expression of exactly the type, not Optional: a literal or COALESCE(expr, literal)
    private YDBExpression generateNonOptional(YDBDataType type, int depth) {
        YDBConstant literal = generateLiteral(globalState.getRandomly(), type);
        if (Randomly.getBoolean()) {
            return literal;
        }
        return new YDBCall("COALESCE(%s, %s)", generateExpression(type, depth), literal);
    }

    private YDBExpression generateArithmetic(YDBDataType type, int depth) {
        switch (type.getKind()) {
        case SIGNED:
        case FLOATING:
        case DECIMAL:
            return binary(type, type, depth, YDBOperator.ADD, YDBOperator.SUBTRACT, YDBOperator.MULTIPLY,
                    YDBOperator.DIVIDE, YDBOperator.MODULO);
        case UNSIGNED:
            YDBOperator op = Randomly.fromOptions(YDBOperator.ADD, YDBOperator.SUBTRACT, YDBOperator.MULTIPLY,
                    YDBOperator.DIVIDE, YDBOperator.MODULO, YDBOperator.BIT_AND, YDBOperator.BIT_OR,
                    YDBOperator.BIT_XOR, YDBOperator.SHIFT_LEFT, YDBOperator.SHIFT_RIGHT, YDBOperator.ROTATE_LEFT,
                    YDBOperator.ROTATE_RIGHT);
            boolean shift = op == YDBOperator.SHIFT_LEFT || op == YDBOperator.SHIFT_RIGHT
                    || op == YDBOperator.ROTATE_LEFT || op == YDBOperator.ROTATE_RIGHT;
            // the shift count is a non-Optional Uint8 ("Shift count must be Uint8", "Failed to convert type:
            // Optional<Uint8> to Uint8"); literals of the other unsigned types are converted, expressions are not
            return new YDBBinaryOperator(generateExpression(type, depth + 1),
                    shift ? generateNonOptional(YDBDataType.UINT8, depth + 1) : generateExpression(type, depth + 1),
                    op);
        case STRING:
            return binary(type, type, depth, YDBOperator.CONCAT);
        case DATE:
            // a date plus or minus an interval of either width keeps the type of the date
            return binary(type, Randomly.fromOptions(YDBDataType.INTERVAL, YDBDataType.INTERVAL64), depth,
                    YDBOperator.ADD, YDBOperator.SUBTRACT);
        case INTERVAL:
            return generateIntervalArithmetic(type, depth);
        default:
            // Bool and Json have no arithmetic
            return generateLeafNode(type);
        }
    }

    // interval arithmetic: interval plus or minus interval, interval times or divided by an integer, and the
    // difference of two dates; the result is an Interval64 if an operand has a 64-bit type, otherwise an Interval
    private YDBExpression generateIntervalArithmetic(YDBDataType type, int depth) {
        boolean wide = type == YDBDataType.INTERVAL64;
        switch ((int) Randomly.getNotCachedInteger(0, 3)) {
        case 0:
            YDBDataType other = wide ? Randomly.fromOptions(YDBDataType.INTERVAL, YDBDataType.INTERVAL64) : type;
            boolean swap = Randomly.getBoolean();
            return binary(swap ? other : type, swap ? type : other, depth, YDBOperator.ADD, YDBOperator.SUBTRACT);
        case 1:
            YDBDataType factor = Randomly.fromList(
                    YDBDataType.filter(t -> t.getKind() == YDBTypeKind.SIGNED || t.getKind() == YDBTypeKind.UNSIGNED));
            return binary(type, factor, depth, YDBOperator.MULTIPLY, YDBOperator.DIVIDE);
        default:
            List<YDBDataType> dates = YDBDataType.filter(t -> t.getKind() == YDBTypeKind.DATE);
            YDBDataType left;
            YDBDataType right;
            do {
                left = Randomly.fromList(dates);
                right = Randomly.fromList(dates);
            } while (wide != (left.isWideDate() || right.isWideDate()));
            return binary(left, right, depth, YDBOperator.SUBTRACT);
        }
    }

    private YDBExpression binary(YDBDataType leftType, YDBDataType rightType, int depth, YDBOperator... operators) {
        return new YDBBinaryOperator(generateExpression(leftType, depth + 1), generateExpression(rightType, depth + 1),
                Randomly.fromOptions(operators));
    }

    private YDBExpression generateUnary(YDBDataType type, int depth) {
        YDBUnaryOperator op;
        switch (type.getKind()) {
        case SIGNED:
        case FLOATING:
        case DECIMAL:
        case INTERVAL:
            op = YDBUnaryOperator.MINUS;
            break;
        case UNSIGNED:
            op = YDBUnaryOperator.BIT_NOT;
            break;
        default:
            return generateLeafNode(type);
        }
        YDBExpression operand = generateExpression(type, depth + 1);
        if (op == YDBUnaryOperator.MINUS && SIGNED_MINIMUMS.contains(String.valueOf(operand))) {
            // a minus over the minimum literal of a signed type is refused while type checking ("Bad atom format for
            // type: Int8, value: "128""); other literals take a minus
            return operand;
        }
        return new YDBUnaryOperation(operand, op);
    }

    private YDBExpression generateBoolExpression(int depth) {
        switch (Randomly.fromOptions(BoolExpression.values())) {
        case LEAF:
            return generateLeafNode(YDBDataType.BOOL);
        case COMPARISON:
            YDBDataType leftType = getRandomComparableType();
            return new YDBBinaryOperator(generateExpression(leftType, depth + 1),
                    generateExpression(getRandomTypeOfGroup(leftType), depth + 1), YDBComparisonOperator.getRandom());
        case LOGICAL:
            return new YDBBinaryOperator(generateExpression(YDBDataType.BOOL, depth + 1),
                    generateExpression(YDBDataType.BOOL, depth + 1),
                    Randomly.fromOptions(YDBLogicalOperator.AND, YDBLogicalOperator.OR, YDBOperator.XOR));
        case NOT:
            return new YDBUnaryPrefixOperator(generateExpression(YDBDataType.BOOL, depth + 1), YDBPrefixOperator.NOT);
        case NULL_CHECK:
            return new YDBUnaryPostfixOperator(generateExpression(getRandomType(), depth + 1),
                    YDBPostfixOperator.getRandom());
        case DISTINCT:
            YDBDataType distinctType = getRandomComparableType();
            return new YDBBinaryOperator(generateExpression(distinctType, depth + 1),
                    generateExpression(getRandomTypeOfGroup(distinctType), depth + 1),
                    Randomly.fromOptions(YDBOperator.IS_DISTINCT_FROM, YDBOperator.IS_NOT_DISTINCT_FROM));
        case BETWEEN:
            YDBDataType betweenType = getRandomComparableType();
            return new YDBBetween(generateExpression(betweenType, depth + 1),
                    generateExpression(getRandomTypeOfGroup(betweenType), depth + 1),
                    generateExpression(getRandomTypeOfGroup(betweenType), depth + 1), Randomly.getBoolean());
        case IN:
            YDBDataType inType = getRandomComparableType();
            YDBExpression inLeft = generateExpression(inType, depth + 1);
            List<YDBExpression> list = new ArrayList<>();
            int nrElements = Randomly.smallNumber() + 1;
            for (int i = 0; i < nrElements; i++) {
                list.add(generateInElement(inLeft, getRandomTypeOfGroup(inType), depth + 1));
            }
            return new YDBIn(inLeft, list, Randomly.getBoolean());
        case LIKE:
            return generateLike(depth);
        case REGEXP:
            return generateRegexp(depth);
        case GENERIC:
            return generateNode(YDBDataType.BOOL, depth,
                    Randomly.fromOptions(Node.CAST, Node.IF, Node.CASE, Node.COALESCE, Node.FUNCTION));
        default:
            throw new AssertionError();
        }
    }

    // while YDBBugs.inListWithItsOwnColumn is set, the column itself in the IN list of a column becomes a literal
    private YDBExpression generateInElement(YDBExpression left, YDBDataType type, int depth) {
        YDBExpression element = generateExpression(type, depth);
        if (YDBBugs.inListWithItsOwnColumn && left instanceof YDBColumnReference
                && element instanceof YDBColumnReference
                && ((YDBColumnReference) left).getColumn().equals(((YDBColumnReference) element).getColumn())) {
            return generateConstant(type);
        }
        return element;
    }

    // s [NOT] [I]LIKE pattern [ESCAPE "!"]: the pattern must be a literal of the type of s (a column gives "Mismatch
    // type argument #1" in Re2.PatternFromLike), the escape a String literal ("ESCAPE clause requires String literal
    // argument")
    private YDBExpression generateLike(int depth) {
        YDBDataType type = Randomly.fromOptions(YDBDataType.STRING, YDBDataType.UTF8);
        StringBuilder pattern = new StringBuilder();
        boolean escape = Randomly.getBoolean();
        int nrPieces = Randomly.smallNumber() + 1;
        for (int i = 0; i < nrPieces; i++) {
            String piece = Randomly.fromOptions("%", "_", globalState.getRandomly().getString(), "a", "A", "%a%", "я");
            // a lone "!" would escape the next piece or end the pattern ("LIKE pattern should not end with escape
            // symbol", observed on YDB), so with ESCAPE every "!" of a piece is doubled
            pattern.append(escape ? piece.replace("!", "!!") : piece);
            if (escape && Randomly.getBooleanWithRatherLowProbability()) {
                pattern.append(Randomly.fromOptions("!%", "!_", "!!"));
            }
        }
        YDBConstant literal = type == YDBDataType.STRING ? YDBConstant.createString(pattern.toString())
                : YDBConstant.createUtf8(pattern.toString());
        return new YDBCall("(%s " + Randomly.fromOptions(LIKE_OPERATORS) + " %s" + (escape ? " ESCAPE \"!\")" : ")"),
                generateExpression(type, depth + 1), literal);
    }

    // s REGEXP pattern (Re2): a String or Utf8 literal built from pieces that always form a valid regular expression
    private YDBExpression generateRegexp(int depth) {
        StringBuilder pattern = new StringBuilder();
        int nrPieces = Randomly.smallNumber() + 1;
        for (int i = 0; i < nrPieces; i++) {
            pattern.append(Randomly.fromOptions("a", "B", "я", ".", ".*", "^", "$", "[a-z]", "[0-9]+", "(a|b)", "\\d",
                    "\\s*", "x?"));
        }
        YDBConstant literal = Randomly.getBoolean() ? YDBConstant.createString(pattern.toString())
                : YDBConstant.createUtf8(pattern.toString());
        return new YDBCall("(%s " + Randomly.fromOptions(REGEXP_OPERATORS) + " %s)",
                generateExpression(Randomly.fromOptions(YDBDataType.STRING, YDBDataType.UTF8), depth + 1), literal);
    }

    private static YDBDataType getRandomTypeOfGroup(YDBDataType type) {
        return Randomly.fromList(YDBDataType.filter(
                t -> t.getComparisonGroup() == type.getComparisonGroup() && !(YDBBugs.narrowDateKeyAgainstWideDate
                        && t.getKind() == YDBTypeKind.DATE && t.isWideDate() != type.isWideDate())));
    }

    private YDBDataType getRandomComparableType() {
        YDBDataType type = getRandomType();
        while (!type.isComparable()) {
            type = getRandomType();
        }
        return type;
    }

    /**
     * An aggregate over a random column of the table, for the oracles that need one (aggregates are not used in WHERE).
     *
     * @return the aggregate, with its result type
     */
    public YDBAggregate generateAggregate() {
        YDBColumn column = Randomly.fromList(columns);
        List<YDBAggregateFunction> functions = new ArrayList<>();
        for (YDBAggregateFunction function : YDBAggregateFunction.values()) {
            if (function.accepts(column.getPrimitiveType())) {
                functions.add(function);
            }
        }
        return generateAggregate(Randomly.fromList(functions), column);
    }

    /**
     * The given aggregate over the given column; MIN_BY and MAX_BY take a random comparable column as the key.
     *
     * @param function
     *            the aggregate, which must accept the column type
     * @param column
     *            the aggregated column
     *
     * @return the aggregate
     */
    public YDBAggregate generateAggregate(YDBAggregateFunction function, YDBColumn column) {
        YDBDataType type = column.getPrimitiveType();
        YDBExpression value = new YDBColumnReference(column);
        switch (function) {
        case COUNT_STAR:
            return new YDBAggregate(function, type);
        case MIN_BY:
        case MAX_BY:
            List<YDBColumn> keys = columns.stream().filter(c -> c.getPrimitiveType().isComparable())
                    .collect(Collectors.toList());
            YDBExpression key = keys.isEmpty() ? YDBConstant.createInt32(0)
                    : new YDBColumnReference(Randomly.fromList(keys));
            return new YDBAggregate(function, type, value, key);
        default:
            return new YDBAggregate(function, type, value);
        }
    }

    @Override
    public YDBExpression generateConstant(YDBDataType type) {
        if (Randomly.getBooleanWithRatherLowProbability()) {
            return YDBConstant.createNull(type);
        }
        return generateLiteral(globalState.getRandomly(), type);
    }

    /**
     * A non-NULL literal of exactly the given type; also used for the values of writes. Values cover the boundaries of
     * the type (minimum, maximum, zero, -1), a small often repeated set (so that equal values occur) and the whole
     * range.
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
        case INT8:
            return YDBConstant.createInt8((byte) integer(r, Byte.MIN_VALUE, Byte.MAX_VALUE));
        case INT16:
            return YDBConstant.createInt16((int) integer(r, Short.MIN_VALUE, Short.MAX_VALUE));
        case INT32:
            return YDBConstant.createInt32((int) integer(r, Integer.MIN_VALUE, Integer.MAX_VALUE));
        case INT64:
            return YDBConstant.createInt64(integer(r, Long.MIN_VALUE, Long.MAX_VALUE));
        case UINT8:
            return YDBConstant.createUint8((int) integer(r, 0, 255));
        case UINT16:
            return YDBConstant.createUint16((int) integer(r, 0, 65535));
        case UINT32:
            return YDBConstant.createUint32(integer(r, 0, 0xffffffffL));
        case UINT64:
            return YDBConstant.createUint64(integer(r, 0, -1));
        case FLOAT:
            return YDBConstant.createFloat(toFloat(floating(r)));
        case DOUBLE:
            return YDBConstant.createDouble(floating(r));
        case DECIMAL_22_9:
        case DECIMAL_35_10:
            return YDBConstant.createDecimal(type, decimal(r, type));
        case BOOL:
            return YDBConstant.createBool(Randomly.getBoolean());
        case STRING:
            if (Randomly.getBoolean()) {
                return YDBConstant.createString(r.getString());
            }
            byte[] bytes = new byte[(int) Randomly.getNotCachedInteger(0, 6)];
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = (byte) (int) Randomly.fromOptions(0, 1, (int) 'a', (int) 'Z', (int) '"', (int) '\\',
                        (int) '\'', (int) '%', 0x7f, 0x80, 0xd0, 0xff, (int) Randomly.getNotCachedInteger(0, 256));
            }
            return YDBConstant.createString(bytes);
        case UTF8:
            return YDBConstant.createUtf8(Randomly.getBoolean() ? r.getString()
                    : Randomly.fromOptions("", "a", "A", "привет", "Ёж", "ß", "日本", "a b", "%", "_", "!")
                            + Randomly.fromOptions("", r.getString()));
        case JSON:
        case JSON_DOCUMENT:
            return YDBConstant.createJson(type, json(r, 2));
        case DATE:
            return YDBConstant.createDate(type, timePoint(r, 0, YDBConstant.MAX_DATE_DAYS, 1));
        case DATETIME:
            return YDBConstant.createDate(type, timePoint(r, 0, (YDBConstant.MAX_DATE_DAYS + 1) * 86400 - 1, 86400));
        case TIMESTAMP:
            return YDBConstant.createDate(type, timePoint(r, 0, YDBConstant.MAX_TIMESTAMP_MICROS, 86_400_000_000L));
        case DATE32:
            return YDBConstant.createDate(type,
                    timePoint(r, YDBConstant.MIN_DATE32_DAYS, YDBConstant.MAX_DATE32_DAYS, 1));
        case DATETIME64:
            return YDBConstant.createDate(type,
                    timePoint(r, YDBConstant.MIN_DATETIME64_SECONDS, YDBConstant.MAX_DATETIME64_SECONDS, 86400));
        case TIMESTAMP64:
            return YDBConstant.createDate(type, timePoint(r, YDBConstant.MIN_DATETIME64_SECONDS * 1_000_000L,
                    YDBConstant.MAX_DATETIME64_SECONDS * 1_000_000L + 999_999, 86_400_000_000L));
        case INTERVAL:
            return YDBConstant.createInterval(type,
                    timePoint(r, -YDBConstant.MAX_TIMESTAMP_MICROS, YDBConstant.MAX_TIMESTAMP_MICROS, 1_000_000L));
        case INTERVAL64:
            return YDBConstant.createInterval(type,
                    timePoint(r, -YDBConstant.MAX_INTERVAL64_MICROS, YDBConstant.MAX_INTERVAL64_MICROS, 1_000_000L));
        default:
            throw new AssertionError(type);
        }
    }

    // an integer in [min, max]; max -1 with min 0 stands for the unsigned maximum of Uint64
    private static long integer(Randomly r, long min, long max) {
        boolean fullRange = max == -1 || min == Long.MIN_VALUE;
        switch ((int) Randomly.getNotCachedInteger(0, 4)) {
        case 0:
            return Randomly.fromOptions(min, max, 0L, 1L, min < 0 ? -1L : 2L);
        case 1:
            return Math.max(min, fullRange ? r.getInteger(-10, 11) : Math.min(max, r.getInteger(-10, 11)));
        default:
            long value = r.getInteger();
            return fullRange ? value : min + Math.floorMod(value, max - min + 1);
        }
    }

    // Double.MAX_VALUE does not fit into Float and would become inf
    private static float toFloat(double value) {
        float f = (float) value;
        if (YDBBugs.infinityLiteralInColumnTableFilter && Float.isInfinite(f)) {
            return Math.copySign(Float.MAX_VALUE, f);
        }
        return f;
    }

    private static double floating(Randomly r) {
        if (Randomly.getBooleanWithSmallProbability()) {
            if (YDBBugs.infinityLiteralInColumnTableFilter) {
                return Randomly.fromOptions(Double.MAX_VALUE, Double.MIN_VALUE, -0.0);
            }
            return Randomly.fromOptions(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE,
                    Double.MIN_VALUE, -0.0);
        }
        double value = Randomly.getBoolean() ? r.getDouble() : (double) r.getInteger();
        if (YDBBugs.infinityLiteralInColumnTableFilter && Double.isInfinite(value)) {
            value = Math.copySign(Double.MAX_VALUE, value);
        }
        return Randomly.getBoolean() ? value : -value;
    }

    private static String decimal(Randomly r, YDBDataType type) {
        int integerDigits = type.getDecimalPrecision() - type.getDecimalScale();
        int scale = type.getDecimalScale();
        String sign = Randomly.getBoolean() ? "" : "-";
        switch ((int) Randomly.getNotCachedInteger(0, 3)) {
        case 0:
            return Randomly.fromOptions("0", "1", "-1", "0.5",
                    sign + "9".repeat(integerDigits) + "." + "9".repeat(scale),
                    sign + "0." + "0".repeat(scale - 1) + "1");
        case 1:
            return sign + r.getInteger(0, 100) + (Randomly.getBoolean() ? "" : ".5");
        default:
            Random random = new Random(r.getInteger());
            BigInteger integerPart = new BigInteger(integerDigits * 4, random).mod(BigInteger.TEN.pow(integerDigits));
            BigInteger fraction = new BigInteger(scale * 4, random).mod(BigInteger.TEN.pow(scale));
            return sign + integerPart + "." + String.format("%0" + scale + "d", fraction);
        }
    }

    // a point in [min, max]: a boundary, a small multiple of unit (often repeated), or any value
    private static long timePoint(Randomly r, long min, long max, long unit) {
        switch ((int) Randomly.getNotCachedInteger(0, 4)) {
        case 0:
            return Randomly.fromOptions(min, max, Math.max(min, 0L), Math.max(min, -unit));
        case 1:
            return Math.max(min, Math.min(max, r.getInteger(-30, 31) * unit));
        default:
            return r.getLong(min, max);
        }
    }

    // a valid JSON document of at most the given depth; strings have no quotes, backslashes or question marks
    private static String json(Randomly r, int depth) {
        switch ((int) Randomly.getNotCachedInteger(0, depth > 0 ? 7 : 5)) {
        case 0:
            return "null";
        case 1:
            return Randomly.getBoolean() ? "true" : "false";
        case 2:
            return Long.toString(r.getInteger(-100, 100));
        case 3:
            return Double.toString(r.getInteger(-1000, 1000) / 8.0);
        case 4:
            return "\"" + Randomly.fromOptions("", "a", "b", "x y", "привет", "1") + "\"";
        case 5:
            List<String> items = new ArrayList<>();
            int nrItems = Randomly.smallNumber();
            for (int i = 0; i < nrItems; i++) {
                items.add(json(r, depth - 1));
            }
            return "[" + String.join(",", items) + "]";
        default:
            List<String> members = new ArrayList<>();
            for (String key : Randomly.nonEmptySubset("a", "b", "c")) {
                members.add("\"" + key + "\":" + json(r, depth - 1));
            }
            return "{" + String.join(",", members) + "}";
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
        // Json and JsonDocument cannot be sorted: "Expected comparable type" (observed on YDB)
        List<YDBColumn> sortable = columns.stream().filter(c -> c.getPrimitiveType().isComparable())
                .collect(Collectors.toList());
        return sortable.isEmpty() ? new ArrayList<>() : columnReferences(Randomly.nonEmptySubset(sortable));
    }

    private static List<YDBExpression> columnReferences(List<YDBColumn> columns) {
        return columns.stream().map(YDBColumnReference::new).collect(Collectors.toList());
    }

}
