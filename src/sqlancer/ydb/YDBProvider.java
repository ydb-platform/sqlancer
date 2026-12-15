package sqlancer.ydb;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import com.google.auto.service.AutoService;

import sqlancer.AbstractAction;
import sqlancer.DatabaseProvider;
import sqlancer.IgnoreMeException;
import sqlancer.MainOptions;
import sqlancer.Randomly;
import sqlancer.SQLConnection;
import sqlancer.SQLProviderAdapter;
import sqlancer.StatementExecutor;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.common.query.SQLQueryProvider;
import sqlancer.ydb.gen.YDBTableGenerator;
import sqlancer.ydb.gen.YDBUpsertGenerator;

@AutoService(DatabaseProvider.class)
public class YDBProvider extends SQLProviderAdapter<YDBGlobalState, YDBOptions> {

    private static final int MAX_TABLES = 3;

    public YDBProvider() {
        super(YDBGlobalState.class, YDBOptions.class);
    }

    /**
     * The statements run after the tables are created. A new action is a new constant here, with its generator in
     * sqlancer.ydb.gen, and a case in {@link #mapActions}.
     */
    public enum Action implements AbstractAction<YDBGlobalState> {

        UPSERT(YDBUpsertGenerator::getQuery);

        private final SQLQueryProvider<YDBGlobalState> sqlQueryProvider;

        Action(SQLQueryProvider<YDBGlobalState> sqlQueryProvider) {
            this.sqlQueryProvider = sqlQueryProvider;
        }

        @Override
        public SQLQueryAdapter getQuery(YDBGlobalState state) throws Exception {
            return sqlQueryProvider.getQuery(state);
        }
    }

    private static int mapActions(YDBGlobalState globalState, Action a) {
        Randomly r = globalState.getRandomly();
        switch (a) {
        case UPSERT:
            return r.getInteger(1, globalState.getOptions().getMaxNumberInserts() + 1);
        default:
            throw new AssertionError(a);
        }
    }

    @Override
    public void generateDatabase(YDBGlobalState globalState) throws Exception {
        int nrTables = globalState.getRandomly().getInteger(1, MAX_TABLES + 1);
        for (int i = 0; i < nrTables; i++) {
            globalState.executeStatement(YDBTableGenerator.getQuery(globalState));
        }
        if (globalState.getSchema().getDatabaseTables().isEmpty()) {
            throw new IgnoreMeException();
        }
        StatementExecutor<YDBGlobalState, Action> se = new StatementExecutor<>(globalState, Action.values(),
                YDBProvider::mapActions, (q) -> {
                    if (globalState.getSchema().getDatabaseTables().isEmpty()) {
                        throw new IgnoreMeException();
                    }
                });
        se.executeStatements();
    }

    /**
     * Connects, and turns the directory <code>&lt;path-prefix&gt;/&lt;database name&gt;</code> into an empty SQLancer
     * database: creates it if needed and drops the tables in it. Nothing outside it is touched.
     */
    @Override
    public SQLConnection createDatabase(YDBGlobalState globalState) throws SQLException {
        MainOptions options = globalState.getOptions();
        if (!(options.isDefaultUsername() && options.isDefaultPassword())) {
            throw new AssertionError("YDB credentials go into the URL as a token file (--url ...?tokenFile=...), "
                    + "not into --username/--password");
        }
        // validates the prefix and the database name before any request is sent
        String directory = globalState.getDatabaseDirectory();
        YDBConnection con = new YDBConnection(DriverManager.getConnection(globalState.getDbmsSpecificOptions().url));
        try {
            con.makeDirectories(directory);
            for (String table : con.listTables(directory).keySet()) {
                String drop = "DROP TABLE " + globalState.getQuotedTablePath(table);
                globalState.getState().logStatement(drop + ";");
                try (Statement s = con.createStatement()) {
                    s.execute(drop);
                }
            }
        } catch (SQLException | RuntimeException e) {
            con.close();
            throw e;
        }
        return con;
    }

    @Override
    public String getDBMSName() {
        return "ydb";
    }

}
