package sqlancer.ydb;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import sqlancer.IgnoreMeException;
import sqlancer.MainOptions;
import sqlancer.Randomly;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBCompositeDataType;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.gen.YDBAlterColumnGenerator;
import sqlancer.ydb.gen.YDBCtasGenerator;
import sqlancer.ydb.gen.YDBLocalIndexGenerator;
import sqlancer.ydb.gen.YDBTableGenerator;
import sqlancer.ydb.gen.YDBTtlGenerator;

/**
 * The choices of the schema statements, without a database: generators run against a fixed in-memory schema.
 */
public class TestYDBSchemaOperations {

    private static final int RUNS = 500;

    private static final Pattern INTERVAL = Pattern.compile("Interval\\(\"P(\\d+)D\"\\)");

    private static YDBGlobalState state(YDBTable... tables) {
        YDBSchema schema = new YDBSchema(List.of(tables));
        YDBGlobalState state = new YDBGlobalState() {
            @Override
            protected YDBSchema readSchema() {
                return schema;
            }
        };
        state.setDbmsSpecificOptions(new YDBOptions());
        state.setMainOptions(MainOptions.DEFAULT_OPTIONS);
        state.setDatabaseName("database0");
        state.setRandomly(new Randomly(1));
        return state;
    }

    private static YDBColumn column(String name, YDBDataType type, boolean optional, boolean key) {
        return new YDBColumn(name, new YDBCompositeDataType(type, optional), key);
    }

    private static YDBTable table(String name, YDBStoreType storeType, YDBColumn... columns) {
        YDBTable table = new YDBTable(name, YDBGlobalState.buildPath(YDBOptions.DEFAULT_PATH_PREFIX, "database0", name),
                List.of(columns), storeType);
        for (YDBColumn column : columns) {
            column.setTable(table);
        }
        return table;
    }

    // a table with a Timestamp and a Uint64 key column and one non-key column of every type
    private static YDBTable fullTable(String name, YDBStoreType storeType) {
        List<YDBColumn> columns = new ArrayList<>();
        columns.add(column("k0", YDBDataType.TIMESTAMP, false, true));
        columns.add(column("k1", YDBDataType.UINT64, false, true));
        for (YDBDataType type : YDBDataType.values()) {
            // the enum name: Decimal(p,s) is not an identifier
            columns.add(column("v_" + type.name(), type, true, false));
        }
        return table(name, storeType, columns.toArray(new YDBColumn[0]));
    }

    private static List<String> generate(YDBGlobalState state, Function<YDBGlobalState, SQLQueryAdapter> generator) {
        List<String> statements = new ArrayList<>();
        for (int i = 0; i < RUNS; i++) {
            try {
                statements.add(generator.apply(state).getQueryString());
            } catch (IgnoreMeException e) {
                // nothing suitable this time
            }
        }
        return statements;
    }

    @Test
    public void testDropColumnNeverTakesAKeyColumn() {
        YDBGlobalState state = state(fullTable("r", YDBStoreType.ROW), fullTable("c", YDBStoreType.COLUMN));
        List<String> statements = generate(state, YDBAlterColumnGenerator::dropColumn);
        assertFalse(statements.isEmpty());
        for (String sql : statements) {
            assertTrue(sql.matches(".* DROP COLUMN v_\\w+;"), sql);
        }
        YDBGlobalState keysOnly = state(table("t", YDBStoreType.COLUMN, column("k0", YDBDataType.INT64, false, true),
                column("k1", YDBDataType.UTF8, false, true)));
        assertThrows(IgnoreMeException.class, () -> YDBAlterColumnGenerator.dropColumn(keysOnly));
    }

    @Test
    public void testColumnChangesAreGenerated() {
        YDBGlobalState state = state(table("t", YDBStoreType.COLUMN, column("k", YDBDataType.INT64, false, true),
                column("v", YDBDataType.UTF8, true, false)));
        assertFalse(generate(state, YDBAlterColumnGenerator::addColumn).isEmpty());
        assertFalse(generate(state, YDBAlterColumnGenerator::dropColumn).isEmpty());
        assertFalse(generate(state, YDBAlterColumnGenerator::setCompression).isEmpty());
        assertFalse(generate(state, YDBAlterColumnGenerator::setEncoding).isEmpty());
    }

    @Test
    public void testColumnTableOnlyStatementsSkipRowTables() {
        YDBGlobalState rowOnly = state(fullTable("r", YDBStoreType.ROW));
        assertThrows(IgnoreMeException.class, () -> YDBAlterColumnGenerator.setCompression(rowOnly));
        assertThrows(IgnoreMeException.class, () -> YDBAlterColumnGenerator.setEncoding(rowOnly));
        assertThrows(IgnoreMeException.class, () -> YDBLocalIndexGenerator.addIndex(rowOnly));

        YDBGlobalState mixed = state(fullTable("r", YDBStoreType.ROW), fullTable("c", YDBStoreType.COLUMN));
        List<String> statements = new ArrayList<>();
        statements.addAll(generate(mixed, YDBAlterColumnGenerator::setCompression));
        statements.addAll(generate(mixed, YDBAlterColumnGenerator::setEncoding));
        statements.addAll(generate(mixed, YDBLocalIndexGenerator::addIndex));
        for (String sql : statements) {
            assertTrue(sql.startsWith("ALTER TABLE `sqlancer/database0/c` "), sql);
            // bloom_ngram_filter only on a string column (the only Utf8 column of the table is v_UTF8)
            assertTrue(!sql.contains("bloom_ngram_filter") || sql.contains("bloom_ngram_filter ON (v_UTF8)"), sql);
            // n-gram filters stay at false_positive_probability 0.05 or less
            assertFalse(sql.contains("bloom_ngram_filter") && sql.contains("false_positive_probability = 0.1"), sql);
        }
    }

    @Test
    public void testCreateTableAsSelectMakesAColumnTableWithANotNullKey() {
        YDBTable source = table("r", YDBStoreType.ROW, column("c0", YDBDataType.INT64, false, true),
                column("c1", YDBDataType.UTF8, true, false), column("c2", YDBDataType.DOUBLE, false, false),
                column("c3", YDBDataType.TIMESTAMP, false, false));
        List<String> statements = generate(state(source), YDBCtasGenerator::getQuery);
        assertFalse(statements.isEmpty());
        Pattern key = Pattern.compile("\\(PRIMARY KEY \\(([^)]*)\\)\\)");
        for (String sql : statements) {
            assertTrue(sql.contains("WITH (STORE = COLUMN, "), sql);
            Matcher m = key.matcher(sql);
            assertTrue(m.find(), sql);
            for (String name : m.group(1).split(", ")) {
                // c1 is Optional, c2 is a Double: neither can be a key column
                assertTrue(name.equals("c0") || name.equals("c3"), sql);
            }
        }
        YDBTable[] five = new YDBTable[5];
        for (int i = 0; i < five.length; i++) {
            five[i] = table("t" + i, YDBStoreType.COLUMN, column("c0", YDBDataType.INT64, false, true));
        }
        assertThrows(IgnoreMeException.class, () -> YDBCtasGenerator.getQuery(state(five)));
    }

    @Test
    public void testTtlIntervalsCannotExpireAnyGeneratedValue() {
        // the earliest instant a generated Timestamp or Uint64 value stands for is the epoch
        long daysSinceEpoch = Duration.between(Instant.EPOCH, Instant.now()).toDays();
        YDBGlobalState state = state(fullTable("r", YDBStoreType.ROW), fullTable("c", YDBStoreType.COLUMN));
        List<String> statements = new ArrayList<>(generate(state, YDBTtlGenerator::setTtl));
        YDBGlobalState empty = state();
        for (int i = 0; i < RUNS; i++) {
            statements.add(YDBTableGenerator.getQuery(empty).getQueryString());
        }
        int ttls = 0;
        for (String sql : statements) {
            assertFalse(sql.contains("EXTERNAL DATA SOURCE"), sql);
            Matcher m = INTERVAL.matcher(sql);
            if (!m.find()) {
                continue;
            }
            ttls++;
            // a year of margin over now minus 1970, and inside the Interval range of +-136 years
            long days = Long.parseLong(m.group(1));
            assertTrue(days > daysSinceEpoch + 365 && days < 49673, sql);
            if (sql.contains("database0/c` ") || sql.contains("STORE = COLUMN")) {
                assertFalse(sql.matches(".* AS (SECONDS|MILLISECONDS|MICROSECONDS)\\).*"), sql);
            }
        }
        assertTrue(ttls > 0);
    }

    @Test
    public void testRowTablePartitionsStayFew() {
        Pattern count = Pattern.compile("(PARTITIONS_COUNT|UNIFORM_PARTITIONS) = (\\d+)");
        Pattern atKeys = Pattern.compile("PARTITION_AT_KEYS = \\(([^)]*)\\)");
        YDBGlobalState empty = state();
        for (int i = 0; i < RUNS; i++) {
            String sql = YDBTableGenerator.getQuery(empty).getQueryString();
            Matcher m = count.matcher(sql);
            while (m.find()) {
                assertTrue(Integer.parseInt(m.group(2)) <= 4, sql);
            }
            Matcher keys = atKeys.matcher(sql);
            if (keys.find()) {
                assertTrue(keys.group(1).split(", ").length <= 3, sql);
            }
        }
    }

}
