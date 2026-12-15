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
import sqlancer.ydb.gen.YDBAlterColumnGenerator;
import sqlancer.ydb.gen.YDBBatchDeleteGenerator;
import sqlancer.ydb.gen.YDBBatchUpdateGenerator;
import sqlancer.ydb.gen.YDBBulkUpsertGenerator;
import sqlancer.ydb.gen.YDBCtasGenerator;
import sqlancer.ydb.gen.YDBDeleteGenerator;
import sqlancer.ydb.gen.YDBDeleteOnGenerator;
import sqlancer.ydb.gen.YDBInsertGenerator;
import sqlancer.ydb.gen.YDBLocalIndexGenerator;
import sqlancer.ydb.gen.YDBMaintenanceGenerator;
import sqlancer.ydb.gen.YDBReplaceGenerator;
import sqlancer.ydb.gen.YDBTableGenerator;
import sqlancer.ydb.gen.YDBTransactionGenerator;
import sqlancer.ydb.gen.YDBTtlGenerator;
import sqlancer.ydb.gen.YDBUpdateGenerator;
import sqlancer.ydb.gen.YDBUpdateOnGenerator;
import sqlancer.ydb.gen.YDBUpsertGenerator;
import sqlancer.ydb.gen.YDBWriteSelectGenerator;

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

        UPSERT(YDBUpsertGenerator::getQuery), //
        ADD_COLUMN(YDBAlterColumnGenerator::addColumn), //
        DROP_COLUMN(YDBAlterColumnGenerator::dropColumn), //
        SET_COMPRESSION(YDBAlterColumnGenerator::setCompression), //
        SET_ENCODING(YDBAlterColumnGenerator::setEncoding), //
        ADD_LOCAL_INDEX(YDBLocalIndexGenerator::addIndex), //
        DROP_LOCAL_INDEX(YDBLocalIndexGenerator::dropIndex), //
        SET_TTL(YDBTtlGenerator::setTtl), //
        RESET_TTL(YDBTtlGenerator::resetTtl), //
        ANALYZE(YDBMaintenanceGenerator::analyze), //
        COMPACT(YDBMaintenanceGenerator::compact), //
        CREATE_TABLE_AS_SELECT(YDBCtasGenerator::getQuery), //
        INSERT(YDBInsertGenerator::getQuery), //
        REPLACE(YDBReplaceGenerator::getQuery), //
        UPDATE(YDBUpdateGenerator::getQuery), //
        DELETE(YDBDeleteGenerator::getQuery), //
        UPDATE_ON(YDBUpdateOnGenerator::getQuery), //
        DELETE_ON(YDBDeleteOnGenerator::getQuery), //
        WRITE_SELECT(YDBWriteSelectGenerator::getQuery), //
        BATCH_UPDATE(YDBBatchUpdateGenerator::getQuery), //
        BATCH_DELETE(YDBBatchDeleteGenerator::getQuery), //
        BULK_UPSERT(YDBBulkUpsertGenerator::getQuery), //
        TRANSACTION(YDBTransactionGenerator::getQuery);

        private final SQLQueryProvider<YDBGlobalState> sqlQueryProvider;

        Action(SQLQueryProvider<YDBGlobalState> sqlQueryProvider) {
            this.sqlQueryProvider = sqlQueryProvider;
        }

        @Override
        public SQLQueryAdapter getQuery(YDBGlobalState state) throws Exception {
            return sqlQueryProvider.getQuery(state);
        }

        // only actions with expected errors (existing key, mixed store kinds, ANALYZE where column statistics are
        // off): a rejected one is not repeated up to
        // --num-statement-kind-retries times; every other action keeps the default
        @Override
        public boolean canBeRetried() {
            return this != INSERT && this != WRITE_SELECT && this != UPDATE_ON && this != DELETE_ON
                    && this != TRANSACTION && this != ANALYZE;
        }
    }

    private static int mapActions(YDBGlobalState globalState, Action a) {
        Randomly r = globalState.getRandomly();
        switch (a) {
        case UPSERT:
            return r.getInteger(1, globalState.getOptions().getMaxNumberInserts() + 1);
        case ADD_COLUMN:
        case DROP_COLUMN:
        case SET_COMPRESSION:
        case SET_ENCODING:
        case ADD_LOCAL_INDEX:
        case DROP_LOCAL_INDEX:
        case SET_TTL:
            return r.getInteger(0, 3);
        case RESET_TTL:
        case ANALYZE:
        case COMPACT:
        case CREATE_TABLE_AS_SELECT:
            return r.getInteger(0, 2);
        case INSERT:
            return r.getInteger(0, 10);
        case REPLACE:
            return r.getInteger(0, 5);
        case UPDATE:
            return r.getInteger(0, 8);
        case DELETE:
            return r.getInteger(0, 4);
        case UPDATE_ON:
            return r.getInteger(0, 5);
        case DELETE_ON:
            return r.getInteger(0, 3);
        case WRITE_SELECT:
            return r.getInteger(0, 6);
        case BATCH_UPDATE:
            return r.getInteger(0, 4);
        case BATCH_DELETE:
            return r.getInteger(0, 3);
        case BULK_UPSERT:
            return r.getInteger(0, 4);
        case TRANSACTION:
            return r.getInteger(0, 6);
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
