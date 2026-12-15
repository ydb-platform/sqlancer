package sqlancer.ydb.oracle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.common.ast.newast.Join;
import sqlancer.common.gen.NoRECGenerator;
import sqlancer.common.schema.AbstractTables;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBSchema.YDBTypeKind;
import sqlancer.ydb.YDBToStringVisitor;
import sqlancer.ydb.ast.YDBExpression;
import sqlancer.ydb.ast.YDBOracleAggregate;
import sqlancer.ydb.ast.YDBOracleAggregate.YDBAggregateFunction;
import sqlancer.ydb.ast.YDBSelect;
import sqlancer.ydb.gen.YDBExpressionGenerator;

/**
 * The expression generator of the oracles of this package. It extends the provider's generator, so that the expressions
 * added there are used here too, and adds what the oracles need: one chosen table (never a twin of
 * {@link YDBTwinOracle}), aggregates, typed HAVING predicates and the query strings of NoREC.
 */
public class YDBOracleGenerator extends YDBExpressionGenerator implements
        NoRECGenerator<YDBSelect, Join<YDBExpression, YDBTable, YDBColumn>, YDBExpression, YDBTable, YDBColumn> {

    public static final String TWIN_SUFFIX = "_twin";

    private final YDBGlobalState globalState;
    private YDBTable table;
    // the columns aggregates may read; non-empty only while a HAVING predicate is generated
    private List<YDBColumn> aggregateColumns = Collections.emptyList();

    public YDBOracleGenerator(YDBGlobalState globalState) {
        super(globalState);
        this.globalState = globalState;
    }

    public static boolean isTwin(YDBTable table) {
        return table.getName().endsWith(TWIN_SUFFIX);
    }

    /**
     * Chooses a random table of the schema; twins are left out in case the schema has been re-read.
     *
     * @return this generator
     */
    public YDBOracleGenerator setRandomTable() {
        return setTablesAndColumns(new AbstractTables<>(globalState.getSchema().getDatabaseTables()));
    }

    @Override
    public YDBOracleGenerator setTablesAndColumns(AbstractTables<YDBTable, YDBColumn> tables) {
        List<YDBTable> candidates = tables.getTables().stream().filter(t -> !isTwin(t)).collect(Collectors.toList());
        if (candidates.isEmpty()) {
            throw new IgnoreMeException();
        }
        table = Randomly.fromList(candidates);
        super.setTablesAndColumns(new AbstractTables<>(List.of(table)));
        return this;
    }

    public YDBTable getTable() {
        return table;
    }

    /**
     * The FROM item of the chosen table.
     *
     * @return the quoted table path
     */
    public String from() {
        return YDBGlobalState.quote(table.getPath());
    }

    public List<YDBColumn> getColumns() {
        return table.getColumns();
    }

    /**
     * The columns that may be GROUP BY keys or DISTINCT columns: Json and JsonDocument are not ("Expected hashable and
     * equatable type for key column", observed on YDB), the same types that are not comparable.
     *
     * @return the columns, non-empty
     */
    public List<YDBColumn> getGroupableColumns() {
        List<YDBColumn> groupable = table.getColumns().stream().filter(c -> c.getPrimitiveType().isComparable())
                .collect(Collectors.toList());
        if (groupable.isEmpty()) {
            throw new IgnoreMeException();
        }
        return groupable;
    }

    public static String asString(YDBExpression expr) {
        return YDBToStringVisitor.asString(expr);
    }

    public static String names(List<YDBColumn> columns) {
        return columns.stream().map(YDBColumn::getName).collect(Collectors.joining(", "));
    }

    /**
     * The three partitions of TLP for a random predicate p: p, NOT p, p IS NULL.
     *
     * @return the three predicates, printed
     */
    public String[] generatePartitions() {
        YDBExpression p = generatePredicate();
        return new String[] { asString(p), asString(negatePredicate(p)), asString(isNull(p)) };
    }

    /**
     * A random aggregate over a column of the table: MIN, MAX, SUM (numeric columns only), COUNT(column) or COUNT(*).
     *
     * @return the aggregate
     */
    public YDBOracleAggregate generateFoldableAggregate() {
        List<YDBColumn> summable = table.getColumns().stream()
                .filter(c -> YDBOracleAggregate.canSum(c.getPrimitiveType())).collect(Collectors.toList());
        List<YDBColumn> comparable = table.getColumns().stream().filter(c -> c.getPrimitiveType().isComparable())
                .collect(Collectors.toList());
        while (true) {
            YDBAggregateFunction function = Randomly.fromOptions(YDBAggregateFunction.values());
            switch (function) {
            case MIN:
            case MAX:
                if (comparable.isEmpty()) {
                    continue;
                }
                return new YDBOracleAggregate(function, Randomly.fromList(comparable));
            case SUM:
                if (summable.isEmpty()) {
                    continue;
                }
                return new YDBOracleAggregate(YDBAggregateFunction.SUM, Randomly.fromList(summable));
            case COUNT:
                return new YDBOracleAggregate(YDBAggregateFunction.COUNT,
                        Randomly.getBoolean() ? null : Randomly.fromList(table.getColumns()));
            default:
                throw new AssertionError();
            }
        }
    }

    /**
     * A Bool predicate for HAVING: its column references are only the grouping columns, and aggregates over any column
     * of the table appear where an operand of their result type is generated (e.g. <code>MIN(c1) &lt; 5</code>).
     *
     * @param groupColumns
     *            the GROUP BY columns, possibly none
     *
     * @return the predicate
     */
    public YDBExpression generateHavingPredicate(List<YDBColumn> groupColumns) {
        List<YDBColumn> saved = columns;
        aggregateColumns = table.getColumns();
        columns = groupColumns;
        try {
            return generatePredicate();
        } finally {
            columns = saved;
            aggregateColumns = Collections.emptyList();
        }
    }

    @Override
    protected YDBExpression generateExpression(YDBDataType type, int depth) {
        if (!aggregateColumns.isEmpty() && depth < globalState.getOptions().getMaxExpressionDepth()
                && Randomly.getBoolean()) {
            YDBOracleAggregate aggregate = aggregateOfType(type);
            if (aggregate != null) {
                return aggregate;
            }
        }
        return super.generateExpression(type, depth);
    }

    // SUM over Double is left out of predicates: its last bits depend on the order of summation, so a group near the
    // boundary could fall into two partitions or none
    private YDBOracleAggregate aggregateOfType(YDBDataType type) {
        List<YDBOracleAggregate> candidates = new ArrayList<>();
        for (YDBColumn column : aggregateColumns) {
            YDBDataType columnType = column.getPrimitiveType();
            if (columnType == type && type.isComparable()) {
                candidates.add(new YDBOracleAggregate(YDBAggregateFunction.MIN, column));
                candidates.add(new YDBOracleAggregate(YDBAggregateFunction.MAX, column));
            }
            if (type == YDBDataType.UINT64) {
                candidates.add(new YDBOracleAggregate(YDBAggregateFunction.COUNT, column));
            }
            if (type == YDBDataType.UINT64 && columnType.getKind() == YDBTypeKind.UNSIGNED
                    || type == YDBDataType.INT64 && columnType.getKind() == YDBTypeKind.SIGNED) {
                candidates.add(new YDBOracleAggregate(YDBAggregateFunction.SUM, column));
            }
        }
        if (type == YDBDataType.UINT64) {
            candidates.add(new YDBOracleAggregate(YDBAggregateFunction.COUNT, null));
        }
        return candidates.isEmpty() ? null : Randomly.fromList(candidates);
    }

    @Override
    public String generateOptimizedQueryString(YDBSelect select, YDBExpression whereCondition,
            boolean shouldUseAggregate) {
        String what = shouldUseAggregate ? "COUNT(*) AS cnt" : names(Randomly.nonEmptySubset(table.getColumns()));
        return "SELECT " + what + " FROM " + from() + " WHERE " + asString(whereCondition);
    }

    @Override
    public String generateUnoptimizedQueryString(YDBSelect select, YDBExpression whereCondition) {
        // IF(NULL, 1, 0) is 0: rows where the predicate is NULL or false are not counted
        String flag = "IF(" + asString(whereCondition) + ", 1, 0)";
        if (Randomly.getBoolean()) {
            return "SELECT " + flag + " AS cnt FROM " + from();
        }
        return "SELECT SUM(" + flag + ") AS cnt FROM " + from();
    }

}
