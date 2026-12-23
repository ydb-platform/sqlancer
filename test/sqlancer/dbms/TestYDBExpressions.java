package sqlancer.dbms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import sqlancer.MainOptions;
import sqlancer.Randomly;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.schema.AbstractTables;
import sqlancer.ydb.YDBBugs;
import sqlancer.ydb.YDBConnection;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBOptions;
import sqlancer.ydb.YDBSchema;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.YDBToStringVisitor;
import sqlancer.ydb.ast.YDBAggregate;
import sqlancer.ydb.ast.YDBConstant;
import sqlancer.ydb.gen.YDBExpressionGenerator;

/**
 * Types and expressions against a real YDB database (YDBOptions default URL), off unless YDB_AVAILABLE=true. Creates a
 * row and a column table with a column of every YDBDataType under sqlancer/types_test, reads their schema back (every
 * SDK type name must be recognised), and runs random <code>SELECT expr</code> of every type and
 * <code>SELECT aggregate</code> on both: each query either succeeds with a result of the requested type or fails with
 * an error of YDBErrors.addExpressionErrors. Transient statuses are skipped, but five in a row stop the test: the
 * database is probably down, and the test must not keep sending queries to it. Every statement and its outcome go to
 * target/TestYDBExpressions.log.
 */
public class TestYDBExpressions {

    private static final String DATABASE = "types_test";
    private static final Path LOG = Paths.get("target", "TestYDBExpressions.log");
    private static final int EXPRESSIONS_PER_TYPE = 6;
    private static final int AGGREGATES = 60;
    private static final int MAX_TRANSIENT_IN_A_ROW = 5;

    private int transientInARow;

    @Test
    public void testExpressionsAndAggregates() throws Exception {
        assumeTrue(TestConfig.isEnvironmentTrue("YDB_AVAILABLE"));
        YDBOptions options = new YDBOptions();
        options.url = System.getenv().getOrDefault("YDB_URL", options.url);
        YDBGlobalState state = new YDBGlobalState();
        state.setRandomly(new Randomly(7));
        state.setMainOptions(MainOptions.DEFAULT_OPTIONS);
        state.setDbmsSpecificOptions(options);
        state.setDatabaseName(DATABASE);
        List<String> failures = new ArrayList<>();
        Map<String, Integer> counts = new TreeMap<>();
        try (Connection raw = DriverManager.getConnection(options.url)) {
            YDBConnection con = new YDBConnection(raw);
            state.setConnection(con);
            con.makeDirectories(state.getDatabaseDirectory());
            for (String name : con.listTables(state.getDatabaseDirectory()).keySet()) {
                execute(raw, "DROP TABLE " + state.getQuotedTablePath(name));
            }
            createTable(raw, state, "trow", YDBStoreType.ROW);
            createTable(raw, state, "tcol", YDBStoreType.COLUMN);
            YDBSchema schema = YDBSchema.fromConnection(state);
            try {
                for (YDBTable table : schema.getDatabaseTables()) {
                    assertEquals(YDBDataType.values().length + 1, table.getColumns().size());
                    fill(raw, state, table);
                    YDBExpressionGenerator gen = new YDBExpressionGenerator(state)
                            .setTablesAndColumns(new AbstractTables<>(List.of(table)));
                    for (YDBDataType type : YDBDataType.values()) {
                        for (int i = 0; i < EXPRESSIONS_PER_TYPE; i++) {
                            String sql = "SELECT " + YDBToStringVisitor.asString(gen.generateExpression(type))
                                    + " AS r FROM " + YDBGlobalState.quote(table.getPath());
                            check(raw, table, sql, type, failures, counts);
                        }
                    }
                    for (int i = 0; i < AGGREGATES; i++) {
                        YDBAggregate aggregate = gen.generateAggregate();
                        String sql = "SELECT " + YDBToStringVisitor.asString(aggregate) + " AS r FROM "
                                + YDBGlobalState.quote(table.getPath());
                        check(raw, table, sql, aggregate.getResultType(), failures, counts);
                    }
                }
            } finally {
                for (YDBTable table : schema.getDatabaseTables()) {
                    execute(raw, "DROP TABLE " + YDBGlobalState.quote(table.getPath()));
                }
            }
        }
        System.out.println("TestYDBExpressions: " + counts);
        failures.forEach(System.out::println);
        assertTrue(counts.getOrDefault("ok", 0) > 0, "no successful expression");
        assertEquals(0, YDBErrors.getTransportUnavailableCount());
        assertTrue(failures.isEmpty(),
                failures.size() + " failures, the first: " + (failures.isEmpty() ? "" : failures.get(0)));
    }

    private static void createTable(Connection raw, YDBGlobalState state, String name, YDBStoreType storeType)
            throws SQLException {
        StringBuilder sb = new StringBuilder("CREATE TABLE ").append(state.getQuotedTablePath(name))
                .append(" (k Int64 NOT NULL");
        int i = 0;
        for (YDBDataType type : YDBDataType.values()) {
            sb.append(", c").append(i++).append(' ').append(type.getYqlName());
        }
        sb.append(", PRIMARY KEY (k))");
        if (storeType == YDBStoreType.COLUMN) {
            sb.append(" PARTITION BY HASH(k) WITH (STORE = COLUMN, AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = 1)");
        }
        execute(raw, sb.toString());
    }

    private static void fill(Connection raw, YDBGlobalState state, YDBTable table) throws SQLException {
        StringBuilder sb = new StringBuilder("UPSERT INTO ").append(YDBGlobalState.quote(table.getPath()))
                .append(" (k");
        for (YDBColumn column : table.getColumns()) {
            if (!column.getName().equals("k")) {
                sb.append(", ").append(column.getName());
            }
        }
        sb.append(") VALUES ");
        for (int row = 0; row < 8; row++) {
            sb.append(row == 0 ? "(" : ", (").append(row).append('l');
            for (YDBColumn column : table.getColumns()) {
                if (!column.getName().equals("k")) {
                    YDBConstant value = row == 7 ? YDBConstant.createNull()
                            : YDBExpressionGenerator.generateLiteral(state.getRandomly(), column.getPrimitiveType());
                    sb.append(", ").append(YDBToStringVisitor.asString(value));
                }
            }
            sb.append(')');
        }
        execute(raw, sb.toString());
    }

    private void check(Connection raw, YDBTable table, String sql, YDBDataType expectedType, List<String> failures,
            Map<String, Integer> counts) {
        log(sql);
        try (Statement s = raw.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            String actual = rs.getMetaData().getColumnTypeName(1);
            while (rs.next()) {
                rs.getString(1);
            }
            transientInARow = 0;
            if (expectedType != null && !actual.equals(expectedType.getSdkName())) {
                failures.add("type " + actual + ", expected " + expectedType.getSdkName() + ": " + sql);
                outcome("wrong type", actual + ", expected " + expectedType.getSdkName(), counts);
            } else {
                outcome("ok", actual, counts);
            }
        } catch (SQLException | RuntimeException e) {
            String message = String.valueOf(e.getMessage()).replace('\n', ' ');
            if (YDBErrors.isTransient(e)) {
                outcome("transient", message, counts);
                if (++transientInARow >= MAX_TRANSIENT_IN_A_ROW) {
                    throw new AssertionError(MAX_TRANSIENT_IN_A_ROW
                            + " transient errors in a row, the database is probably down; the last query: " + sql, e);
                }
                return;
            }
            transientInARow = 0;
            ExpectedErrors errors = new ExpectedErrors();
            YDBErrors.addExpressionErrors(errors);
            if (YDBBugs.reportKnownError(e, sql, table.getStoreType() == YDBStoreType.COLUMN)) {
                outcome("KNOWN_BUG", message, counts);
            } else if (errors.errorIsExpected(message)) {
                outcome("expected error", message, counts);
            } else {
                failures.add("error " + message + " IN " + sql);
                outcome("unexpected error", message, counts);
            }
        }
    }

    private static void outcome(String kind, String detail, Map<String, Integer> counts) {
        log("  -> " + kind + " " + detail);
        counts.merge(kind, 1, Integer::sum);
    }

    // every statement goes to target/TestYDBExpressions.log before it runs, to find the one that broke the database
    private static void log(String sql) {
        try {
            Files.writeString(LOG, Instant.now() + " " + sql + "\n", StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void execute(Connection raw, String sql) throws SQLException {
        log(sql);
        try (Statement s = raw.createStatement()) {
            s.execute(sql);
        }
    }

}
