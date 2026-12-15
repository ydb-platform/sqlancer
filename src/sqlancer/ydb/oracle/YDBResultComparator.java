package sqlancer.ydb.oracle;

import java.io.IOException;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import sqlancer.IgnoreMeException;
import sqlancer.SQLGlobalState;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.ydb.YDBErrors;

/**
 * The result comparator of the oracles of this package. A result is read whole (all columns), each row becomes a list
 * of canonical strings, and two results are compared as multisets of rows (the order of rows in YQL is undefined
 * without ORDER BY) or, for a query with ORDER BY over a full order, as lists.
 *
 * <p>
 * Canonical values: SQL NULL is {@link #NULL}, distinct from the empty string and from the string "NULL"; a Double is
 * compared as a number (-0.0 equals 0.0, NaN equals NaN, +-inf equal themselves); binary String is compared byte for
 * byte; every other value is <code>getString</code> as is. Columns that hold SUM over Double are compared with an
 * absolute tolerance given by the oracle (see {@link #sumTolerance}), because the order of summation differs between
 * the sides; everything else is compared exactly.
 * </p>
 */
public final class YDBResultComparator {

    /** The canonical SQL NULL; a canonical string cannot equal this marker, see {@link #canonicalString}. */
    public static final String NULL = "\u0000NULL";

    private static final int MAX_MESSAGE_ROWS = 10;
    private static final int MAX_VALUE_LENGTH = 200;

    private YDBResultComparator() {
    }

    /**
     * Runs a query and reads its whole result. The query is written to the current log with --log-each-select, as
     * ComparatorHelper does.
     *
     * @param query
     *            the query
     * @param errors
     *            the expected errors: such an error skips the check through IgnoreMeException
     * @param state
     *            the global state
     *
     * @return the canonical rows
     */
    public static List<List<String>> getRows(String query, ExpectedErrors errors, SQLGlobalState<?, ?> state) {
        return getRows(query, errors, state, true);
    }

    /**
     * Runs a query and reads its whole result, canonical or as <code>getString</code> returns it (null for NULL).
     *
     * @param query
     *            the query
     * @param errors
     *            the expected errors: such an error skips the check through IgnoreMeException
     * @param state
     *            the global state
     * @param canonical
     *            whether to canonicalize the values (for comparison) or keep them raw (for copying)
     *
     * @return the rows
     */
    public static List<List<String>> getRows(String query, ExpectedErrors errors, SQLGlobalState<?, ?> state,
            boolean canonical) {
        if (state.getOptions().logEachSelect()) {
            state.getLogger().writeCurrent(query);
            try {
                state.getLogger().getCurrentFileWriter().flush();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }
        List<List<String>> rows = new ArrayList<>();
        // plain JDBC: SQLancerResultSet does not give the column count; the connection still skips transient errors
        try (Statement s = state.getConnection().createStatement(); ResultSet rs = s.executeQuery(query)) {
            ResultSetMetaData md = rs.getMetaData();
            int n = md.getColumnCount();
            boolean[] binary = new boolean[n];
            boolean[] isDouble = new boolean[n];
            for (int i = 0; i < n; i++) {
                // the driver names Double and Optional<Double> "Double" (observed on YDB)
                String typeName = md.getColumnTypeName(i + 1);
                binary[i] = "String".equals(typeName) || "Bytes".equals(typeName);
                isDouble[i] = "Double".equals(typeName) || "Float".equals(typeName);
            }
            while (rs.next()) {
                List<String> row = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    if (canonical && binary[i]) {
                        row.add(canonicalBytes(rs.getBytes(i + 1)));
                        continue;
                    }
                    String value = rs.getString(i + 1);
                    if (!canonical) {
                        row.add(value);
                    } else {
                        row.add(isDouble[i] ? canonicalDouble(value) : canonicalString(value));
                    }
                }
                rows.add(row);
            }
        } catch (SQLException e) {
            if (YDBErrors.isTransient(e)) {
                throw new IgnoreMeException();
            }
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t.getMessage() != null && errors.errorIsExpected(t.getMessage())) {
                    throw new IgnoreMeException();
                }
            }
            throw new AssertionError(query, e);
        }
        return rows;
    }

    static String canonicalString(String value) {
        if (value == null) {
            return NULL;
        }
        return value.startsWith("\u0000") ? "\u0000" + value : value;
    }

    static String canonicalBytes(byte[] value) {
        return value == null ? NULL : Base64.getEncoder().encodeToString(value);
    }

    static String canonicalDouble(String value) {
        if (value == null) {
            return NULL;
        }
        double d = Double.parseDouble(value);
        if (d == 0) {
            return "0.0"; // -0.0
        }
        return Double.toString(d); // NaN, Infinity, -Infinity are canonical already
    }

    /**
     * The absolute tolerance of SUM over a Double column whose non-NULL values lie in [lo, hi] and are n many: the
     * bound of the rounding error of summation in any order, (n - 1) * eps * sum |x| &lt;= n * n * eps * max |x|, with
     * a margin. If an infinity or an overflow is possible, the sum depends on the order itself (e.g. MAX + MAX - MAX is
     * inf or MAX), and the tolerance is infinite: the SUM column is not compared.
     *
     * @param lo
     *            MIN of the column, canonical
     * @param hi
     *            MAX of the column, canonical
     * @param count
     *            COUNT of the column
     *
     * @return the tolerance
     */
    public static double sumTolerance(String lo, String hi, long count) {
        if (lo.equals(NULL) || count == 0) {
            return 0;
        }
        double max = Math.max(Math.abs(Double.parseDouble(lo)), Math.abs(Double.parseDouble(hi)));
        double n = count + 3; // the partition queries add up to three partial sums
        if (!Double.isFinite(max) || max * n >= Double.MAX_VALUE / 4) {
            return Double.POSITIVE_INFINITY;
        }
        return 4 * n * n * Math.ulp(1.0) * max;
    }

    /**
     * Compares two results and throws AssertionError with both queries and the differing rows if they differ.
     *
     * @param left
     *            the rows of the first query
     * @param right
     *            the rows of the second query
     * @param ordered
     *            whether the order of rows matters (ORDER BY over a full order)
     * @param tolerances
     *            column index -&gt; absolute tolerance, for the columns that hold SUM over Double; empty otherwise
     * @param leftQuery
     *            the first query
     * @param rightQuery
     *            the second query
     * @param state
     *            the global state, whose oracle log gets the queries; may be null in tests
     */
    public static void assertEqual(List<List<String>> left, List<List<String>> right, boolean ordered,
            Map<Integer, Double> tolerances, String leftQuery, String rightQuery, SQLGlobalState<?, ?> state) {
        String difference = ordered ? orderedDifference(left, right, tolerances)
                : unorderedDifference(left, right, tolerances);
        if (difference == null) {
            return;
        }
        String message = "The results of the queries differ (" + left.size() + " and " + right.size() + " rows"
                + (ordered ? ", ordered" : "") + ")" + System.lineSeparator() + "-- " + leftQuery + ";"
                + System.lineSeparator() + "-- " + rightQuery + ";" + System.lineSeparator() + difference;
        if (state != null) {
            // one entry per line: the log of a failure gets both queries and the difference as comments
            for (String line : message.split(System.lineSeparator())) {
                state.getState().getLocalState().log(line.startsWith("-- ") ? line : "-- " + line);
            }
        }
        throw new AssertionError(message);
    }

    private static String orderedDifference(List<List<String>> left, List<List<String>> right,
            Map<Integer, Double> tolerances) {
        for (int i = 0; i < Math.max(left.size(), right.size()); i++) {
            List<String> l = i < left.size() ? left.get(i) : null;
            List<String> r = i < right.size() ? right.get(i) : null;
            if (l == null || r == null || !rowsEqual(l, r, tolerances)) {
                return "first difference at row " + i + ": " + showRow(l) + " vs " + showRow(r);
            }
        }
        return null;
    }

    // rows are grouped by their exact columns; within a group, the rows are sorted by their tolerant columns and
    // compared pairwise
    static String unorderedDifference(List<List<String>> left, List<List<String>> right,
            Map<Integer, Double> tolerances) {
        Map<List<String>, List<List<String>>> leftGroups = group(left, tolerances);
        Map<List<String>, List<List<String>>> rightGroups = group(right, tolerances);
        List<List<String>> onlyLeft = new ArrayList<>();
        List<List<String>> onlyRight = new ArrayList<>();
        for (Map.Entry<List<String>, List<List<String>>> e : leftGroups.entrySet()) {
            List<List<String>> l = e.getValue();
            List<List<String>> r = rightGroups.getOrDefault(e.getKey(), List.of());
            int common = Math.min(l.size(), r.size());
            for (int i = 0; i < common; i++) {
                if (!rowsEqual(l.get(i), r.get(i), tolerances)) {
                    onlyLeft.add(l.get(i));
                    onlyRight.add(r.get(i));
                }
            }
            onlyLeft.addAll(l.subList(common, l.size()));
            onlyRight.addAll(r.subList(common, r.size()));
        }
        for (Map.Entry<List<String>, List<List<String>>> e : rightGroups.entrySet()) {
            if (!leftGroups.containsKey(e.getKey())) {
                onlyRight.addAll(e.getValue());
            }
        }
        if (onlyLeft.isEmpty() && onlyRight.isEmpty()) {
            return null;
        }
        return "rows only in the first result (" + onlyLeft.size() + "): " + show(onlyLeft) + System.lineSeparator()
                + "rows only in the second result (" + onlyRight.size() + "): " + show(onlyRight);
    }

    private static Map<List<String>, List<List<String>>> group(List<List<String>> rows,
            Map<Integer, Double> tolerances) {
        Map<List<String>, List<List<String>>> groups = new HashMap<>();
        for (List<String> row : rows) {
            List<String> key = new ArrayList<>(row);
            for (int column : tolerances.keySet()) {
                if (column < key.size()) {
                    key.set(column, null);
                }
            }
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
        }
        Comparator<List<String>> byTolerant = (a, b) -> {
            for (int column : new TreeMap<>(tolerances).keySet()) {
                int c = Double.compare(number(a.get(column)), number(b.get(column)));
                if (c != 0) {
                    return c;
                }
            }
            return 0;
        };
        if (!tolerances.isEmpty()) {
            groups.values().forEach(g -> g.sort(byTolerant));
        }
        return groups;
    }

    private static double number(String value) {
        return value.equals(NULL) ? Double.NEGATIVE_INFINITY : Double.parseDouble(value);
    }

    private static boolean rowsEqual(List<String> l, List<String> r, Map<Integer, Double> tolerances) {
        if (l.size() != r.size()) {
            return false;
        }
        for (int i = 0; i < l.size(); i++) {
            String a = l.get(i);
            String b = r.get(i);
            if (a.equals(b)) {
                continue;
            }
            Double tolerance = tolerances.get(i);
            if (tolerance == null || a.equals(NULL) || b.equals(NULL)) {
                return false;
            }
            if (tolerance.isInfinite()) {
                continue;
            }
            double x = Double.parseDouble(a);
            double y = Double.parseDouble(b);
            double difference = Math.abs(x - y);
            if (Double.isNaN(difference) || difference > tolerance) {
                return false;
            }
        }
        return true;
    }

    private static String show(List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(rows.size(), MAX_MESSAGE_ROWS); i++) {
            sb.append(i == 0 ? "" : ", ").append(showRow(rows.get(i)));
        }
        if (rows.size() > MAX_MESSAGE_ROWS) {
            sb.append(", ... (").append(rows.size() - MAX_MESSAGE_ROWS).append(" more)");
        }
        return sb.toString();
    }

    private static String showRow(List<String> row) {
        if (row == null) {
            return "(no row)";
        }
        String[] values = row.stream().map(v -> {
            if (v.equals(NULL)) {
                return "NULL";
            }
            String s = v.length() > MAX_VALUE_LENGTH ? v.substring(0, MAX_VALUE_LENGTH) + "..." : v;
            return "'" + s + "'";
        }).toArray(String[]::new);
        return Arrays.toString(values);
    }

}
