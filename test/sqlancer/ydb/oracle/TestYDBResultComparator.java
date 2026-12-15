package sqlancer.ydb.oracle;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;

public class TestYDBResultComparator {

    private static final String NULL = YDBResultComparator.NULL;

    private static List<String> row(String... values) {
        return Arrays.asList(values);
    }

    private static void equal(List<List<String>> l, List<List<String>> r, boolean ordered, Map<Integer, Double> t) {
        YDBResultComparator.assertEqual(l, r, ordered, t, "q1", "q2", null);
    }

    private static void differ(List<List<String>> l, List<List<String>> r, boolean ordered, Map<Integer, Double> t) {
        assertThrows(AssertionError.class, () -> equal(l, r, ordered, t));
    }

    @Test
    public void testKnownMismatchIncludesBothBagsAndQuery() {
        List<List<String>> left = List.of(row("a", "bc"), row("ab", "c"));
        List<List<String>> right = List.of(row("a", "bc"));
        YDBKnownMismatch.validateSignatures();
        YDBTable table = new YDBTable("t", "d/t", List.of(), YDBStoreType.ROW);
        assertNull(YDBKnownMismatch.find(table, "`d/t`", "q1", "q2", left, right));
        differ(left, right, false, Map.of());
        String key = YDBKnownMismatch.fingerprint("t", "q1", "q2", left, right);
        assertEquals(key, YDBKnownMismatch.fingerprint("t", "q1", "q2", List.of(left.get(1), left.get(0)), right));
        assertNotEquals(key, YDBKnownMismatch.fingerprint("t", "q1", "q2", left, List.of(row("ab", "c"))));
        assertNotEquals(key, YDBKnownMismatch.fingerprint("t", "q1", "q2", left, List.of(right.get(0), right.get(0))));
        assertNotEquals(key, YDBKnownMismatch.fingerprint("t", "q1", "q3", left, right));
        assertNotEquals(key, YDBKnownMismatch.fingerprint("t", "q1", "q2", right, left));
    }

    @Test
    public void testOrderOfRowsDoesNotMatter() {
        equal(List.of(row("1", "a"), row("2", NULL)), List.of(row("2", NULL), row("1", "a")), false, Map.of());
    }

    @Test
    public void testDifferentRowsDiffer() {
        AssertionError e = assertThrows(AssertionError.class,
                () -> equal(List.of(row("1"), row("2")), List.of(row("1"), row("3")), false, Map.of()));
        assertTrue(e.getMessage().contains("q1") && e.getMessage().contains("q2") && e.getMessage().contains("'3'"));
    }

    @Test
    public void testDuplicatesMatter() {
        differ(List.of(row("1"), row("1")), List.of(row("1")), false, Map.of());
        differ(List.of(row("1"), row("1"), row("2")), List.of(row("1"), row("2"), row("2")), false, Map.of());
    }

    @Test
    public void testNullIsNotEmptyStringOrNullString() {
        String canonicalNull = YDBResultComparator.canonicalString(null);
        assertEquals(NULL, canonicalNull);
        differ(List.of(row(canonicalNull)), List.of(row(YDBResultComparator.canonicalString(""))), false, Map.of());
        differ(List.of(row(canonicalNull)), List.of(row(YDBResultComparator.canonicalString("null"))), false, Map.of());
        differ(List.of(row(canonicalNull)), List.of(row(YDBResultComparator.canonicalString("NULL"))), false, Map.of());
        assertEquals(NULL, YDBResultComparator.canonicalDouble(null));
    }

    @Test
    public void testStructuredRows() {
        differ(List.of(row("a | b", "c")), List.of(row("a", "b | c")), false, Map.of());
        differ(List.of(row(NULL)), List.of(row(YDBResultComparator.canonicalString(NULL))), false, Map.of());
        differ(List.of(row(YDBResultComparator.canonicalBytes(new byte[] { (byte) 0x80 }))),
                List.of(row(YDBResultComparator.canonicalBytes(new byte[] { (byte) 0xff }))), false, Map.of());
        assertEquals(NULL, YDBResultComparator.canonicalBytes(null));
        // Same total count and same number of updated values, but the wrong key changed.
        differ(List.of(row("1", "new"), row("2", "old")), List.of(row("1", "old"), row("2", "new")), false, Map.of());
    }

    @Test
    public void testDoubles() {
        assertEquals(YDBResultComparator.canonicalDouble("0.0"), YDBResultComparator.canonicalDouble("-0.0"));
        assertEquals(YDBResultComparator.canonicalDouble("NaN"), YDBResultComparator.canonicalDouble("NaN"));
        assertEquals(YDBResultComparator.canonicalDouble("1.0E300"), YDBResultComparator.canonicalDouble("1e300"));
        assertTrue(!YDBResultComparator.canonicalDouble("Infinity")
                .equals(YDBResultComparator.canonicalDouble("-Infinity")));
        // exact unless a tolerance is given
        differ(List.of(row(YDBResultComparator.canonicalDouble("0.30000000000000004"))),
                List.of(row(YDBResultComparator.canonicalDouble("0.3"))), false, Map.of());
    }

    @Test
    public void testOrderedModeCatchesPermutation() {
        equal(List.of(row("1"), row("2")), List.of(row("1"), row("2")), true, Map.of());
        differ(List.of(row("1"), row("2")), List.of(row("2"), row("1")), true, Map.of());
        differ(List.of(row("1"), row("2")), List.of(row("1")), true, Map.of());
    }

    @Test
    public void testToleranceOnlyForSumColumns() {
        double tolerance = YDBResultComparator.sumTolerance("-1.0", "1.0", 10);
        assertTrue(tolerance > 0 && tolerance < 1e-10);
        List<List<String>> left = List.of(row("0.30000000000000004", "0.30000000000000004"));
        List<List<String>> right = List.of(row("0.3", "0.30000000000000004"));
        // column 0 holds SUM over Double: equal within the tolerance
        assertDoesNotThrow(() -> equal(left, right, false, Map.of(0, tolerance)));
        // column 1 has no tolerance: compared exactly
        differ(List.of(row("1", "0.30000000000000004")), List.of(row("1", "0.3")), false, Map.of(0, tolerance));
        differ(List.of(row("0.4")), List.of(row("0.3")), false, Map.of(0, tolerance));
        // NULL is never within a tolerance of a number
        differ(List.of(row(NULL)), List.of(row("0.0")), false, Map.of(0, tolerance));
        // a possible overflow or infinity makes the sum order-dependent: not compared
        assertEquals(Double.POSITIVE_INFINITY, YDBResultComparator.sumTolerance("Infinity", "1.0", 3));
    }

    @Test
    public void testTwinLiterals() {
        assertEquals("Double(\"inf\")", YDBTwinOracle.literal(sqlancer.ydb.YDBSchema.YDBDataType.DOUBLE, "Infinity"));
        assertEquals("Uint64(\"18446744073709551615\")",
                YDBTwinOracle.literal(sqlancer.ydb.YDBSchema.YDBDataType.UINT64, "18446744073709551615"));
        assertEquals("NULL", YDBTwinOracle.literal(sqlancer.ydb.YDBSchema.YDBDataType.INT32, null));
        assertEquals("Date(\"2105-12-31\")",
                YDBTwinOracle.literal(sqlancer.ydb.YDBSchema.YDBDataType.DATE, "2105-12-31"));
        assertEquals("Datetime(\"1970-01-01T00:00:00Z\")",
                YDBTwinOracle.literal(sqlancer.ydb.YDBSchema.YDBDataType.DATETIME, "1970-01-01T00:00"));
        assertEquals("Datetime(\"2105-12-31T23:59:59Z\")",
                YDBTwinOracle.literal(sqlancer.ydb.YDBSchema.YDBDataType.DATETIME, "2105-12-31T23:59:59"));
    }

}
