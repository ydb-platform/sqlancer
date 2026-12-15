package sqlancer.ydb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import sqlancer.MainOptions;
import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.schema.AbstractTables;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBCompositeDataType;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.ast.YDBCall;
import sqlancer.ydb.ast.YDBColumnReference;
import sqlancer.ydb.ast.YDBConstant;
import sqlancer.ydb.ast.YDBExpression;
import sqlancer.ydb.gen.YDBAggregateFunction;
import sqlancer.ydb.gen.YDBExpressionGenerator;
import sqlancer.ydb.gen.YDBFunction;

/**
 * Types, literals and the expression generator without a database: every type has a literal and is recognised by its
 * SDK name, the generator produces expressions of every type on a schema with all types, and every catalog entry prints
 * as many arguments as it declares.
 */
public class TestYDBTypes {

    static YDBGlobalState state() {
        YDBGlobalState state = new YDBGlobalState();
        state.setRandomly(new Randomly(42));
        state.setMainOptions(MainOptions.DEFAULT_OPTIONS);
        state.setDbmsSpecificOptions(new YDBOptions());
        return state;
    }

    static YDBTable tableWithAllTypes(YDBStoreType storeType) {
        List<YDBColumn> columns = new ArrayList<>();
        int i = 0;
        for (YDBDataType type : YDBDataType.values()) {
            columns.add(new YDBColumn("c" + i++, new YDBCompositeDataType(type, i % 2 == 0), false));
        }
        YDBTable table = new YDBTable("t", "sqlancer/d/t", columns, storeType);
        columns.forEach(c -> c.setTable(table));
        return table;
    }

    @Test
    public void testLiterals() {
        Randomly r = new Randomly(1);
        for (YDBDataType type : YDBDataType.values()) {
            for (int i = 0; i < 300; i++) {
                String literal = YDBToStringVisitor.asString(YDBExpressionGenerator.generateLiteral(r, type));
                assertFalse(literal.isEmpty(), type.toString());
                assertFalse(literal.contains("?"), literal);
                // the JDBC driver does not read \" as an escape (an escaped backslash before the closing quote is fine)
                assertFalse(literal.replace("\\\\", "").contains("\\\""), literal);
            }
        }
    }

    @Test
    public void testSdkNames() {
        for (YDBDataType type : YDBDataType.values()) {
            assertEquals(type, YDBDataType.fromSdkName(type.getSdkName()));
        }
        assertEquals(YDBDataType.DECIMAL_22_9, YDBDataType.fromSdkName("Decimal(22, 9)"));
        assertEquals(YDBDataType.STRING, YDBDataType.fromSdkName("Bytes"));
        assertEquals(YDBDataType.UTF8, YDBDataType.fromSdkName("Text"));
    }

    @Test
    public void testExpressionsOfEveryType() {
        YDBGlobalState state = state();
        for (YDBStoreType storeType : YDBStoreType.values()) {
            YDBTable table = tableWithAllTypes(storeType);
            YDBExpressionGenerator gen = new YDBExpressionGenerator(state)
                    .setTablesAndColumns(new AbstractTables<>(List.of(table)));
            for (YDBDataType type : YDBDataType.values()) {
                for (int i = 0; i < 300; i++) {
                    assertFalse(YDBToStringVisitor.asString(gen.generateExpression(type)).isEmpty());
                }
            }
            for (int i = 0; i < 500; i++) {
                assertFalse(YDBToStringVisitor.asString(gen.generatePredicate()).isEmpty());
                assertFalse(YDBToStringVisitor.asString(gen.generateAggregate()).isEmpty());
                // ORDER BY over Json/JsonDocument fails type annotation ("Expected comparable type")
                for (YDBExpression e : gen.generateOrderBys()) {
                    YDBColumn c = ((YDBColumnReference) e).getColumn();
                    assertTrue(c.getPrimitiveType().isComparable(), c.getName());
                }
            }
        }
    }

    @Test
    public void testFunctionCatalog() {
        for (YDBFunction function : YDBFunction.values()) {
            assertEquals(function.getArity(), YDBCall.countPlaceholders(function.getTemplate()), function.name());
            assertFalse(function.getTemplate().contains("?"), function.name());
        }
        for (YDBAggregateFunction function : YDBAggregateFunction.values()) {
            int arity = function == YDBAggregateFunction.COUNT_STAR ? 0
                    : function == YDBAggregateFunction.MIN_BY || function == YDBAggregateFunction.MAX_BY ? 2 : 1;
            assertEquals(arity, YDBCall.countPlaceholders(function.getTemplate()), function.name());
        }
    }

    @Test
    public void testStoreTypeData() {
        assertTrue(YDBDataType.DOUBLE.isColumnType(YDBStoreType.COLUMN));
        assertFalse(YDBDataType.DOUBLE.isKeyType(YDBStoreType.ROW));
        assertFalse(YDBDataType.JSON.isKeyType(YDBStoreType.COLUMN));
        assertTrue(YDBDataType.DATE32.isKeyType(YDBStoreType.COLUMN));
    }

    // the same UDF error is expected as PRECONDITION_FAILED (row table); as INTERNAL_ERROR (column table) it is
    // expected only while YDBBugs.padErrorIsInternalOnColumnTables is set
    @Test
    public void testPaddingErrorNeedsItsStatus() {
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addExpressionErrors(errors);
        String udf = ", issues = [Terminate was called, reason(122): <main>:1:16: string_udf.cpp:1078: Padding length "
                + "(100000000000) exceeds maximum: 1000000  (S_ERROR)";
        assertTrue(errors.errorIsExpected("Status{code = PRECONDITION_FAILED(code=400120)" + udf));
        assertEquals(YDBBugs.padErrorIsInternalOnColumnTables,
                errors.errorIsExpected("Status{code = INTERNAL_ERROR(code=400030)" + udf));
    }

    @Test
    public void testLikePatternDoesNotEndWithEscape() {
        YDBGlobalState state = state();
        YDBExpressionGenerator gen = new YDBExpressionGenerator(state)
                .setTablesAndColumns(new AbstractTables<>(List.of(tableWithAllTypes(YDBStoreType.ROW))));
        java.util.regex.Pattern like = java.util.regex.Pattern.compile("\"([^\"]*)\"[su] ESCAPE");
        int seen = 0;
        for (int i = 0; i < 20000; i++) {
            java.util.regex.Matcher m = like.matcher(YDBToStringVisitor.asString(gen.generatePredicate()));
            while (m.find()) {
                seen++;
                assertFalse(m.group(1).matches("(.*[^!])?(!!)*!"), m.group(1));
            }
        }
        assertTrue(seen > 0);
    }

    // YDBBugs.inListWithItsOwnColumn: c IN (..., c, ...) is not generated while the flag is set, other columns stay
    @Test
    public void testInListWithItsOwnColumn() {
        List<YDBColumn> columns = List.of(new YDBColumn("c0", new YDBCompositeDataType(YDBDataType.INT64, false), true),
                new YDBColumn("c1", new YDBCompositeDataType(YDBDataType.INT64, false), false));
        YDBTable table = new YDBTable("t", "sqlancer/d/t", columns, YDBStoreType.COLUMN);
        columns.forEach(c -> c.setTable(table));
        boolean flag = YDBBugs.inListWithItsOwnColumn;
        try {
            YDBBugs.inListWithItsOwnColumn = true;
            int[] counts = countInListColumns(table);
            assertEquals(0, counts[0]);
            assertTrue(counts[1] > 0);
            YDBBugs.inListWithItsOwnColumn = false;
            assertTrue(countInListColumns(table)[0] > 0);
        } finally {
            YDBBugs.inListWithItsOwnColumn = flag;
        }
    }

    // over the IN lists of a column in generated predicates: how many elements are that column, how many another one
    private static int[] countInListColumns(YDBTable table) {
        YDBExpressionGenerator gen = new YDBExpressionGenerator(state())
                .setTablesAndColumns(new AbstractTables<>(List.of(table)));
        java.util.regex.Matcher in = java.util.regex.Pattern.compile("\\((c\\d) (NOT )?IN \\(").matcher("");
        int[] counts = new int[2];
        for (int i = 0; i < 20000; i++) {
            String predicate = YDBToStringVisitor.asString(gen.generatePredicate());
            in.reset(predicate);
            while (in.find()) {
                for (String element : listElements(predicate, in.end())) {
                    if (element.equals(in.group(1))) {
                        counts[0]++;
                    } else if (element.matches("c\\d")) {
                        counts[1]++;
                    }
                }
            }
        }
        return counts;
    }

    // the elements of the list that starts at start and ends at the matching parenthesis
    private static List<String> listElements(String s, int start) {
        List<String> elements = new ArrayList<>();
        int depth = 0;
        int from = start;
        boolean quoted = false;
        for (int i = start;; i++) {
            char ch = s.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
            } else if (quoted) {
                continue;
            } else if (ch == '(') {
                depth++;
            } else if (ch == ')' && depth-- == 0 || ch == ',' && depth == 0) {
                elements.add(s.substring(from, i).trim());
                if (ch == ')') {
                    return elements;
                }
                from = i + 1;
            }
        }
    }

    @Test
    public void testQuotesInStringLiterals() {
        assertEquals("\"a\\x22b\\\\\"s", YDBConstant.createString("a\"b\\").toString());
        assertEquals("\"a\\x22b\\\\\"u", YDBConstant.createUtf8("a\"b\\").toString());
    }

}
