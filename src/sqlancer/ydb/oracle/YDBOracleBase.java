package sqlancer.ydb.oracle;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import sqlancer.IgnoreMeException;
import sqlancer.Reproducer;
import sqlancer.common.oracle.AbstractComparisonReproducer;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.oracle.TestOracleUtils;
import sqlancer.common.oracle.UnexpectedErrorReproducer;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.ydb.YDBBugs;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.ast.YDBOracleAggregate;
import sqlancer.ydb.bugs.YDBKnownBug;

/**
 * Common part of the oracles of this package: the generator, the expected errors, running a query through
 * {@link YDBResultComparator} (which logs it) and comparing two queries.
 */
abstract class YDBOracleBase implements TestOracle<YDBGlobalState> {

    protected final YDBGlobalState state;
    protected final YDBOracleGenerator gen;
    protected final ExpectedErrors errors = new ExpectedErrors();
    private String lastQuery;
    private Reproducer<YDBGlobalState> reproducer;

    YDBOracleBase(YDBGlobalState state) {
        this.state = state;
        this.gen = new YDBOracleGenerator(state);
        YDBErrors.addExpressionErrors(errors);
    }

    @Override
    public String getLastQueryString() {
        return lastQuery;
    }

    protected List<List<String>> rows(String query) {
        lastQuery = query;
        return YDBResultComparator.getRows(query, errors, state);
    }

    /**
     * Runs both queries and compares their results; AssertionError if they differ.
     *
     * @param first
     *            the first query
     * @param second
     *            the second query
     * @param ordered
     *            whether the order of rows is fully defined by ORDER BY and must match
     * @param tolerances
     *            column index -&gt; tolerance for the columns with SUM over Double
     */
    protected void compare(String first, String second, boolean ordered, Map<Integer, Double> tolerances) {
        List<List<String>> left;
        List<List<String>> right;
        try {
            left = rows(first);
            right = rows(second);
        } catch (AssertionError unexpectedError) {
            reproducer = new UnexpectedErrorReproducer<>(g -> {
                YDBResultComparator.getRows(first, errors, g);
                YDBResultComparator.getRows(second, errors, g);
            }, TestOracleUtils.getUnexpectedErrorMessage(unexpectedError), queryLines(first, second));
            throw unexpectedError;
        }
        reproducer = new ComparisonReproducer(first, second, ordered, tolerances);
        try {
            YDBResultComparator.assertEqual(left, right, ordered, tolerances, first, second, state);
        } catch (AssertionError mismatch) {
            if (!ordered && tolerances.isEmpty() && gen.getTable() != null) {
                YDBKnownBug known = YDBKnownMismatch.find(gen.getTable(), gen.from(), first, second, left, right);
                if (known != null) {
                    reproducer = null;
                    YDBBugs.report(known, mismatch.getMessage());
                    throw new IgnoreMeException();
                }
            }
            throw mismatch;
        }
        // a later failure outside compare must not report these queries
        reproducer = null;
    }

    @Override
    public Reproducer<YDBGlobalState> getLastReproducer() {
        return reproducer;
    }

    private static String queryLines(String first, String second) {
        return "-- " + first + ";" + System.lineSeparator() + "-- " + second + ";" + System.lineSeparator();
    }

    private final class ComparisonReproducer extends AbstractComparisonReproducer<YDBGlobalState, List<List<String>>> {

        private final String first;
        private final String second;
        private final boolean ordered;
        private final Map<Integer, Double> tolerances;

        ComparisonReproducer(String first, String second, boolean ordered, Map<Integer, Double> tolerances) {
            this.first = first;
            this.second = second;
            this.ordered = ordered;
            this.tolerances = tolerances;
        }

        @Override
        protected List<List<String>> evaluateOriginal(YDBGlobalState globalState) {
            return YDBResultComparator.getRows(first, errors, globalState);
        }

        @Override
        protected List<List<String>> evaluateTransformed(YDBGlobalState globalState) {
            return YDBResultComparator.getRows(second, errors, globalState);
        }

        @Override
        protected boolean sidesDiffer(List<List<String>> original, List<List<String>> transformed,
                YDBGlobalState globalState) {
            try {
                YDBResultComparator.assertEqual(original, transformed, ordered, tolerances, first, second, null);
            } catch (AssertionError mismatch) {
                return true;
            }
            return false;
        }

        @Override
        protected String mismatchHeaderLine() {
            return "-- On the database set up by the statements above, the result sets of the following"
                    + " queries mismatch:";
        }

        @Override
        protected void appendQueryLines(StringBuilder sb) {
            sb.append(queryLines(first, second));
        }
    }

    /**
     * The tolerances of the SUM over Double columns among the aggregates, from MIN, MAX and COUNT of the summed column
     * over the whole source table (a bound for every group and every partition of it).
     *
     * @param aggregates
     *            the aggregates of the select list
     * @param offset
     *            the index of the first aggregate in the select list
     * @param from
     *            the source table
     *
     * @return column index -&gt; tolerance
     */
    protected Map<Integer, Double> tolerances(List<YDBOracleAggregate> aggregates, int offset, String from) {
        Map<Integer, Double> tolerances = new HashMap<>();
        for (int i = 0; i < aggregates.size(); i++) {
            if (aggregates.get(i).isSumOverDouble()) {
                String c = aggregates.get(i).getColumn().getName();
                List<String> r = rows(
                        "SELECT MIN(" + c + ") AS lo, MAX(" + c + ") AS hi, COUNT(" + c + ") AS n FROM " + from).get(0);
                tolerances.put(offset + i,
                        YDBResultComparator.sumTolerance(r.get(0), r.get(1), Long.parseLong(r.get(2))));
            }
        }
        return tolerances;
    }

    /**
     * The select list of aggregates with the aliases a0, a1, ...: UNION ALL matches columns by name, so every branch
     * names them the same.
     *
     * @param aggregates
     *            the aggregates
     *
     * @return the printed list
     */
    protected static String aggregateList(List<YDBOracleAggregate> aggregates) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < aggregates.size(); i++) {
            sb.append(i == 0 ? "" : ", ").append(YDBOracleGenerator.asString(aggregates.get(i))).append(" AS a")
                    .append(i);
        }
        return sb.toString();
    }

    protected static String unionAll(List<String> branches) {
        return String.join(" UNION ALL ", branches);
    }

    protected static List<String> branches(String prefix, String[] partitions, String suffix) {
        return List.of(partitions).stream().map(p -> prefix + p + suffix).collect(Collectors.toList());
    }

}
