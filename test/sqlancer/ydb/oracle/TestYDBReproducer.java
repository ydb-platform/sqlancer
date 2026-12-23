package sqlancer.ydb.oracle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

import org.junit.jupiter.api.Test;

import sqlancer.Main;
import sqlancer.MainOptions;
import sqlancer.Randomly;
import sqlancer.Reproducer;
import sqlancer.StateToReproduce;
import sqlancer.StateToReproduce.OracleRunReproductionState;
import sqlancer.dbms.TestConfig;
import sqlancer.ydb.YDBConnection;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBOptions;
import sqlancer.ydb.YDBProvider;

/**
 * The reproducer of {@link YDBOracleBase#compare} against a real YDB database (YDBOptions default URL), off unless
 * YDB_AVAILABLE=true: a mismatch and an unexpected error trigger again on the same data and stop once the data no
 * longer shows them; a comparison that passes leaves no reproducer.
 */
public class TestYDBReproducer {

    private static final String DATABASE = "reproducer_test";

    @Test
    public void testMismatchAndUnexpectedError() throws Exception {
        assumeTrue(TestConfig.isEnvironmentTrue("YDB_AVAILABLE"));
        YDBOptions options = new YDBOptions();
        options.url = System.getenv().getOrDefault("YDB_URL", options.url);
        YDBGlobalState state = new YDBGlobalState();
        state.setRandomly(new Randomly(0));
        state.setMainOptions(MainOptions.DEFAULT_OPTIONS);
        state.setDbmsSpecificOptions(options);
        state.setDatabaseName(DATABASE);
        YDBProvider provider = new YDBProvider();
        state.setState(new StateToReproduce(DATABASE, provider));
        // getRows writes each query to the current log (logEachSelect is on by default)
        Main.StateLogger logger = new Main.StateLogger(DATABASE, provider, MainOptions.DEFAULT_OPTIONS);
        state.setStateLogger(logger);
        YDBConnection con = new YDBConnection(DriverManager.getConnection(options.url));
        state.setConnection(con);
        String t = state.getQuotedTablePath("t0");
        try (OracleRunReproductionState local = state.getState().createLocalState()) {
            con.makeDirectories(state.getDatabaseDirectory());
            execute(con, "DROP TABLE IF EXISTS " + t);
            execute(con, "CREATE TABLE " + t + " (k Int32 NOT NULL, PRIMARY KEY (k))");
            execute(con, "UPSERT INTO " + t + " (k) VALUES (1), (2)");
            YDBOracleBase oracle = new YDBOracleBase(state) {
                @Override
                public void check() {
                }
            };

            String all = "SELECT k FROM " + t;
            assertThrows(AssertionError.class,
                    () -> oracle.compare(all, "SELECT k FROM " + t + " WHERE k = 1", false, Map.of()));
            Reproducer<YDBGlobalState> mismatch = oracle.getLastReproducer();
            assertNotNull(mismatch);
            assertTrue(mismatch.bugStillTriggers(state));
            execute(con, "DELETE FROM " + t + " WHERE k = 2");
            assertFalse(mismatch.bugStillTriggers(state));

            oracle.compare(all, all, false, Map.of());
            assertNull(oracle.getLastReproducer());

            String missingColumn = "SELECT c FROM " + t;
            assertThrows(AssertionError.class, () -> oracle.compare(missingColumn, all, false, Map.of()));
            Reproducer<YDBGlobalState> error = oracle.getLastReproducer();
            assertNotNull(error);
            assertTrue(error.bugStillTriggers(state));
            execute(con, "ALTER TABLE " + t + " ADD COLUMN c Int32");
            assertFalse(error.bugStillTriggers(state));
        } finally {
            execute(con, "DROP TABLE IF EXISTS " + t);
            con.close();
            if (logger.currentFileWriter != null) {
                logger.currentFileWriter.close();
            }
        }
    }

    private static void execute(YDBConnection con, String sql) throws SQLException {
        try (Statement s = con.createStatement()) {
            s.execute(sql);
        }
    }

}
