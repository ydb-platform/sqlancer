package sqlancer.ydb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBCompositeDataType;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.gen.YDBBulkUpsertGenerator;
import sqlancer.ydb.gen.YDBDmlCommon;
import sqlancer.ydb.gen.YDBTransactionGenerator;
import sqlancer.ydb.oracle.YDBDmlOracle;
import sqlancer.ydb.oracle.YDBDmlOracle.Check;

/** Offline checks of the DML logic: column matching for write ... SELECT, BulkUpsert rows, transaction text. */
public class TestYDBDml {

    private static YDBColumn column(String name, YDBDataType type, boolean optional, boolean key) {
        return new YDBColumn(name, new YDBCompositeDataType(type, optional), key);
    }

    @Test
    public void testCanFill() {
        YDBColumn notNullInt = column("a", YDBDataType.INT64, false, false);
        YDBColumn optionalInt = column("b", YDBDataType.INT64, true, false);
        YDBColumn notNullText = column("c", YDBDataType.UTF8, false, false);
        assertTrue(YDBDmlCommon.canFill(optionalInt, notNullInt));
        assertTrue(YDBDmlCommon.canFill(optionalInt, optionalInt));
        assertTrue(YDBDmlCommon.canFill(notNullInt, notNullInt));
        assertFalse(YDBDmlCommon.canFill(notNullInt, optionalInt)); // an Optional value into a NOT NULL column
        assertFalse(YDBDmlCommon.canFill(notNullInt, notNullText)); // different types
        assertFalse(YDBDmlCommon.canFill(optionalInt, column("d", YDBDataType.INT32, false, false)));
    }

    @Test
    public void testMatchColumns() {
        YDBColumn key = column("k", YDBDataType.INT64, false, true);
        YDBColumn optionalText = column("t", YDBDataType.UTF8, true, false);
        YDBColumn notNullBool = column("b", YDBDataType.BOOL, false, false);
        YDBColumn sourceOptionalInt = column("x", YDBDataType.INT64, true, false);
        YDBColumn sourceText = column("y", YDBDataType.UTF8, false, false);
        for (int i = 0; i < 100; i++) {
            Map<YDBColumn, YDBColumn> match = YDBDmlCommon.matchColumns(List.of(key, optionalText, notNullBool),
                    List.of(sourceOptionalInt, sourceText));
            assertNull(match.get(key)); // the only Int64 source is Optional
            assertSame(sourceText, match.get(optionalText));
            assertNull(match.get(notNullBool));
        }
        YDBColumn sameName = column("t", YDBDataType.UTF8, true, false);
        YDBColumn otherName = column("u", YDBDataType.UTF8, true, false);
        int sameNameChosen = 0;
        for (int i = 0; i < 200; i++) {
            if (YDBDmlCommon.matchColumns(List.of(optionalText), List.of(otherName, sameName))
                    .get(optionalText) == sameName) {
                sameNameChosen++;
            }
        }
        assertTrue(sameNameChosen > 100, "a source column of the same name is preferred: " + sameNameChosen);
    }

    @Test
    public void testBulkRows() {
        List<YDBColumn> columns = Arrays.asList(column("k", YDBDataType.UINT64, false, true),
                column("s", YDBDataType.UTF8, true, false), column("ts", YDBDataType.TIMESTAMP, false, false));
        List<List<Object>> rows = YDBBulkUpsertGenerator.rows(columns, 500, 42);
        assertEquals(rows, YDBBulkUpsertGenerator.rows(columns, 500, 42)); // the seed reproduces the batch
        assertEquals(500, rows.size());
        boolean sawNull = false;
        for (List<Object> row : rows) {
            assertTrue(row.get(0) instanceof Long);
            assertTrue(row.get(2) instanceof Long);
            sawNull |= row.get(1) == null;
        }
        assertTrue(sawNull, "NULL is generated for the Optional column");
        assertEquals(
                "UPSERT INTO `p/d/t` (k, s, ts) VALUES (18446744073709551615ul, NULL, "
                        + "Timestamp(\"1970-01-01T00:00:01.000000Z\"))",
                YDBBulkUpsertGenerator.equivalentUpsert("`p/d/t`", columns,
                        List.of(Arrays.asList(-1L, null, 1_000_000L))));
        assertEquals(500, YDBBulkUpsertGenerator.toListValue(columns, rows).size());
    }

    @Test
    public void testTransactionText() {
        YDBTransaction tx = new YDBTransaction(
                List.of(new SQLQueryAdapter("UPSERT INTO `p/d/t` (k) VALUES (1l)"),
                        new SQLQueryAdapter("DELETE FROM `p/d/t` WHERE k = 1l")),
                YDBTxMode.SERIALIZABLE_RW, false, new ExpectedErrors(), false);
        String text = tx.getQueryString();
        assertTrue(text.startsWith("-- BEGIN TRANSACTION SERIALIZABLE_RW"), text);
        assertTrue(text.contains(
                "setAutoCommit(false)\nUPSERT INTO `p/d/t` (k) VALUES (1l);\nDELETE FROM `p/d/t` WHERE k = 1l;\nROLLBACK;"),
                text);
        assertTrue(text.endsWith("-- transaction outcome: not executed"), text);
    }

    @Test
    void dmlOracleCheckSelection() {
        for (int choice = 0; choice < 10; choice++) {
            assertSame(Check.UPDATE, YDBDmlOracle.pickCheck(Check.UPDATE, choice)); // a single check narrows a run
        }
        assertSame(Check.DELETE, YDBDmlOracle.pickCheck(Check.ALL, 0));
        assertSame(Check.UPDATE, YDBDmlOracle.pickCheck(Check.ALL, 2));
        assertSame(Check.INSERT, YDBDmlOracle.pickCheck(Check.ALL, 5));
        assertSame(Check.ROLLBACK, YDBDmlOracle.pickCheck(Check.ALL, 9));
    }

    @Test
    void oracleReadErrorsStayOffStatements() {
        String message = "Status{code = PRECONDITION_FAILED, issues = [Not enough resources to execute query. TraceId: x]}";
        ExpectedErrors oracleReads = new ExpectedErrors();
        YDBErrors.addOracleReadErrors(oracleReads);
        assertTrue(oracleReads.errorIsExpected(message));
        assertFalse(YDBTransactionGenerator.statementErrors().errorIsExpected(message));
    }

}
