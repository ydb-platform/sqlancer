package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import sqlancer.IgnoreMeException;
import sqlancer.Randomly;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;
import sqlancer.ydb.ast.YDBConstant;

/**
 * Pieces shared by the DML generators: choosing tables and columns, literal rows, predicates, and matching the columns
 * of a source table to the columns of a target table by type.
 */
public final class YDBDmlCommon {

    /** The largest number of rows of a VALUES list; bigger batches go through BulkUpsert and ... SELECT. */
    public static final int MAX_VALUES_ROWS = 100;

    /** Probability of a DELETE or UPDATE without WHERE. */
    static final double NO_WHERE_PROBABILITY = 0.05;

    /**
     * Probability that a statement reading another table reads one of the other store kind (row vs column), when the
     * database has both. Such a write is rejected by the database (YDBErrors.addMixedStoreWriteErrors), so it is rare.
     */
    static final double MIX_KINDS_PROBABILITY = 0.1;

    private YDBDmlCommon() {
    }

    static YDBTable randomTable(YDBGlobalState globalState) {
        return globalState.getSchema().getRandomTable();
    }

    static List<YDBTable> tablesOf(YDBGlobalState globalState, YDBStoreType storeType) {
        return globalState.getSchema().getDatabaseTables().stream().filter(t -> t.getStoreType() == storeType)
                .collect(Collectors.toList());
    }

    static YDBTable randomTableOf(YDBGlobalState globalState, YDBStoreType storeType) {
        List<YDBTable> tables = tablesOf(globalState, storeType);
        if (tables.isEmpty()) {
            throw new IgnoreMeException();
        }
        return Randomly.fromList(tables);
    }

    /**
     * A table to read from in a statement that writes <code>target</code>: the target itself or another table of the
     * same store kind, or a table of the other kind if <code>mixKinds</code>.
     *
     * @param globalState
     *            the state
     * @param target
     *            the written table
     * @param mixKinds
     *            whether a table of the other store kind may be chosen
     *
     * @return the source table
     */
    static YDBTable sourceTable(YDBGlobalState globalState, YDBTable target, boolean mixKinds) {
        if (mixKinds) {
            return otherKindTable(globalState, target);
        }
        return Randomly.fromList(tablesOf(globalState, target.getStoreType()));
    }

    /**
     * Whether a statement that reads a second table should read one of the other store kind this time.
     *
     * @param globalState
     *            the state
     *
     * @return true only if the database has both kinds, and then with {@link #MIX_KINDS_PROBABILITY}
     */
    static boolean mixKinds(YDBGlobalState globalState) {
        return !tablesOf(globalState, YDBStoreType.ROW).isEmpty()
                && !tablesOf(globalState, YDBStoreType.COLUMN).isEmpty()
                && Randomly.getPercentage() < MIX_KINDS_PROBABILITY;
    }

    /**
     * A table of the other store kind, to read from in a statement that writes <code>target</code>.
     *
     * @param globalState
     *            the state
     * @param target
     *            the written table
     *
     * @return a table of the other kind
     */
    static YDBTable otherKindTable(YDBGlobalState globalState, YDBTable target) {
        return randomTableOf(globalState,
                target.getStoreType() == YDBStoreType.ROW ? YDBStoreType.COLUMN : YDBStoreType.ROW);
    }

    /**
     * <code>verb INTO table (columns) VALUES (...), ...</code>: every NOT NULL column and a random subset of the
     * Optional ones, literals of exactly the column types, NULL only in Optional columns.
     *
     * @param globalState
     *            the state
     * @param verb
     *            INSERT, UPSERT or REPLACE
     * @param table
     *            the written table
     *
     * @return the statement text
     */
    public static String valuesWrite(YDBGlobalState globalState, String verb, YDBTable table) {
        Randomly r = globalState.getRandomly();
        List<YDBColumn> columns = writeColumns(table);
        return verb + " INTO " + path(globalState, table) + " (" + names(columns) + ") VALUES "
                + valuesRows(r, columns, valuesRowCount(r));
    }

    public static String path(YDBGlobalState globalState, YDBTable table) {
        return globalState.getQuotedTablePath(table.getName());
    }

    public static List<YDBColumn> keyColumns(YDBTable table) {
        return table.getColumns().stream().filter(YDBColumn::isPrimaryKey).collect(Collectors.toList());
    }

    public static List<YDBColumn> nonKeyColumns(YDBTable table) {
        return table.getColumns().stream().filter(c -> !c.isPrimaryKey()).collect(Collectors.toList());
    }

    /**
     * The columns of a write of new rows: every NOT NULL column (a new row without one fails with "Missing not null
     * column in input") and a random subset of the Optional ones, in table order.
     *
     * @param table
     *            the table
     *
     * @return the columns
     */
    public static List<YDBColumn> writeColumns(YDBTable table) {
        List<YDBColumn> columns = new ArrayList<>();
        for (YDBColumn column : table.getColumns()) {
            if (!column.isOptional() || Randomly.getBoolean()) {
                columns.add(column);
            }
        }
        return columns;
    }

    public static String names(List<YDBColumn> columns) {
        return columns.stream().map(YDBColumn::getName).collect(Collectors.joining(", "));
    }

    /**
     * A literal for a column: NULL sometimes, but only for an Optional column.
     *
     * @param r
     *            the source of randomness
     * @param column
     *            the column
     *
     * @return the literal text
     */
    public static String literal(Randomly r, YDBColumn column) {
        YDBConstant value = column.isOptional() && Randomly.getBooleanWithRatherLowProbability()
                ? YDBConstant.createNull() : YDBExpressionGenerator.generateLiteral(r, column.getPrimitiveType());
        return YDBToStringVisitor.asString(value);
    }

    /**
     * The number of rows of a VALUES list: mostly a few, sometimes up to {@link #MAX_VALUES_ROWS}.
     *
     * @param r
     *            the source of randomness
     *
     * @return the number of rows, at least 1
     */
    static int valuesRowCount(Randomly r) {
        if (Randomly.getBooleanWithSmallProbability()) {
            return r.getInteger(20, MAX_VALUES_ROWS + 1);
        }
        return r.getInteger(1, 6);
    }

    public static String valuesRows(Randomly r, List<YDBColumn> columns, int nrRows) {
        StringBuilder sb = new StringBuilder();
        for (int row = 0; row < nrRows; row++) {
            if (row != 0) {
                sb.append(", ");
            }
            sb.append('(');
            for (int i = 0; i < columns.size(); i++) {
                if (i != 0) {
                    sb.append(", ");
                }
                sb.append(literal(r, columns.get(i)));
            }
            sb.append(')');
        }
        return sb.toString();
    }

    /**
     * A deterministic Bool predicate over the columns of one table (the typed expression generator, which has no
     * non-deterministic functions).
     *
     * @param globalState
     *            the state
     * @param columns
     *            the columns the predicate may refer to
     *
     * @return the predicate text
     */
    public static String predicate(YDBGlobalState globalState, List<YDBColumn> columns) {
        YDBExpressionGenerator gen = new YDBExpressionGenerator(globalState);
        gen.setColumns(columns);
        return YDBToStringVisitor.asString(gen.generatePredicate());
    }

    static String whereClause(YDBGlobalState globalState, YDBTable table) {
        if (Randomly.getPercentage() < NO_WHERE_PROBABILITY) {
            return "";
        }
        return " WHERE " + predicate(globalState, table.getColumns());
    }

    /**
     * Matches target columns to source columns of exactly the same type. A NOT NULL target only takes a NOT NULL source
     * (an Optional value cannot go into a NOT NULL column); an Optional target takes either. A source column of the
     * same name is preferred, so that copying a table into itself mostly keeps its keys.
     *
     * @param targets
     *            the columns to fill
     * @param sources
     *            the columns available in the source
     *
     * @return for each target column that has a match, the chosen source column, in target order
     */
    public static Map<YDBColumn, YDBColumn> matchColumns(List<YDBColumn> targets, List<YDBColumn> sources) {
        Map<YDBColumn, YDBColumn> match = new LinkedHashMap<>();
        for (YDBColumn target : targets) {
            List<YDBColumn> candidates = sources.stream().filter(s -> canFill(target, s)).collect(Collectors.toList());
            if (candidates.isEmpty()) {
                continue;
            }
            YDBColumn chosen = null;
            if (!Randomly.getBooleanWithRatherLowProbability()) {
                chosen = candidates.stream().filter(s -> s.getName().equals(target.getName())).findFirst().orElse(null);
            }
            match.put(target, chosen != null ? chosen : Randomly.fromList(candidates));
        }
        return match;
    }

    /**
     * Whether values of a source column can be written into a target column without a cast or a NULL check.
     *
     * @param target
     *            the written column
     * @param source
     *            the read column
     *
     * @return whether the types are equal and an Optional source does not go into a NOT NULL target
     */
    public static boolean canFill(YDBColumn target, YDBColumn source) {
        return source.getPrimitiveType() == target.getPrimitiveType() && (target.isOptional() || !source.isOptional());
    }

    /**
     * The select list <code>src AS target, ...</code> of a write ... SELECT for matched columns; a NOT NULL target
     * without a match gets a literal, an Optional target without a match is left out of <code>targets</code>.
     *
     * @param r
     *            the source of randomness
     * @param targets
     *            the written columns, in order; Optional columns without a match must already be removed
     * @param match
     *            the matched source columns
     *
     * @return the select list
     */
    static String selectList(Randomly r, List<YDBColumn> targets, Map<YDBColumn, YDBColumn> match) {
        List<String> items = new ArrayList<>();
        for (YDBColumn target : targets) {
            YDBColumn source = match.get(target);
            String value = source != null ? source.getName() : literal(r, target);
            items.add(value + " AS " + target.getName());
        }
        return String.join(", ", items);
    }

}
